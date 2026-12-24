"""融合核心的測試。python -X utf8 -m unittest -v fusion.test_core（在 tools\\pc_vision 底下，不開視窗，約一分鐘）"""
from __future__ import annotations

import contextlib
import io
import math
import shutil
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import cv2
import numpy as np

from . import dataset, depth, evaluate, geometry as geo, synth, view
from .calib import Calib, Thermal, Tof
from .dataset import Event
from .filters import JointUpsampler, TofFilter, ThermalFilter, fill_invalid, fill_nan, range_lut
from .pipeline import MODES, Fusion, Result
from .thermal import IRON_STOPS, depth_code, iron_lut, register


class GeometryTest(unittest.TestCase):
    def test_thermal_round_trip(self):
        u, v = geo.thermal_grid()
        for model in ("equidistant", "pinhole"):
            th = Thermal(model=model) if model == "equidistant" else Thermal(model=model, fx=15.6, fy=11.2)
            rays = geo.thermal_rays(th, u, v)
            for z in (100.0, 3000.0):
                u2, v2 = geo.thermal_project(th, rays * z)
                self.assertLess(np.abs(u2 - u).max(), 1e-6, model)
                self.assertLess(np.abs(v2 - v).max(), 1e-6, model)

    def test_thermal_field_of_view(self):
        """預設值：有資料的 24 欄（3.5 到 27.5）左右各 37.5°；32 列裡留下的 24 列（−0.5 到 23.5）上下各 41.25°。"""
        th = Thermal()
        ray = geo.thermal_rays(th, np.array([3.5, 27.5]), np.array([th.cy, th.cy]))
        self.assertTrue(np.allclose(np.degrees(np.arctan(ray[:, 0])), [-37.5, 37.5], atol=1e-6))
        ray = geo.thermal_rays(th, np.array([th.cx, th.cx]), np.array([-0.5, 23.5]))
        self.assertTrue(np.allclose(np.degrees(np.arctan(ray[:, 1])), [-41.25, 41.25], atol=1e-6))

    def test_tof_rays(self):
        tof = Tof()
        rays = geo.tof_rays(tof)
        self.assertEqual(rays.shape, (8, 8, 3))
        edge = math.tan(math.radians(22.5))
        self.assertAlmostEqual(rays[0, 0, 0], -edge * 3.5 / 4)            # 最左一格的中心
        self.assertAlmostEqual(rays[7, 7, 1], edge * 3.5 / 4)
        self.assertTrue((np.diff(rays[0, :, 0]) > 0).all())                # 欄號越大越靠右

    def test_tof_to_camera_and_back(self):
        tof = Tof(R=geo.rotation(3.0, -2.0, 1.0).tolist())
        p_c = geo.to_camera(tof, geo.tof_rays(tof) * 400.0)
        p_t = geo.from_camera(tof, p_c)
        self.assertTrue(np.allclose(p_t, geo.tof_rays(tof) * 400.0, atol=1e-9))
        self.assertTrue(np.allclose(geo.to_camera(tof, np.zeros(3)), tof.t_mm))   # 感測器原點 = t_mm

    def test_radial_reading_becomes_perpendicular(self):
        tof = Tof(radial=True)
        slant = 500.0 * np.linalg.norm(geo.tof_rays(tof), axis=-1)             # 平牆在 500 mm 時的斜距
        self.assertTrue(np.allclose(geo.tof_z(tof, slant), 500.0, atol=1e-3))
        self.assertTrue(np.allclose(geo.tof_z(Tof(), slant), slant))           # radial = False 時不動

    def test_parallax_direction(self):
        """熱像儀在相機左邊、下面：相機正前方的東西越近，在熱像上越往右、往上。"""
        th = Calib.nominal().thermal
        us, vs = [], []
        for z in (1e9, 1500.0, 300.0, 100.0):
            u, v = geo.thermal_project(th, geo.from_camera(th, np.array([0.0, 0.0, z])))
            us.append(float(u)), vs.append(float(v))
        self.assertTrue(all(b > a for a, b in zip(us, us[1:])), us)
        self.assertTrue(all(b < a for a, b in zip(vs, vs[1:])), vs)
        self.assertAlmostEqual(us[0], th.cx, places=4)
        self.assertAlmostEqual(us[2] - us[0], 2.5, delta=0.05)                # 30 cm 偏 2.5 格（左右一格 3.1°）
        self.assertAlmostEqual(us[3] - us[0], 7.2, delta=0.1)                 # 10 cm 偏 7.2 格

    def test_low_resolution_rays_match(self):
        cam = Calib.nominal().camera
        xf, yf = geo.camera_rays(cam.K((640, 480)), (640, 480))
        xl, yl = geo.camera_rays(cam.K((80, 60)), (80, 60))
        # 低解析度第 i 格的中心 = 全解析度 8i + 3.5
        self.assertAlmostEqual(float(xl[0, 10]), float((xf[0, 83] + xf[0, 84]) / 2), places=6)
        self.assertAlmostEqual(float(yl[7, 0]), float((yf[59, 0] + yf[60, 0]) / 2), places=6)

    def test_rotation_convention(self):
        self.assertGreater(geo.rotation(yaw_deg=10)[0, 2], 0)                 # yaw 為正：光軸轉向 +x（往右看）
        self.assertGreater(geo.rotation(pitch_deg=10)[1, 2], 0)               # pitch 為正：光軸轉向 +y（往下看）

    def test_pixels_to_cells(self):
        fx = Calib.nominal().camera.fx
        self.assertAlmostEqual(geo.pixels_to_cells(fx * math.tan(math.radians(geo.CELL_DEG)), fx), 1.0, places=6)


