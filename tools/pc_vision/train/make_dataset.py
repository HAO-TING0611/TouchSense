"""把挑好的圖做成像手套鏡頭拍到的樣子，輸出 YOLO 格式到 D:/TouchSense/train/data。

手套鏡頭的特性（2026-12-21 實拍）：物體很近、佔滿畫面、常被切掉一角、方向不定、失焦、四角偏紫偏暗。
  crop  以某個物體為中心裁切，讓它佔畫面 35–110 %
  paste 用標註的輪廓把物體剪下來，加影子貼到素面桌上
每張都隨機轉 0/90/180/270 度，再加模糊、偏色、雜訊、JPEG。
"""
import collections
import json
import os
import random
import shutil
from multiprocessing import Pool
from pathlib import Path

os.environ["OPENBLAS_NUM_THREADS"] = "1"        # 每個程序預設會先佔好幾百 MB，十幾個程序就把記憶體額度用完
import cv2  # noqa: E402
import numpy as np  # noqa: E402

ROOT = Path("D:/TouchSense/train")
IMG, OUT = ROOT / "img", ROOT / "data"
NAMES = ["knife", "scissors", "pliers", "screwdriver", "fork", "pen", "pencil", "razor blade", "needle", "push pin", "sword",
         "axe", "syringe", "skewer", "spoon", "cell phone", "computer mouse", "remote control", "toothbrush", "hand", "marker",
         "stapler", "chopsticks", "ruler", "spatula", "tongs", "wrench", "can opener"]
SHARP = NAMES[:14]
RARE = {"pliers", "screwdriver", "razor blade", "needle", "push pin", "syringe", "axe", "skewer", "wrench", "stapler", "can opener"}
SIZE = (640, 480)
CROPS = {"train": 11000, "val": 900}
PASTES = {"train": 7000, "val": 500}
WEIGHT = {"axe": .3, "sword": .3, "skewer": .3, "push pin": .4, "tongs": .5, "chopsticks": .4, "can opener": .3, "scissors": 3, "knife": 3, "pliers": 2, "screwdriver": 1.5, "razor blade": 1, "pen": 1.5, "pencil": 1, "fork": 1.2, "hand": 1.5}


def entry(name):
    e = PICKED[name]
    img = cv2.imread(str(IMG / name))
    if img is None:
        return None, []
    k = (img.shape[1], img.shape[0]) if e["w"] == 1 else (img.shape[1] / e["w"], img.shape[0] / e["h"])
    return img, [(b[0], b[1] * k[0], b[2] * k[1], b[3] * k[0], b[4] * k[1]) for b in e["boxes"]]


def look(img, rng):
    """手套鏡頭的畫質"""
    h, w = img.shape[:2]
    f = img.astype(np.float32)
    if rng.random() < 0.75:
        f = cv2.GaussianBlur(f, (0, 0), rng.uniform(0.6, 3.0))
    y, x = np.mgrid[0:h, 0:w].astype(np.float32)
    r = np.sqrt(((x - w * rng.uniform(.35, .65)) / w) ** 2 + ((y - h * rng.uniform(.35, .65)) / h) ** 2)[..., None]
    if rng.random() < 0.7:                                      # 外圈偏紫
        f *= 1 + r * np.array([rng.uniform(0, .35), rng.uniform(-.25, 0), rng.uniform(0, .3)], np.float32)
    if rng.random() < 0.6:
        f *= 1 - rng.uniform(.2, .9) * r ** 2
    f *= np.array([rng.uniform(.88, 1.12) for _ in range(3)], np.float32) * rng.uniform(.6, 1.2)
    f = (f - 128) * rng.uniform(.65, 1.1) + 128                 # 對比偏低
    f += np.random.default_rng(rng.getrandbits(32)).normal(0, rng.uniform(0, 5), f.shape).astype(np.float32)
    img = np.clip(f, 0, 255).astype(np.uint8)
    return cv2.imdecode(cv2.imencode(".jpg", img, [1, rng.randint(45, 88)])[1], 1)


