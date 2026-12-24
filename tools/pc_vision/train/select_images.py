"""挑出有用的公開圖片並下載。標註來自 COCO、LVIS、Open Images，全部放在 D:/TouchSense/train。

COCO 的刀、叉、湯匙、剪刀、手機、滑鼠、遙控器、牙刷標得完整，用 COCO 的；其他類別只有 LVIS 有。
COCO val2017 只拿來驗證，不參加訓練。
"""
import collections
import concurrent.futures as cf
import csv
import json
import random
import threading
from http.client import HTTPConnection, HTTPException, HTTPSConnection
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path("D:/TouchSense/train")
ANN, IMG = ROOT / "ann", ROOT / "img"
COCO = {49: "knife", 48: "fork", 50: "spoon", 87: "scissors", 77: "cell phone", 74: "computer mouse", 75: "remote control",
        90: "toothbrush"}
LVIS = {"pocketknife": "knife", "steak_knife": "knife", "dagger": "knife", "razorblade": "razor blade", "pliers": "pliers",
        "screwdriver": "screwdriver", "pen": "pen", "pencil": "pencil", "needle": "needle", "knitting_needle": "needle",
        "thumbtack": "push pin", "sword": "sword", "ax": "axe", "syringe": "syringe", "skewer": "skewer", "shears": "scissors",
        "marker": "marker", "stapler_(stapling_machine)": "stapler", "chopstick": "chopsticks", "spatula": "spatula",
        "tongs": "tongs", "wrench": "wrench", "can_opener": "can opener"}
OPEN = {"Knife": "knife", "Kitchen knife": "knife", "Dagger": "knife", "Scissors": "scissors", "Screwdriver": "screwdriver",
        "Syringe": "syringe", "Pen": "pen", "Ruler": "ruler", "Human hand": "hand", "Spoon": "spoon", "Fork": "fork",
        "Mobile phone": "cell phone", "Computer mouse": "computer mouse"}
# 每類最多幾張（沒列的全拿）
CAP = {"knife": 1500, "fork": 600, "spoon": 500, "cell phone": 600, "computer mouse": 400, "remote control": 400,
       "toothbrush": 250, "hand": 600, "pen": 400, "chopsticks": 150, "spatula": 200}
MIN_LONG = {"knife": 90, "fork": 90, "spoon": 90, "cell phone": 90, "computer mouse": 70, "remote control": 90, "toothbrush": 90,
            "hand": 200, "scissors": 60, "spatula": 80}      # 太小的物體放大後只剩色塊


def load():
    """檔名 → {url, w, h, split, boxes: [(類別, x, y, w, h, 多邊形或 None)]}"""
    out = {}
    for s in ("train2017", "val2017"):
        d = json.load(open(ANN / f"annotations/instances_{s}.json"))
        info = {i["id"]: i for i in d["images"]}
        crowd = {a["image_id"] for a in d["annotations"] if a["iscrowd"] and a["category_id"] in COCO}
        for a in d["annotations"]:
            if a["category_id"] in COCO and a["image_id"] not in crowd:
                i = info[a["image_id"]]
                e = out.setdefault(i["file_name"], dict(url=i["coco_url"], w=i["width"], h=i["height"],
                                                        split="val" if s == "val2017" else "train", boxes=[]))
                e["boxes"].append((COCO[a["category_id"]], *a["bbox"], a["segmentation"]))
        for i in d["images"]:                                   # LVIS 也要查得到哪些圖有剔除
            i["crowd"] = i["id"] in crowd
        if s == "train2017":
            sizes = {i["id"]: i for i in d["images"]}
        else:
            sizes.update({i["id"]: i for i in d["images"]})
    for s in ("train", "val"):
        d = json.load(open(ANN / f"lvis_v1_{s}.json"))
        names = {c["id"]: LVIS.get(c["name"]) for c in d["categories"]}
        for a in d["annotations"]:
            n = names[a["category_id"]]
            i = sizes.get(a["image_id"])
            if n and i and not i["crowd"]:
                val = "/val2017/" in i["coco_url"]
                e = out.setdefault(i["file_name"], dict(url=i["coco_url"], w=i["width"], h=i["height"],
                                                        split="val" if val else "train", boxes=[]))
                e["boxes"].append((n, *a["bbox"], a["segmentation"]))
    label = {k: OPEN[v] for k, v in csv.reader(open(ANN / "class-descriptions-boxable.csv", encoding="utf8")) if v in OPEN}
    for s in ("validation", "test"):
        got, group = collections.defaultdict(list), set()
        for r in csv.DictReader(open(ANN / f"{s}-annotations-bbox.csv")):
            if r["LabelName"] in label:
                if r["IsGroupOf"] == "1":
                    group.add(r["ImageID"])
                x1, x2, y1, y2 = (float(r[k]) for k in ("XMin", "XMax", "YMin", "YMax"))
                got[r["ImageID"]].append((label[r["LabelName"]], x1, y1, x2 - x1, y2 - y1, None))
        for k, b in got.items():
            if k not in group:                                  # w=h=1：座標是比例，存檔時才知道實際大小（長邊 1024）
                out[k + ".jpg"] = dict(url=f"https://open-images-dataset.s3.amazonaws.com/{s}/{k}.jpg", w=1, h=1, split="train", boxes=b)
    return out