class FilterTest(unittest.TestCase):
    def test_kalman_smooths_noise(self):
        rng = np.random.default_rng(1)
        f = TofFilter()
        outs = []
        for i in range(60):
            z, ok = f.update(1000.0 + rng.normal(0, 15.0, (8, 8)), i / 15)
            outs.append(z)
        self.assertTrue(ok.all())
        self.assertLess(np.std(np.stack(outs[20:]), axis=0).mean(), 0.75 * 15.0)
        self.assertLess(abs(np.mean(outs[20:]) - 1000.0), 3.0)

    def test_kalman_resets_on_jump(self):
        f = TofFilter()
        for i in range(10):
            f.update(np.full((8, 8), 1500.0), i / 15)
        frame = np.full((8, 8), 1500.0)
        frame[2:5, 2:5] = 300.0                                               # 有東西伸進來
        z, _ = f.update(frame, 10 / 15)
        self.assertTrue(np.allclose(z[2:5, 2:5], 300.0))                      # 一幀就跟上，沒有被舊值拖住
        self.assertTrue(np.allclose(z[0], 1500.0))

    def test_invalid_zone_filled_from_neighbours(self):
        f = TofFilter()
        frame = np.full((8, 8), 800.0)
        frame[3, 3] = 0
        frame[3, 4] = 900.0
        z, ok = f.update(frame, 0.0)
        self.assertFalse(ok[3, 3])
        self.assertEqual(ok.sum(), 63)
        self.assertEqual(z[3, 3], 800.0)                                      # 鄰格的中位數，不受單一離群值影響
        z, bad = fill_invalid(np.full((8, 8), np.nan, np.float32))
        self.assertTrue(np.isnan(z).all() and bad.all())                      # 全部無效就維持不知道

    def test_thermal_fill_and_average(self):
        frame = np.full((24, 32), 25.0, np.float32)
        frame[5:8, 5:8] = np.nan
        frame[0, 0] = np.nan
        self.assertTrue(np.allclose(fill_nan(frame), 25.0))
        f = ThermalFilter(alpha=0.5)
        f.update(np.full((24, 32), 25.0, np.float32))
        second = np.full((24, 32), 26.0, np.float32)
        second[10, 10] = 60.0
        out = f.update(second)
        self.assertAlmostEqual(float(out[0, 0]), 25.5)                        # 小變化：新舊各半
        self.assertAlmostEqual(float(out[10, 10]), 60.0)                      # 大變化：直接採用新值

    def test_upsampling_follows_guide_edge(self):
        """低解析度深度的邊界在 x = 320，相機看到的邊緣在 x = 326：放大後邊界要跟著相機走。"""
        up = JointUpsampler((640, 480), (80, 60), radius=1, sigma_s=1.0)
        guide = np.full((480, 640), 50, np.uint8)
        guide[:, 326:] = 200
        low_guide = cv2.resize(guide, (80, 60), interpolation=cv2.INTER_AREA)
        low = np.full((60, 80), 1.0, np.float32)
        low[:, 40:] = 5.0
        num, den = up.run([low, np.ones_like(low)], [(guide, low_guide, range_lut(12.0))])
        out = num / den
        self.assertTrue(np.allclose(out[:, 300:326], 1.0, atol=0.1), out[100, 318:330])
        self.assertTrue(np.allclose(out[:, 326:350], 5.0, atol=0.1), out[100, 318:330])
        # 沒有邊緣可以參考時就是平滑的內插
        flat = np.full((480, 640), 128, np.uint8)
        num, den = up.run([low, np.ones_like(low)], [(flat, cv2.resize(flat, (80, 60)), range_lut(12.0))])
        mid = (num / den)[100, 316:324]
        self.assertTrue((np.diff(mid) > 0).all() and 1.5 < mid.mean() < 4.5)

    def test_palette_matches_app(self):
        lut = iron_lut()
        self.assertEqual(lut.shape, (256, 1, 3))
        self.assertEqual(tuple(lut[0, 0]), (0, 0, 0))
        self.assertEqual(tuple(lut[255, 0, ::-1]), IRON_STOPS[-1])
        self.assertEqual(tuple(lut[85, 0, ::-1]), IRON_STOPS[2])              # 85 ÷ 255 × 6 = 2，剛好在節點上
        self.assertEqual(tuple(int(c) for c in lut[128, 0, ::-1]), (220, 41, 39))   # App 的算法：線性內插後去掉小數

    def test_depth_code(self):
        code = depth_code(np.array([[1 / 100.0, 1 / 108.0, 1 / 1000.0, 0.0]], np.float32))
        self.assertGreater(int(code[0, 1]) - int(code[0, 0]), 2)              # 8% 的距離差大約 4 級
        self.assertEqual(code[0, 3], 255)