def turn(img, boxes, rng):
    k = rng.randrange(4)
    for _ in range(k):
        h = img.shape[0]
        img = cv2.rotate(img, cv2.ROTATE_90_CLOCKWISE)
        boxes = [(n, h - (y + bh), x, bh, bw) for n, x, y, bw, bh in boxes]
    return img, boxes


def clip(boxes, w, h):
    """切掉太多的物體沒有標準答案：留下 35 % 以上才標；剩 10–35 % 的回報 None，這張就不要。"""
    out = []
    for n, x, y, bw, bh in boxes:
        x1, y1, x2, y2 = max(0, x), max(0, y), min(w, x + bw), min(h, y + bh)
        if x2 <= x1 or y2 <= y1:
            continue
        left = (x2 - x1) * (y2 - y1) / max(1e-6, bw * bh)
        if left >= .35:
            if max(x2 - x1, y2 - y1) >= 14:
                out.append((n, x1, y1, x2 - x1, y2 - y1))
        elif left > .10 and n in SHARP:
            return None
    return out


def crop(job):
    split, i, name, target, seed = job
    rng = random.Random(seed)
    img, boxes = entry(name)
    if img is None:
        return None
    options = [b for b in boxes if b[0] == target and max(b[3], b[4]) >= 40]
    if not options:
        return None
    img, boxes = turn(img, boxes, rng)
    options = [b for b in boxes if b[0] == target and max(b[3], b[4]) >= 40]
    n, x, y, bw, bh = max(options, key=lambda b: b[3] * b[4] * rng.uniform(.3, 1))
    H, W = img.shape[:2]
    for _ in range(6):
        s = max(bw / SIZE[0], bh / SIZE[1]) / rng.uniform(.35, 1.1)
        w, h = SIZE[0] * s, SIZE[1] * s
        cx, cy = x + bw / 2 + rng.uniform(-.25, .25) * w, y + bh / 2 + rng.uniform(-.25, .25) * h
        x0, y0 = cx - w / 2, cy - h / 2
        if rng.random() < .9:                                   # 盡量留在原圖裡，少一點素色邊
            x0 = min(max(x0, 0), W - w) if w <= W else (W - w) / 2
            y0 = min(max(y0, 0), H - h) if h <= H else (H - h) / 2
        got = clip([(n_, (a - x0) / s, (b - y0) / s, c / s, d / s) for n_, a, b, c, d in boxes], *SIZE)
        if got and any(b[0] == target for b in got):
            m = np.float32([[1 / s, 0, -x0 / s], [0, 1 / s, -y0 / s]])
            small = cv2.warpAffine(img, m, SIZE, flags=cv2.INTER_AREA if s > 1 else cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT_101)
            # 圖外的部分用素色，不要鏡射出沒標到的第二個物體
            mask = cv2.warpAffine(np.full((H, W), 255, np.uint8), m, SIZE)
            small[mask < 128] = [rng.randint(60, 220)] * 3
            return save(split, f"c{i:05d}", look(small, rng), got)
    return None


def table(rng):
    """素面：底色、慢慢變化的光、細紋；有時加木紋或幾何邊"""
    w, h = SIZE
    base = np.array([rng.uniform(40, 235)] * 3, np.float32) + np.array([rng.uniform(-25, 25) for _ in range(3)], np.float32)
    g = np.random.default_rng(rng.getrandbits(32))
    f = np.ones((h, w, 3), np.float32) * base
    f += cv2.resize(g.normal(0, rng.uniform(4, 28), (4, 5, 1)).astype(np.float32), (w, h), interpolation=cv2.INTER_CUBIC)[..., None]
    grain = g.normal(0, 1, (h, w)).astype(np.float32)
    if rng.random() < .35:                                      # 木紋
        grain = cv2.GaussianBlur(grain, (0, 0), sigmaX=rng.uniform(15, 50), sigmaY=rng.uniform(.8, 2.5))
        grain /= grain.std() + 1e-6
        f += grain[..., None] * rng.uniform(4, 16)
    else:
        grain = cv2.GaussianBlur(grain, (0, 0), rng.uniform(.8, 3))
        f += (grain / (grain.std() + 1e-6))[..., None] * rng.uniform(1, 7)
    if rng.random() < .35:                                      # 桌邊、別的東西的色塊
        for _ in range(rng.randint(1, 3)):
            p = np.array([[rng.randint(-200, w + 200), rng.randint(-200, h + 200)] for _ in range(3)], np.int32)
            layer = f.copy()
            cv2.fillPoly(layer, [p], (rng.uniform(10, 240) + np.array([rng.uniform(-30, 30) for _ in range(3)])).tolist())
            f = layer
    return np.clip(f, 0, 255)


