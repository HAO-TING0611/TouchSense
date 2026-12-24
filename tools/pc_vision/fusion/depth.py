"""深度圖：64 個 ToF 讀值 → 相機視角的低解析度深度圖（三角網、z-buffer、依相機亮度補洞）。

內部一律用 1/Z（平面在畫面上的 1/Z 是線性的，視差也和 1/Z 成正比）。0 代表「不知道」。

做法（build）
  1. 64 個格中心 × Z → 相機座標 → 低解析度畫面座標。
  2. 相鄰兩格深度比超過 edge_ratio 就是「斷開」。7×7 個四邊形切成 98 個三角形，三邊都沒斷開的才畫（z-buffer）。
  3. 斷開處近的那一側叫「邊界格」。ToF 一格裡只要有一小塊近的表面，讀值就是近的，
     所以邊界格的讀值只代表「這一格裡某個地方有這麼近」，物體真正的邊緣落在這一格的範圍內某處；
     斷開處遠的那一側整格都可信。最外圈的格看不到更外面，也當成邊界格；用鄰格補出來的格也是。
     連續三格的 1/Z 成一直線時是同一個斜面（桌面），不算斷開，那幾格也就不是邊界格。
  4. 把每一格的範圍（四個角 × 該格的 Z）依遠到近畫進相機畫面，得到每個像素屬於哪一格。
     屬於一般格的像素深度「確定」；屬於邊界格的像素「暫定」成那一格的讀值；
     沒被任何一格蓋到的像素（兩台感測器視差造成的空洞、ToF 視野外）「不知道」。
  5. 從確定的像素出發，沿著相機亮度相近的鄰居擴散（亮度差 ≤ tau 才能通過），碰到相機看到的邊緣就停。
     暫定的像素遇到深度相近的鄰居（同一個表面）就確認自己的值；遇到「明顯比這一格的表面還遠」的深度就被蓋過去
     （背景從邊界格裡露出來）；不知道的像素什麼都收。確認或收下之後就不再變，並且可以繼續傳給別人。
     擴散不到的暫定像素維持自己那一格的讀值。
  6. 邊界格如果幾乎整格都被背景蓋掉（相機分不出邊緣），整格還原成自己的讀值：寧可把近的物體畫大一點
     （近物畫大只會讓熱像邊緣多一圈，畫小會讓物體的一部分對到背景的溫度）。
     還不知道的像素沿著亮度最像的區域補滿：亮度門檻每次加倍，直到沒有洞。
"""
from __future__ import annotations

import cv2
import numpy as np

from . import geometry as geo
from .calib import TOF_N, Tof

_STEPS = [(0, 1), (1, 0), (1, 1), (1, -1)]                    # 右、下、右下、左下：每一對鄰格只算一次
_NEIGHBOURS = [(dy, dx) for dy in (-1, 0, 1) for dx in (-1, 0, 1) if (dy, dx) != (0, 0)]
_FIX = 3                                                      # fillConvexPoly 的小數位數（1/8 像素）


def _pair(dy: int, dx: int, n: int = TOF_N):
    """相鄰兩格 (a, b = a + (dy, dx)) 的切片。"""
    ya, yb = (slice(0, n - dy), slice(dy, n))
    xa, xb = (slice(0, n - dx), slice(dx, n)) if dx >= 0 else (slice(-dx, n), slice(0, n + dx))
    return (ya, xa), (yb, xb)


def breaks(z: np.ndarray, ratio: float) -> dict[tuple[int, int], np.ndarray]:
    """四個方向上相鄰兩格之間有沒有斷開（深度比超過 ratio，或其中一格沒有值）。"""
    out = {}
    for dy, dx in _STEPS:
        a, b = _pair(dy, dx)
        with np.errstate(invalid="ignore"):
            out[(dy, dx)] = ~(np.maximum(z[a], z[b]) <= ratio * np.minimum(z[a], z[b]))
    return out