class MeshTest(unittest.TestCase):
    def test_plane_is_interpolated_exactly(self):
        """斜面的 1/Z 在畫面上是線性的：三角形內插要完全吻合。"""
        u = np.array([10.0, 50.0, 10.0, 50.0])
        v = np.array([10.0, 10.0, 40.0, 40.0])
        inv = 0.001 + 0.00002 * u + 0.00001 * v
        img = depth.rasterize(u, v, inv, np.array([[0, 1, 3], [0, 3, 2]]), (80, 60))
        ys, xs = np.mgrid[12:39, 12:49]
        self.assertTrue(np.allclose(img[12:39, 12:49], 0.001 + 0.00002 * xs + 0.00001 * ys, atol=1e-8))
        self.assertEqual(img[5, 5], 0.0)                                      # 三角形外面沒有值
        self.assertEqual(img[50, 70], 0.0)

    def test_z_buffer_nearest_wins(self):
        u = np.array([0.0, 60.0, 0.0, 20.0, 40.0, 20.0])
        v = np.array([0.0, 0.0, 50.0, 10.0, 10.0, 30.0])
        inv = np.array([1 / 1500.0] * 3 + [1 / 300.0] * 3)
        for tris in ([[0, 1, 2], [3, 4, 5]], [[3, 4, 5], [0, 1, 2]]):           # 畫的順序不影響結果
            img = depth.rasterize(u, v, inv, np.array(tris), (80, 60))
            self.assertAlmostEqual(1 / img[15, 25], 300.0, places=2)
            self.assertAlmostEqual(1 / img[5, 5], 1500.0, places=2)

    def test_discontinuity_triangles_are_skipped(self):
        z = np.full((8, 8), 1500.0)
        z[2:6, 3:6] = 300.0
        brk = depth.breaks(z, 1.2)
        tris, smooth = depth.triangles(z, brk)
        self.assertEqual(tris.shape, (98, 3))
        zt = z.reshape(-1)[tris]
        mixed = zt.max(axis=1) > 1.2 * zt.min(axis=1)
        self.assertTrue((smooth == ~mixed).all())
        self.assertGreater(mixed.sum(), 0)
        front = depth.front_zones(z, brk)
        self.assertTrue(front[2:6, 3:6][[0, -1], :].all() and front[3, 3] and not front[3, 4])   # 外圈是邊界格，正中間不是
        self.assertFalse(front[z > 1000].any())                               # 遠的那一側不是

    def test_slanted_plane_is_one_surface(self):
        z = np.tile((1 / np.linspace(1 / 1500, 1 / 300, 8))[:, None], (1, 8))  # 桌面：相鄰兩列的深度比到 1.57
        brk = depth.breaks(z, 1.2)
        self.assertGreater(sum(int(c.sum()) for c in brk.values()), 50)
        edge = depth.surface_breaks(z, brk, 0.15)
        self.assertEqual(sum(int(c.sum()) for c in edge.values()), 0)
        self.assertFalse(depth.front_zones(z, edge).any())
        step = np.full((8, 8), 1500.0)
        step[:, 4:] = 300.0                                                    # 真的斷開不會被當成斜面
        brk = depth.breaks(step, 1.2)
        self.assertEqual(sum(int(c.sum()) for c in depth.surface_breaks(step, brk, 0.15).values()), sum(int(c.sum()) for c in brk.values()))

    def _build(self, z, lum, **kw):
        calib = Calib.nominal()
        return depth.build(calib.tof, z, calib.camera.K((80, 60)), (80, 60), lum, **kw)

    def test_flat_wall(self):
        lum = np.full((60, 80), 128, np.uint8)
        for fill in ("guided", "nearest"):
            inv, conf, extrap = self._build(np.full((8, 8), 1000.0), lum, fill=fill)
            self.assertTrue(np.allclose(1 / inv, 1000.0, rtol=1e-4), fill)
            self.assertTrue(extrap[:, 0].all() and extrap[:, -1].all() and not extrap[30, 40])   # 左右兩側在 ToF 視野外
            self.assertTrue((conf[extrap] < conf[30, 40]).all())

    def test_edge_follows_camera(self):
        """ToF 看到的近物比實際大一圈（讀值由近的表面決定）；相機有邊緣時，深度圖的邊界要回到相機的邊緣上。"""
        z = np.full((8, 8), 1500.0)
        z[2:6, 2:6] = 300.0                                                    # ToF：中間 4×4 格是近的
        calib = Calib.nominal()
        K = calib.camera.K((80, 60))
        # 相機：實際的物體只佔那一塊的內側（上下左右各縮 0.4 格）
        rays = geo.tof_rays(calib.tof)
        pitch = rays[0, 1, 0] - rays[0, 0, 0]
        lo, hi = rays[2, 2, :2] - 0.1 * pitch, rays[5, 5, :2] + 0.1 * pitch
        corners = geo.to_camera(calib.tof, np.array([[lo[0], lo[1], 1.0], [hi[0], hi[1], 1.0]]) * 300.0)
        (u0, u1), (v0, v1) = geo.camera_project(K, corners)
        lum = np.full((60, 80), 180, np.uint8)
        obj = np.zeros((60, 80), bool)
        obj[int(round(v0)):int(round(v1)) + 1, int(round(u0)):int(round(u1)) + 1] = True
        lum[obj] = 90
        inv, _, _ = self._build(z, lum)
        zmap = 1 / inv
        wrong = (obj & (zmap > 600)) | (~obj & (zmap < 600))
        self.assertLess(wrong.mean(), 0.01, f"錯的像素 {wrong.sum()}")
        # 對照：只借最近的深度時，近物會比實際大一圈
        inv2, _, _ = self._build(z, lum, fill="nearest")
        wrong2 = (obj & (1 / inv2 > 600)) | (~obj & (1 / inv2 < 600))
        self.assertGreater(wrong2.sum(), 5 * max(1, wrong.sum()))

    def test_no_edge_keeps_object_large(self):
        """相機分不出邊緣（物體和背景一樣亮）時，近的那幾格整格保留近的讀值，不會被背景吃掉。"""
        z = np.full((8, 8), 1500.0)
        z[3:5, 3:5] = 300.0
        inv, _, _ = self._build(z, np.full((60, 80), 128, np.uint8))
        near = 1 / inv < 600
        self.assertGreater(near.sum(), 100)                                    # 2×2 格大約 14×14 個像素
        self.assertLess(near.sum(), 400)

    def test_no_data(self):
        inv, conf, extrap = self._build(np.full((8, 8), np.nan), np.full((60, 80), 128, np.uint8))
        self.assertTrue((inv == 0).all() and (conf == 0).all() and extrap.all())