def cutout(name, k, rng):
    """第 k 個物體去背後的圖與遮罩，轉到隨機角度"""
    e = PICKED[name]
    img = cv2.imread(str(IMG / name))
    if img is None:
        return None
    n, x, y, bw, bh, seg = e["boxes"][k]
    mask = np.zeros(img.shape[:2], np.uint8)
    for p in seg:
        cv2.fillPoly(mask, [np.array(p, np.float32).reshape(-1, 2).round().astype(np.int32)], 255)
    x0, y0, x1, y1 = int(x), int(y), int(np.ceil(x + bw)), int(np.ceil(y + bh))
    img, mask = img[y0:y1, x0:x1], cv2.erode(mask[y0:y1, x0:x1], np.ones((3, 3), np.uint8))
    if mask.size == 0 or not mask.any():
        return None
    scale = min(rng.uniform(.35, 1.15) * SIZE[0] / max(bw, bh), 3.0)      # 放大太多只剩色塊
    a = rng.uniform(0, 360)
    m = cv2.getRotationMatrix2D((img.shape[1] / 2, img.shape[0] / 2), a, scale)
    c, s = abs(m[0, 0]), abs(m[0, 1])
    w, h = int(img.shape[1] * c + img.shape[0] * s) + 2, int(img.shape[1] * s + img.shape[0] * c) + 2
    m[:, 2] += w / 2 - img.shape[1] / 2, h / 2 - img.shape[0] / 2
    if rng.random() < .5:
        img, mask = img[:, ::-1], mask[:, ::-1]
    mask = cv2.warpAffine(mask, m, (w, h), flags=cv2.INTER_CUBIC)
    if scale > 1:                                               # 標註輪廓放大後是鋸齒，磨圓
        mask = np.clip((cv2.GaussianBlur(mask, (0, 0), 1.5 * scale).astype(np.float32) - 100) * 5, 0, 255).astype(np.uint8)
    if not (mask > 127).any():
        return None
    return n, cv2.warpAffine(img, m, (w, h), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_REPLICATE), mask


def paste(job):
    split, i, picks, seed = job
    rng = random.Random(seed)
    canvas, boxes, used = table(rng), [], np.zeros(SIZE[::-1], np.uint8)
    for name, k in picks:
        got = cutout(name, k, rng)
        if got is None:
            continue
        n, img, mask = got
        h, w = mask.shape
        for _ in range(8):
            x, y = int(rng.uniform(-.3 * w, SIZE[0] - .7 * w)), int(rng.uniform(-.3 * h, SIZE[1] - .7 * h))
            m = np.float32([[1, 0, x], [0, 1, y]])
            full = cv2.warpAffine(mask, m, SIZE)
            left = np.count_nonzero(full > 127) / max(1, np.count_nonzero(mask > 127))
            if left < .5 or np.count_nonzero(cv2.bitwise_and(full, used)) > .1 * np.count_nonzero(full):
                continue
            ys, xs = np.nonzero(full > 127)
            shade = cv2.GaussianBlur(cv2.warpAffine(full, np.float32([[1, 0, rng.uniform(-22, 22)], [0, 1, rng.uniform(-22, 22)]]), SIZE).astype(np.float32),
                                     (0, 0), rng.uniform(2, 14)) / 255 * rng.uniform(.1, .6)
            canvas *= 1 - shade[..., None]
            alpha = cv2.GaussianBlur(full.astype(np.float32), (0, 0), 1.0)[..., None] / 255
            canvas = canvas * (1 - alpha) + cv2.warpAffine(img, m, SIZE).astype(np.float32) * alpha
            used |= full
            boxes.append((n, int(xs.min()), int(ys.min()), int(xs.max() - xs.min() + 1), int(ys.max() - ys.min() + 1)))
            break
    return save(split, f"p{i:05d}", look(np.clip(canvas, 0, 255).astype(np.uint8), rng), boxes)