def surface_breaks(z: np.ndarray, brk: dict, planar: float, max_ratio: float = 1.8) -> dict[tuple[int, int], np.ndarray]:
    """斷開的地方裡，哪些其實是同一個斜面（不算物體的邊緣）。回傳扣掉這些之後的斷開。

    平面在畫面上的 1/Z 是線性的：同一方向連續三格 p、q、r 的 |1/Zp − 2/Zq + 1/Zr| ≤ planar × 1/Zq，
    而且相鄰兩格的深度比都不超過 max_ratio（再斜下去 ToF 也量不準）時，p–q 和 q–r 算同一個表面。
    桌面遠端相鄰兩格的深度比常超過 1.2，沒有這一條會整張桌面都被當成物體邊緣。planar = 0 就不判斷。
    斜向的一對，如果繞過旁邊那一格的兩段都是同一個表面，也算同一個表面。
    只用來決定「哪一格是邊界格」，不用來畫三角網：三格剛好成一直線的巧合不少，畫成斜面會錯得更多。
    """
    if planar <= 0:
        return brk
    with np.errstate(divide="ignore", invalid="ignore"):
        inv = 1.0 / z
    n = z.shape[0]
    out = {}
    for (dy, dx), cut in brk.items():
        flat = np.zeros((n, n), bool)                                 # flat[q]：以 q 為中心的三格成一直線
        ys, xs = slice(dy, n - dy), slice(abs(dx), n - abs(dx))
        q = inv[ys, xs]
        p = inv[ys.start - dy:ys.stop - dy, xs.start - dx:xs.stop - dx]
        r = inv[ys.start + dy:ys.stop + dy, xs.start + dx:xs.stop + dx]
        with np.errstate(invalid="ignore"):
            flat[ys, xs] = ((np.abs(p - 2 * q + r) <= planar * q)
                            & (np.maximum(p, q) <= max_ratio * np.minimum(p, q)) & (np.maximum(q, r) <= max_ratio * np.minimum(q, r)))
        a, b = _pair(dy, dx)
        out[(dy, dx)] = cut & ~(flat[a] | flat[b])                    # 這一對的任一端是某條直線的中心
    h, v = out[(0, 1)], out[(1, 0)]                                   # h[r, c]：(r, c)–(r, c+1)；v[r, c]：(r, c)–(r+1, c)
    around = ~(h[:-1, :] | v[:, 1:]) | ~(v[:, :-1] | h[1:, :])        # 四邊形 a b / d e：a→b→e 或 a→d→e 都連續
    out[(1, 1)] = out[(1, 1)] & ~around
    around = ~(h[:-1, :] | v[:, :-1]) | ~(v[:, 1:] | h[1:, :])        # b→a→d 或 b→e→d
    out[(1, -1)] = out[(1, -1)] & ~around
    return out


def front_zones(z: np.ndarray, brk: dict) -> np.ndarray:
    """邊界格：和某個鄰格斷開，而且自己是比較近的那一個。"""
    front = np.zeros(z.shape, bool)
    for (dy, dx), cut in brk.items():
        a, b = _pair(dy, dx)
        with np.errstate(invalid="ignore"):
            front[a] |= cut & (z[a] < z[b])
            front[b] |= cut & (z[b] < z[a])
    return front


def triangles(z: np.ndarray, brk: dict | None = None, ratio: float = 1.2) -> tuple[np.ndarray, np.ndarray]:
    """8×8 個點 → 7×7 個四邊形 → 98 個三角形。每個四邊形沿「兩端深度比較接近」的對角線切。
    回傳 ((98, 3) 頂點編號（列優先 0–63）、哪些三角形三邊都沒斷開)。"""
    brk = breaks(z, ratio) if brk is None else brk
    n = TOF_N
    with np.errstate(divide="ignore", invalid="ignore"):
        inv = 1.0 / z
    tris, smooth = [], []
    for r in range(n - 1):
        for c in range(n - 1):
            a, b, d, e = r * n + c, r * n + c + 1, (r + 1) * n + c, (r + 1) * n + c + 1     # a b / d e
            top, bottom = brk[(0, 1)][r, c], brk[(0, 1)][r + 1, c]
            left, right = brk[(1, 0)][r, c], brk[(1, 0)][r, c + 1]
            ae, bd = brk[(1, 1)][r, c], brk[(1, -1)][r, c]
            use_ae = (not ae and bd) or (ae == bd and not abs(inv[r, c] - inv[r + 1, c + 1]) > abs(inv[r, c + 1] - inv[r + 1, c]))
            if use_ae:
                tris += [(a, b, e), (a, e, d)]
                smooth += [not (top or right or ae), not (ae or bottom or left)]
            else:
                tris += [(a, b, d), (b, e, d)]
                smooth += [not (top or bd or left), not (right or bottom or bd)]
    return np.asarray(tris, dtype=np.intp), np.asarray(smooth, dtype=bool)