class OcclusionTest(unittest.TestCase):
    def setUp(self):
        self.calib = Calib.nominal()
        self.xn, self.yn = geo.camera_rays(self.calib.camera.K((80, 60)), (80, 60))
        self.inv = np.full((60, 80), 1 / 1500.0, np.float32)
        self.inv[22:38, 32:48] = 1 / 300.0                                    # 牆前面 300 mm 處有一個盒子
        self.frame = np.full((24, 32), 25.0, np.float32)

    def test_shadow_is_on_the_right(self):
        """熱像儀在相機左邊：盒子右邊那一條牆，相機看得到、熱像儀被盒子擋住。左邊沒有這種區域。"""
        temp, visible, inside, mixed = register(self.calib.thermal, self.frame, self.inv, self.xn, self.yn)
        self.assertTrue(inside.all())
        self.assertTrue(visible[22:38, 32:48].all())                           # 盒子本身看得到
        self.assertGreater((~visible[24:36, 48:55]).mean(), 0.9)               # 右邊約 8 格寬的陰影
        self.assertTrue(visible[:, :31].all())                                 # 左邊沒有
        self.assertTrue(visible[42:, :].all())                                 # 下面沒有（熱像儀在相機下面）
        self.assertTrue(visible[:, 60:].all())                                 # 陰影以外的牆都看得到
        # 盒子的左右邊緣、陰影右邊那一條牆：熱像格混到兩個表面。盒子中央和遠離盒子的牆沒有
        self.assertTrue(mixed[30, 33] and mixed[30, 46] and mixed[30, 58] and not mixed[30, 5] and not mixed[30, 40] and not mixed[30, 70])

    def test_flat_scene_has_no_occlusion(self):
        flat = np.full((60, 80), 1 / 800.0, np.float32)
        _, visible, _, mixed = register(self.calib.thermal, self.frame, flat, self.xn, self.yn)
        self.assertTrue(visible.all())
        self.assertLess(mixed.mean(), 0.01)                                    # 只有畫面四個角落的零星幾格
        tilt = (1 / np.linspace(1500, 400, 60)[:, None] * np.ones((1, 80))).astype(np.float32)   # 斜面不會擋住自己
        _, visible, _, _ = register(self.calib.thermal, self.frame, tilt, self.xn, self.yn)
        self.assertGreater(visible.mean(), 0.99)

    def test_switch_off(self):
        _, visible, _, mixed = register(self.calib.thermal, self.frame, self.inv, self.xn, self.yn, occlusion=False)
        self.assertTrue(visible.all() and not mixed.any())

    def test_registration_samples_the_right_cell(self):
        """牆上一個熱點：相機像素取到的溫度要來自熱像上對應的那一格。"""
        th = self.calib.thermal
        frame = self.frame.copy()
        frame[8, 20] = 80.0
        ray = geo.thermal_rays(th, np.array(20.0), np.array(8.0)) * 1000.0     # 熱像 (20, 8) 這一格看出去 1000 mm 的點
        u, v = geo.camera_project(self.calib.camera.K((80, 60)), geo.to_camera(th, ray))
        flat = np.full((60, 80), 1 / 1000.0, np.float32)
        temp, _, _, _ = register(th, frame, flat, self.xn, self.yn)
        y, x = np.unravel_index(np.nanargmax(temp), temp.shape)
        self.assertLessEqual(abs(x - float(u)), 1.0)
        self.assertLessEqual(abs(y - float(v)), 1.0)


class PipelineTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.scn = synth.cup(300)
        cls.fusion, cls.results, _ = evaluate.run(cls.scn)

    def test_result_shapes(self):
        r = self.results[-1]
        self.assertIsInstance(r, Result)
        self.assertEqual((r.image.shape, r.image.dtype), ((480, 640, 3), np.uint8))
        for a, dtype in ((r.depth_mm, np.float32), (r.temp_c, np.float32), (r.occluded, bool), (r.extrapolated, bool)):
            self.assertEqual((a.shape, a.dtype), ((480, 640), dtype))
        self.assertEqual(set(r.age_s), {"tof", "thermal"})
        self.assertTrue(np.isnan(r.temp_c[r.occluded]).all())                  # 被擋住的像素沒有溫度
        self.assertGreater(r.occluded.mean(), 0.01)
        self.assertFalse(np.isnan(r.depth_mm).any())

    def test_modes_and_options(self):
        rgb = [e for e in self.scn.events if e.kind == "rgb"][-1]
        images = {m: self.fusion.render(rgb.data, rgb.t, m).image for m in MODES}
        self.assertTrue((images["rgb"] == rgb.data).all())
        self.assertFalse((images["overlay"] == rgb.data).all())
        cold = images["overlay"][400:, :100] == rgb.data[400:, :100]           # 牆角和環境溫度一樣：保留相機原色
        self.assertGreater(cold.mean(), 0.99)
        for m in ("thermal", "depth"):
            self.assertEqual(images[m].shape, (480, 640, 3))
        with self.assertRaises(ValueError):
            self.fusion.render(rgb.data, rgb.t, "x-ray")
        with self.assertRaises(TypeError):
            Fusion(Calib.nominal(), no_such_option=1)

    def test_no_data_and_rgb_events(self):
        f = Fusion(Calib.nominal())
        img = np.full((480, 640, 3), 90, np.uint8)
        f.push(Event("rgb", 0.0, img))                                         # 相機事件丟給 push 會被忽略
        r = f.render(img, 0.0)
        self.assertTrue(np.isnan(r.depth_mm).all() and np.isnan(r.temp_c).all() and not r.occluded.any())
        self.assertEqual(r.age_s, {"tof": None, "thermal": None})
        self.assertTrue((r.image == img).all())
        f.push(Event("tof", 0.1, np.zeros((8, 8), np.uint16)))                 # 整張無效
        self.assertTrue(np.isnan(f.render(img, 0.2).depth_mm).all())
        small = Fusion(Calib.nominal(), (320, 240))                            # 其他畫面大小
        small.push(Event("tof", 0.1, np.full((8, 8), 700, np.uint16)))
        small.push(Event("thermal", 0.1, np.full((24, 32), 30.0, np.float32)))
        r = small.render(np.full((240, 320, 3), 90, np.uint8), 0.2)
        self.assertEqual(r.depth_mm.shape, (240, 320))
        self.assertTrue(np.allclose(r.depth_mm, 700.0, rtol=0.01))
        self.assertTrue(np.allclose(r.temp_c, 30.0, atol=0.01))

    def test_time_pairing_is_causal(self):
        calib = Calib.nominal()
        calib.latency_s = {"rgb": 0.0, "tof": 0.0, "thermal": 0.3}
        f = Fusion(calib)
        img = np.full((480, 640, 3), 90, np.uint8)
        f.push(Event("thermal", 1.3, np.full((24, 32), 30.0, np.float32)))     # 取樣時間 1.0
        f.push(Event("thermal", 2.0, np.full((24, 32), 50.0, np.float32)))     # 取樣時間 1.7
        r = f.render(img, 1.6)                                                 # 相機 1.6：1.7 那張比相機新，不能用
        self.assertAlmostEqual(r.age_s["thermal"], 0.6, places=6)
        self.assertAlmostEqual(r.ambient_c, 30.0, places=3)
        r = f.render(img, 1.8)
        self.assertAlmostEqual(r.age_s["thermal"], 0.1, places=6)
        f2 = Fusion(calib, time_comp=False)                                    # 不扣延遲：拿最後收到的
        f2.push(Event("thermal", 1.3, np.full((24, 32), 30.0, np.float32)))
        self.assertAlmostEqual(f2.render(img, 1.6).age_s["thermal"], 0.3, places=6)

    def test_picture_kept_for_motion_is_not_windowed(self):
        """留給下一幀比對的那一張要是原本的亮度；被乘過 window 的話，下一次會再乘一遍。"""
        f = Fusion(Calib.nominal())
        for t in (0.0, 0.1, 0.2):
            f.render(np.full((480, 640, 3), 90, np.uint8), t)
        self.assertTrue((f._prev_small == 90).all())

    def test_stale_thermal_fades_out(self):
        rgb = [e for e in self.scn.events if e.kind == "rgb"][-1]
        fresh = self.fusion.render(rgb.data, rgb.t).image
        old = self.fusion.render(rgb.data, rgb.t + 1.2).image                  # 熱像舊了 1.3 秒：顏色變淡
        gone = self.fusion.render(rgb.data, rgb.t + 5.0).image                 # 舊了 5 秒：不上色
        d_fresh = np.abs(fresh.astype(int) - rgb.data).sum()
        d_old = np.abs(old.astype(int) - rgb.data).sum()
        self.assertLess(d_old, 0.8 * d_fresh)
        self.assertGreater(d_old, 0)
        self.assertTrue((gone == rgb.data).all())

    def test_target_at_all_distances(self):
        """evaluate 的目標：完整流程在四個距離的熱點中心誤差都不超過 1 格；不修正視差時近距離一定超過。"""
        for z in evaluate.CUP_DISTANCES:
            scn = self.scn if z == 300 else None
            r = evaluate.eval_cup(z, scn, only=("inf", "full"))
            self.assertLessEqual(r["full"][1], evaluate.TARGET_CELLS, f"{z} mm：{r['full'][1]:.2f} 格")
            self.assertLess(r["full_depth"][1], 5.0, f"{z} mm 的深度誤差 {r['full_depth'][1]:.1f}%")
            if z <= 600:
                self.assertGreater(r["inf"][1], evaluate.TARGET_CELLS, f"{z} mm 不修正視差只差 {r['inf'][1]:.2f} 格？")

    def test_occlusion_removes_ghost(self):
        scn = synth.cup(150)
        with_occ = evaluate.eval_cup(150, scn, only=("full", "no_occ"))
        self.assertLess(with_occ["full_color"][0], 0.3 * with_occ["no_occ_color"][0])    # 誤上色少很多
        self.assertGreater(with_occ["no_occ"][1], evaluate.TARGET_CELLS)

    def test_object_without_visible_edge(self):
        """杯子和牆同色（相機看不到邊緣）、又很近：深度只能靠 ToF 的格子，但熱點不能跑掉。"""
        scn = synth.hard("和牆同色", 150)
        r = evaluate.eval_cup(150, scn, only=("full",))
        self.assertLessEqual(r["full"][1], evaluate.TARGET_CELLS, f"{r['full'][1]:.2f} 格")
        self.assertLess(r["full_color"][1], 10.0)                              # 杯子大部分有上色

    def test_lens_distortion(self):
        calib = Calib.nominal()
        calib.camera.dist = [-0.25, 0.08, 0.0, 0.0, 0.0]
        scn = synth.cup(300, calib=calib)
        fusion, results, _ = evaluate.run(scn)
        self.assertIsNotNone(fusion._undistort)
        _, _, obj = evaluate.truth(scn, fusion, len(results) - 1)
        self.assertLessEqual(evaluate.centroid_error(results[-1], obj, scn.hot, fusion.K[0, 0])[1], 0.3)

    def test_radial_tof(self):
        calib = Calib.nominal()
        calib.tof.radial = True
        scn = synth.cup(300, calib=calib)
        fusion, results, _ = evaluate.run(scn)
        z, _, _ = evaluate.truth(scn, fusion, len(results) - 1)
        self.assertLess(evaluate.depth_error(results[-1], z, scn.calib, fusion.K)[1], 3.0)

    def test_motion_compensation(self):
        for scn, column, true_rate, floor in ((synth.pan(8.0), 1, 57.0, 1.0), (synth.tilt(8.0), 2, 40.0, 0.5)):
            fusion, results, _ = evaluate.run(scn)
            track = np.array(fusion._track)
            rate = np.degrees(np.polyfit(track[2:, 0], track[2:, column], 1)[0])
            self.assertAlmostEqual(rate, true_rate, delta=4.0, msg=scn.name)       # 相位相關量到的轉速（方向也要對）
            r = evaluate.eval_moving(scn)
            self.assertLess(r["扣延遲＋補位移"]["max"], evaluate.TARGET_CELLS, scn.name)
            self.assertGreater(r["都不做"]["mean"], floor, scn.name)
            self.assertLess(r["扣延遲＋補位移"]["mean"], 0.25 * r["都不做"]["mean"], scn.name)

    def test_dataset_round_trip(self):
        root = dataset.DATA_DIR if dataset.DATA_DIR.exists() else None
        folder = tempfile.mkdtemp(prefix="_test_", dir=root)
        try:
            synth.write(self.scn, folder)
            meta = dataset.read_meta(folder)
            self.assertEqual(meta["source"], "synth")
            self.assertEqual(meta["counts"], {"rgb": 10, "tof": 15, "thermal": 8})
            fusion = Fusion(Calib.from_dict(meta["calib"]))
            res = None
            for ev in dataset.read(folder):
                if ev.kind == "rgb":
                    res = fusion.render(ev.data, ev.t)
                else:
                    fusion.push(ev)
            ref = self.results[-1]
            self.assertTrue(np.allclose(res.depth_mm, ref.depth_mm, rtol=1e-3))
            self.assertTrue(np.allclose(res.temp_c, ref.temp_c, atol=0.05, equal_nan=True))
            z = dataset.read_truth(folder, "z_mm")
            self.assertEqual(z.shape, (1, 480, 640))
            self.assertTrue(np.allclose(z[0], self.scn.truth_z[0], atol=0.5))
            self.assertEqual(int(dataset.read_truth(folder, "obj")[0, 240, 330]), self.scn.hot)
        finally:
            shutil.rmtree(folder, ignore_errors=True)