def choose(entries):
    rng, by = random.Random(1), collections.defaultdict(list)
    for name, e in entries.items():
        k = 1024 if e["w"] == 1 else 1
        for n in {b[0] for b in e["boxes"] if max(b[3], b[4]) * k >= MIN_LONG.get(b[0], 40)}:
            by[(e["split"], n)].append(name)
    keep = set()
    for (split, n), names in sorted(by.items()):
        rng.shuffle(names)
        names.sort(key=lambda f: entries[f]["w"] == 1 and n not in ("hand", "ruler"))   # 先用 COCO
        cap = CAP.get(n, 10**9)
        keep.update(names[: cap if split == "train" else cap // 6 + 1])
    return {f: entries[f] for f in sorted(keep)}


local = threading.local()


def get(url):
    """每個執行緒對每台主機只連一次線，之後重複使用（重新連線常要好幾秒）"""
    u = urlsplit(url)
    pool = local.__dict__.setdefault("pool", {})
    for fresh in (False, True):
        if fresh or u.netloc not in pool:
            pool[u.netloc] = (HTTPSConnection if u.scheme == "https" else HTTPConnection)(u.netloc, timeout=20)
        try:
            pool[u.netloc].request("GET", u.path)
            r = pool[u.netloc].getresponse()
            data = r.read()
            return data if r.status == 200 else b""
        except (OSError, HTTPException):
            pool.pop(u.netloc).close()
    return b""


def fetch(item):
    name, e = item
    path = IMG / name
    if path.exists() and path.stat().st_size > 1000:
        return True
    for _ in range(4):
        data = get(e["url"])
        if data[:2] == b"\xff\xd8" and b"\xff\xd9" in data[-64:]:
            path.write_bytes(data)
            return True
    return False


if __name__ == "__main__":
    IMG.mkdir(parents=True, exist_ok=True)
    picked = choose(load())
    count = collections.Counter((e["split"], n) for e in picked.values() for n in {b[0] for b in e["boxes"]})
    print(len(picked), "張：", ", ".join(f"{s[0]}-{n} {c}" for (s, n), c in sorted(count.items())), flush=True)
    with cf.ThreadPoolExecutor(48) as pool:
        ok = list(pool.map(fetch, picked.items()))
    done = {f: e for (f, e), good in zip(picked.items(), ok) if good}
    json.dump(done, open(ROOT / "picked.json", "w"))
    print(f"下載 {len(done)}/{len(picked)}，共 {sum((IMG / f).stat().st_size for f in done) / 1e9:.2f} GB")