def rasterize(u: np.ndarray, v: np.ndarray, value: np.ndarray, tris: np.ndarray, size: tuple[int, int]) -> np.ndarray:
    """把三角形畫進 (高, 寬) 的圖，頂點的 value 在三角形內線性內插，重疊的地方取最大值。
    value 放 1/Z 時「取最大」就是 z-buffer（近的蓋掉遠的）。沒畫到的地方是 0。"""
    w, h = size
    out = np.zeros((h, w), np.float32)
    if len(tris) == 0:
        return out
    x = u[tris].astype(np.float32)                  # (T, 3)
    y = v[tris].astype(np.float32)
    val = value[tris].astype(np.float32)
    # 只算所有三角形外框裡的像素
    c0, c1 = max(0, int(np.floor(x.min()))), min(w - 1, int(np.ceil(x.max())))
    r0, r1 = max(0, int(np.floor(y.min()))), min(h - 1, int(np.ceil(y.max())))
    if c1 < c0 or r1 < r0:
        return out
    px = np.tile(np.arange(c0, c1 + 1, dtype=np.float32), r1 - r0 + 1)[None, :]
    py = np.repeat(np.arange(r0, r1 + 1, dtype=np.float32), c1 - c0 + 1)[None, :]
    x0, x1, x2 = x[:, 0:1], x[:, 1:2], x[:, 2:3]
    y0, y1, y2 = y[:, 0:1], y[:, 1:2], y[:, 2:3]
    area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
    ok = np.abs(area) > 1e-6
    area = np.where(ok, area, 1.0)
    w0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) / area
    w1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) / area
    w2 = 1.0 - w0 - w1
    inside = (w0 >= -1e-4) & (w1 >= -1e-4) & (w2 >= -1e-4) & ok
    img = np.where(inside, w0 * val[:, 0:1] + w1 * val[:, 1:2] + w2 * val[:, 2:3], 0.0)
    out[r0:r1 + 1, c0:c1 + 1] = img.max(axis=0).reshape(r1 - r0 + 1, c1 - c0 + 1)
    return out


def spread(inv: np.ndarray, limit: np.ndarray, lum: np.ndarray, tau: float, source: np.ndarray | None = None,
           same: float = 0.0) -> np.ndarray:
    """深度往鄰居擴散，每一輪走一格（8 個方向），直到沒有像素能再收為止。

    limit：每個像素願意接受的 1/Z 上限。inf = 還不知道深度，什麼都收；0 = 已經確定，不收；
           其他值 = 這個像素目前的深度只是暫定的，比這個值還遠的深度可以蓋過去（背景從邊界格裡露出來）。
    tau：只有亮度差 ≤ tau 的相鄰像素之間才能通過（碰到相機看到的邊緣就停）。
    source：哪些像素可以借給別人（None = 有值的都可以）；剛確定的像素也會加入。
    same：> 1 時，暫定的像素如果鄰居的深度和自己相近（比值在 same 以內），就保留自己的值並且變成確定
          （同一個表面一路確認過去）。
    同一輪有好幾個鄰居可以借時借最遠的。原地修改 inv、limit、source，回傳 inv。
    """
    h, w = inv.shape
    views = []
    for dy, dx in _NEIGHBOURS:                      # 目標 [yt, xt] 向 [yn, xn] 借
        yt, yn = (slice(0, h - dy), slice(dy, h)) if dy >= 0 else (slice(-dy, h), slice(0, h + dy))
        xt, xn = (slice(0, w - dx), slice(dx, w)) if dx >= 0 else (slice(-dx, w), slice(0, w + dx))
        views.append(((yt, xt), (yn, xn), np.abs(lum[yt, xt] - lum[yn, xn]) <= tau))
    got = np.empty((h, w), np.float32)
    for _ in range(w + h):
        got.fill(np.inf)
        give = inv if source is None else np.where(source, inv, 0.0)
        for tgt, src, ok in views:
            cand, own, lim = give[src], inv[tgt], limit[tgt]
            cand = np.where(ok & (cand > 0), cand, np.inf)
            if same > 1.0:                          # 同一個表面：收下的是自己原本的值
                keep = (lim > 0) & (own > 0) & (cand <= own * same) & (cand >= lim)
                cand = np.where(keep, own, np.where(cand < lim, cand, np.inf))
            else:
                cand = np.where(cand < lim, cand, np.inf)
            np.minimum(got[tgt], cand, out=got[tgt])
        new = got < np.inf
        if not new.any():
            break
        inv[new] = got[new]
        limit[new] = 0.0
        if source is not None:
            source |= new
    return inv