class ViewTest(unittest.TestCase):
    def _run(self, *args: str) -> tuple[int, str]:
        out = io.StringIO()
        with mock.patch.object(sys, "argv", ["view", *args]), contextlib.redirect_stdout(out):
            code = view.main()
        return code, out.getvalue()

    def test_headless_outputs(self):
        root = dataset.DATA_DIR if dataset.DATA_DIR.exists() else None
        folder = Path(tempfile.mkdtemp(prefix="_test_", dir=root))
        try:
            synth.write(synth.cup(300), folder / "data")
            code, text = self._run(str(folder / "data"), "--no-window", "--mode", "thermal",
                                   "--png-dir", str(folder / "png"), "--out", str(folder / "out.mp4"))
            self.assertEqual(code, 0, text)
            self.assertIn("合成資料附的校正", text)                           # 合成資料集用自己附的校正
            self.assertEqual(len(list((folder / "png").glob("frame_*.png"))), 10)
            self.assertEqual(cv2.imread(str(folder / "png" / "frame_000010.png")).shape, (480, 640, 3))
            self.assertGreater((folder / "out.mp4").stat().st_size, 10000)
            calib = Calib.nominal()
            calib.camera.nominal = False
            calib.save(folder / "calib.json")
            code, text = self._run(str(folder / "data"), "--no-window", "--calib", str(folder / "calib.json"))
            self.assertEqual(code, 0, text)
            self.assertIn("ToF、熱像 還是預設值", text)
        finally:
            shutil.rmtree(folder, ignore_errors=True)

    def test_synth_source_and_errors(self):
        code, text = self._run("--synth", "pan8", "--no-window", "--mode", "depth")
        self.assertEqual(code, 0, text)
        self.assertIn("共 10 幀", text)
        code, text = self._run("--synth", "沒有這個", "--no-window")
        self.assertEqual(code, 2)
        self.assertIn("沒有這個情境", text)