def save(split, stem, img, boxes):
    h, w = img.shape[:2]
    cv2.imwrite(str(OUT / "images" / split / f"{stem}.jpg"), img, [1, 90])
    (OUT / "labels" / split / f"{stem}.txt").write_text("".join(
        f"{NAMES.index(n)} {(x + bw / 2) / w:.5f} {(y + bh / 2) / h:.5f} {bw / w:.5f} {bh / h:.5f}\n" for n, x, y, bw, bh in boxes))
    return split, [b[0] for b in boxes]


def start():
    global PICKED
    cv2.setNumThreads(1)
    PICKED = json.load(open(ROOT / "picked.json"))


def jobs():
    rng = random.Random(7)
    whole, cut = collections.defaultdict(list), collections.defaultdict(list)
    for name, e in PICKED.items():
        k_, W, H = (1024, 1024, 1024) if e["w"] == 1 else (1, e["w"], e["h"])
        for k, (n, x, y, bw, bh, seg) in enumerate(e["boxes"]):
            if max(bw, bh) * k_ >= (40 if n in SHARP else 80):
                whole[(e["split"], n)].append(name)
            inside = x > 3 and y > 3 and x + bw < W - 3 and y + bh < H - 3
            if isinstance(seg, list) and inside and max(bw, bh) >= (60 if n in RARE else 120) and min(bw, bh) >= 8:
                cut[(e["split"], n)].append((name, k))
    for split in ("train", "val"):
        def share(pool, total):
            """常見類別多一點，稀少類別每張原圖最多重複 25 次"""
            sets = {n: v for (s, n), v in pool.items() if s == split}
            weight = {n: WEIGHT.get(n, .8 if n in SHARP else .7) for n in sets}
            unit = total / sum(weight.values())
            return {n: min(int(unit * weight[n]), 25 * len(set(map(str, v)))) for n, v in sets.items()}
        i = 0
        for n, c in share(whole, CROPS[split]).items():
            for _ in range(c):
                i += 1
                yield crop, (split, i, rng.choice(whole[(split, n)]), n, rng.getrandbits(40))
        i = 0
        every = [v for (s, n), v in cut.items() if s == split]
        for n, c in share(cut, PASTES[split]).items():
            for _ in range(c):
                i += 1
                more = [rng.choice(rng.choice(every)) for _ in range(rng.choice([0, 0, 1, 1, 2]))]
                yield paste, (split, i, [rng.choice(cut[(split, n)])] + more, rng.getrandbits(40))
        for _ in range(PASTES[split] // 12):                    # 空桌面：什麼都不該認到
            i += 1
            yield paste, (split, i, [], rng.getrandbits(40))


def run(job):
    return job[0](job[1])


if __name__ == "__main__":
    start()
    if OUT.exists():
        shutil.rmtree(OUT)
    for s in ("train", "val"):
        for d in ("images", "labels"):
            (OUT / d / s).mkdir(parents=True)
    work = list(jobs())
    images, count = collections.Counter(), collections.Counter()
    with Pool(8, start) as pool:
        for got in pool.imap_unordered(run, work, 16):
            if got:
                images[got[0]] += 1
                count.update((got[0], n) for n in got[1])
    (OUT / "data.yaml").write_text(f"path: {OUT.as_posix()}\ntrain: images/train\nval: images/val\nnames:\n"
                                   + "".join(f"  {i}: {n}\n" for i, n in enumerate(NAMES)))
    print(dict(images), "工作", len(work))
    for n in NAMES:
        print(f"  {n:15} 訓練 {count[('train', n)]:5}  驗證 {count[('val', n)]:4}")