def fill_rest(inv: np.ndarray, lum: np.ndarray, tau: float) -> np.ndarray:
    """把還不知道深度的像素補滿：亮度門檻從 tau 開始，每次加倍，各擴散到停為止。
    先沿著亮度最像的區域長，顏色差很多的地方最後才補。原地修改 inv。"""
    limit = np.where(inv > 0, 0.0, np.inf).astype(np.float32)
    while tau < 600 and (limit > 0).any():
        spread(inv, limit, lum, tau)
        tau *= 2
    return inv


def build(tof: Tof, z: np.ndarray, K_low: np.ndarray, low: tuple[int, int], lum_low: np.ndarray,
          trusted: np.ndarray | None = None, motion: np.ndarray | None = None, edge_ratio: float = 1.2,
          fill: str = "guided", tau: float = 8.0, min_cover: float = 0.04, planar: float = 0.15) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """ToF 的 Z（8×8，NaN = 沒有）→ 相機視角的低解析度深度圖。

    trusted：哪幾格是真的量到的（False = 用鄰格補的，當成邊界格處理）。
    motion：3×3 旋轉，把 ToF 取樣當時相機座標裡的點轉到現在（時間補償）；None = 不補償。
    fill："guided" 是檔頭說的做法；"nearest" 只畫三角網，洞和視野外一律借最近的已知深度（對照用）。
    回傳 (1/Z，0 = 完全沒有資料；可信度 0–1；外推區：ToF 視野以外，深度是借來的)。
    """
    w, h = low
    z = np.asarray(z, dtype=np.float64)
    valid = np.isfinite(z) & (z > 1.0)
    empty = (np.zeros((h, w), np.float32), np.zeros((h, w), np.float32), np.ones((h, w), bool))
    if not valid.any():
        return empty
    zs = np.where(valid, z, np.nan)

    def project(rays: np.ndarray, depth: np.ndarray):
        p = geo.to_camera(tof, rays * depth[..., None])
        if motion is not None:
            p = p @ motion.T
        with np.errstate(divide="ignore", invalid="ignore"):
            ok = p[..., 2] > 1.0
            return (np.where(ok, K_low[0, 0] * p[..., 0] / p[..., 2] + K_low[0, 2], np.nan),
                    np.where(ok, K_low[1, 1] * p[..., 1] / p[..., 2] + K_low[1, 2], np.nan), np.where(ok, 1.0 / p[..., 2], 0.0))

    # 1–2. 格中心的三角網
    u, v, inv_c = project(geo.tof_rays(tof), zs)
    brk = breaks(zs, edge_ratio)
    tris, smooth = triangles(zs, brk)
    uf, vf, invf = u.reshape(-1), v.reshape(-1), inv_c.reshape(-1)
    seen = np.isfinite(uf[tris]).all(axis=1) & (invf[tris] > 0).all(axis=1)
    mesh = rasterize(np.nan_to_num(uf), np.nan_to_num(vf), invf, tris[smooth & seen], low)

    # 4. 每一格的範圍：四個角 × 該格的 Z，依遠到近畫（近的蓋掉遠的）
    cx = (np.arange(TOF_N + 1) - 0.5 - tof.cx) / tof.fx              # 9 條格線
    cy = (np.arange(TOF_N + 1) - 0.5 - tof.cy) / tof.fy
    zone = np.full((h, w), -1.0, np.float32)
    quads = {}
    for k in np.argsort(-np.where(valid, z, -np.inf).reshape(-1)):
        r, c = divmod(int(k), TOF_N)
        if not valid[r, c]:
            continue
        rays = np.array([[cx[c], cy[r], 1.0], [cx[c + 1], cy[r], 1.0], [cx[c + 1], cy[r + 1], 1.0], [cx[c], cy[r + 1], 1.0]])
        qu, qv, qi = project(rays, np.full(4, z[r, c]))
        if not (qi > 0).all():
            continue
        quads[int(k)] = np.stack([qu, qv], axis=-1)
        cv2.fillConvexPoly(zone, np.round(quads[int(k)] * (1 << _FIX)).astype(np.int32), float(k), shift=_FIX)
    if not quads:
        return empty
    zone_i = zone.astype(np.int32)
    covered = zone_i >= 0
    own = np.where(covered, invf[np.maximum(zone_i, 0)], 0.0).astype(np.float32)       # 該格自己的讀值
    hull = np.zeros((h, w), np.uint8)
    pts = np.concatenate(list(quads.values())).astype(np.float32)
    cv2.fillConvexPoly(hull, np.round(cv2.convexHull(pts).reshape(-1, 2) * (1 << _FIX)).astype(np.int32), 1, shift=_FIX)
    in_fov = hull > 0

    # 三角網的值只在和該格讀值相符時採用（視差會讓遠處的三角形伸到近物後面）
    with np.errstate(divide="ignore", invalid="ignore"):
        agree = (mesh > 0) & (np.maximum(mesh, own) <= edge_ratio * np.minimum(mesh, own))
    near = np.where(agree, mesh, own)

    if fill == "nearest":
        inv = np.where(mesh > 0, mesh, 0.0).astype(np.float32)
        ui, vi = np.round(np.nan_to_num(uf, nan=-1)).astype(int), np.round(np.nan_to_num(vf, nan=-1)).astype(int)
        on = (invf > 0) & (ui >= 0) & (ui < w) & (vi >= 0) & (vi < h)
        np.maximum.at(inv, (vi[on], ui[on]), invf[on].astype(np.float32))               # 孤立的點至少留自己那一格
        measured = inv > 0
        fill_rest(inv, np.zeros((h, w), np.float32), 1.0)
        conf = np.where(measured, 1.0, np.where(in_fov, 0.6, 0.3)).astype(np.float32)
        return inv, conf, ~in_fov

    # 3. 邊界格：斷開處近的那一側、最外圈（看不到外面，不知道邊緣在不在格子裡）、用鄰格補的
    edge = surface_breaks(zs, brk, planar)
    unsure = front_zones(zs, edge)
    unsure[[0, -1], :] = True
    unsure[:, [0, -1]] = True
    if trusted is not None:
        unsure |= ~np.asarray(trusted, dtype=bool)
    # 每一格「自己這個表面」最遠到哪裡：自己和同一個表面的鄰格裡最遠的。比這個還遠 edge_ratio 倍的才算背景
    inv_zone = np.where(valid, 1.0 / zs, np.inf)
    reach = inv_zone.copy()
    for (dy, dx), cut in edge.items():
        pa, pb = _pair(dy, dx)
        reach[pa] = np.where(cut, reach[pa], np.minimum(reach[pa], inv_zone[pb]))
        reach[pb] = np.where(cut, reach[pb], np.minimum(reach[pb], inv_zone[pa]))

    zone_of = np.maximum(zone_i, 0)
    certain = covered & ~unsure.reshape(-1)[zone_of]
    mine = covered & ~certain                                          # 邊界格的像素：先暫定成自己那一格的讀值
    inv = np.where(covered, near, 0.0).astype(np.float32)
    limit = np.where(certain, 0.0, np.where(mine, (reach / edge_ratio).reshape(-1)[zone_of], np.inf)).astype(np.float32)
    start = inv.copy()

    # 5. 沿著亮度相近的鄰居擴散，從確定的像素出發。暫定的像素遇到同一個表面就確認，遇到明顯更遠的背景就被蓋過去
    #    亮度先做 3×3 中位數：一格寬的細線（磁磚縫、電線）不該擋住擴散，物體的邊緣則不受影響
    lum = cv2.medianBlur(lum_low, 3).astype(np.float32)
    spread(inv, limit, lum, tau, source=certain.copy(), same=edge_ratio)
    # 6. 整格幾乎都被背景蓋掉的邊界格：相機分不出邊緣，整格還原成自己的讀值
    n_zone = np.bincount(zone_i[mine], minlength=TOF_N * TOF_N)
    n_kept = np.bincount(zone_i[mine & (inv == start)], minlength=TOF_N * TOF_N)
    lost = (n_zone > 0) & (n_kept < min_cover * n_zone)
    if trusted is not None:
        lost &= np.asarray(trusted, dtype=bool).reshape(-1)
    restore = mine & lost[zone_of]
    inv[restore] = start[restore]
    #    還不知道的像素（視差造成的空洞、ToF 視野外）：沿著亮度最像的區域補滿
    fill_rest(inv, lum, tau)

    conf = np.where(certain, 1.0, np.where(in_fov, 0.6, 0.3)).astype(np.float32)
    conf[inv <= 0] = 0.0
    return inv, conf, ~in_fov