class SynthTest(unittest.TestCase):
    def test_tof_reading_model(self):
        wall = np.full(64, 1500.0)
        self.assertAlmostEqual(synth.tof_reading(wall), 1500.0)
        mixed = wall.copy()
        mixed[:4] = 300.0                                                      # 近的表面只佔 6%，回波還是比較強
        self.assertAlmostEqual(synth.tof_reading(mixed), 300.0)
        close = wall.copy()
        close[:32] = 1200.0                                                    # 差不到 600 mm：分不開，讀到中間值
        self.assertTrue(1200.0 < synth.tof_reading(close) < 1500.0)
        self.assertEqual(synth.tof_reading(np.full(64, np.inf)), 0.0)          # 沒有東西：無效
        self.assertEqual(synth.tof_reading(np.full(64, 5000.0)), 0.0)          # 超過量程：無效

    def test_scene_matches_geometry(self):
        scn = synth.cup(300)
        tof = [e for e in scn.events if e.kind == "tof"][0].data
        self.assertEqual((tof.shape, tof.dtype), ((8, 8), np.uint16))
        self.assertTrue(250 < tof.min() < 350 and 1400 < tof.max() < 1600)
        thermal = [e for e in scn.events if e.kind == "thermal"][0].data
        self.assertEqual((thermal.shape, thermal.dtype), ((24, 32), np.float32))
        self.assertTrue(np.isnan(thermal[:, :4]).all() and np.isnan(thermal[:, 28:]).all())          # 和手套一樣沒有資料
        self.assertTrue(np.isfinite(thermal[:, 4:28]).all())
        self.assertAlmostEqual(float(np.nanmedian(thermal)), 25.0, delta=0.3)
        self.assertGreater(float(np.nanmax(thermal)), 55.0)
        # 熱像裡最熱的那一格，位置要和相機裡杯子的位置差一個視差（杯子在熱像上偏右）
        ys, xs = np.nonzero(scn.truth_obj[0] == scn.hot)
        cam_angle = math.degrees(math.atan((xs.mean() - 319.5) / 554.26))
        hot_u = np.nonzero(thermal > 45)[1].mean()
        th_angle = (hot_u - 15.5) * 75.0 / 24
        self.assertAlmostEqual(th_angle - cam_angle, math.degrees(math.atan(41.42 / 340.0)), delta=1.5)
        times = [e.t for e in scn.events]
        self.assertEqual(times, sorted(times))


if __name__ == "__main__":
    unittest.main()
