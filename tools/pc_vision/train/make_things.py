"""把日用品的名稱加進尖銳物模型的資料集：一個模型同時認尖銳物和「大概是什麼東西」，手機不用多跑一套。

    make_things.py pick     從 COCO、LVIS 的標註挑出日用品，和 picked.json 合併成 picked_all.json（約半分鐘，會用到幾 GB 記憶體）
    make_things.py          輸出 D:/TouchSense/train/data_all：make_dataset.py 原本的圖（補上日用品的標註），加上以日用品為主角的圖
    make_things.py finish   訓練完，把 runs/all1 配上完整的名稱清單，存成 D:/TouchSense/models/touchsense-all1.pt

只用 select_images.py 為尖銳物下載的那批圖，不另外下載。COCO val2017 只拿來驗證。
"""
import collections
import json
import random
import shutil
import sys
from multiprocessing import Pool
from pathlib import Path

import make_dataset as md

ROOT = md.ROOT
PICKED, OUT = ROOT / "picked_all.json", ROOT / "data_all"

# 新增的名稱 → 標註裡的類別。COCO 的每張圖都標得完整；LVIS 只標了部分圖，漏標的不少
COCO = {
    "cup": "cup", "wine glass": "wine glass", "bottle": "bottle", "bowl": "bowl", "apple": "apple", "banana": "banana", "orange fruit": "orange",
    "keyboard": "keyboard", "laptop": "laptop", "book": "book", "bag": "handbag,backpack", "umbrella": "umbrella", "vase": "vase",
    "potted plant": "potted plant", "toy": "teddy bear", "food": "pizza,cake,sandwich,donut,hot dog,carrot,broccoli", "person": "person",
}
LVIS = {
    "plate": "plate paper_plate saucer dish platter", "cooking pot": "pot pan_(for_cooking) frying_pan wok saucepan pan_(metal_container) casserole",
    "kettle": "kettle teapot coffeepot pitcher_(vessel_for_liquid)", "tin can": "can pop_(soda) jar saltshaker pepper_mill",
    "cutting board": "chopping_board", "tray": "tray", "basket": "basket", "headphones": "earphone headset", "camera": "camera",
    "book": "notebook notepad magazine", "paper": "newspaper envelope receipt map", "adhesive tape": "tape_(sticky_cloth_or_paper)",
    "box": "box carton crate", "bag": "plastic_bag tote_bag shopping_bag", "wallet": "wallet pouch", "key": "key",
    "eyeglasses": "spectacles sunglasses goggles", "wristwatch": "watch", "napkin": "napkin paper_towel tissue_paper toilet_tissue",
    "towel": "towel hand_towel bath_towel dishtowel", "candle": "candle", "light bulb": "lightbulb", "toy": "toy doll figurine", "faucet": "faucet",
}
NEW = list(dict.fromkeys([*COCO, *LVIS]))
NAMES = md.NAMES + NEW
PER_CLASS = {"train": (230, 80), "val": (12, 0)}       # 每種日用品裁切、貼圖各幾張
WEIGHT = {"cup": 2.2, "bottle": 2, "bowl": 1.5, "tin can": 1.3, "food": .6, "person": .6}
REPEAT = 6                                              # 稀少類別同一個物體最多重複幾次
OFFSET = 50000                                          # 檔名編號，和原本的圖錯開


def pick():
    out, sizes = json.load(open(ROOT / "picked.json")), {}
    before = {name: len(e["boxes"]) for name, e in out.items()}
    coco = {w: name for name, words in COCO.items() for w in words.split(",")}
    lvis = {w: name for name, words in LVIS.items() for w in words.split()}
    for s in ("train2017", "val2017"):
        d = json.load(open(ROOT / f"ann/annotations/instances_{s}.json"))
        names = {c["id"]: coco.get(c["name"]) for c in d["categories"]}
        info = {i["id"]: i["file_name"] for i in d["images"] if i["file_name"] in out}
        sizes.update(info)
        for a in d["annotations"]:
            n = names[a["category_id"]]
            if n and a["image_id"] in info and not a["iscrowd"]:
                out[info[a["image_id"]]]["boxes"].append((n, *a["bbox"], a["segmentation"]))
        del d
    for s in ("train", "val"):
        d = json.load(open(ROOT / f"ann/lvis_v1_{s}.json"))
        names = {c["id"]: lvis.get(c["name"]) for c in d["categories"]}
        for a in d["annotations"]:
            n = names[a["category_id"]]
            if n and a["image_id"] in sizes:
                out[sizes[a["image_id"]]]["boxes"].append((n, *a["bbox"], a["segmentation"]))
        del d
    json.dump(out, open(PICKED, "w"))
    count = collections.Counter((e["split"], b[0]) for name, e in out.items() for b in e["boxes"][before[name]:] if max(b[3], b[4]) >= 50)
    print(len(out), "張，新增：", ", ".join(f"{n} {count['train', n]}/{count['val', n]}" for n in NEW))


def finish():
    """原本尖銳物模型的名稱全部照舊，日用品接在後面；手套和手機程式只看名稱，順序不影響。

    無害的名稱一個都不能少：少了夾子，六角扳手就會被認成剪刀。
    """
    import train                                            # 設定快取位置、CLIP 用已經下載的

    names = list(dict.fromkeys([*train.YOLOWorld(str(train.MODELS / "touchsense-sharp1.pt")).names.values(), *NEW]))
    model = train.YOLOWorld(str(ROOT / "runs/all1/weights/best.pt"))
    model.set_classes(names)
    model.save(str(train.MODELS / "touchsense-all1.pt"))
    print(len(names), "個名稱 →", train.MODELS / "touchsense-all1.pt")


def start():
    """每個工作程序：make_dataset 的函式改用合併後的名稱、標註與輸出位置。"""
    md.cv2.setNumThreads(1)
    md.PICKED, md.NAMES, md.OUT = json.load(open(PICKED)), NAMES, OUT


def things(picked):
    rng = random.Random(11)
    for split, (crops, pastes) in PER_CLASS.items():
        whole, cut = collections.defaultdict(list), collections.defaultdict(list)
        for name, e in picked.items():
            if e["split"] != split or e["w"] == 1:              # Open Images 沒有日用品的標註
                continue
            for k, (n, x, y, bw, bh, seg) in enumerate(e["boxes"]):
                if max(bw, bh) >= 50 and min(bw, bh) >= 12:
                    whole[n].append(name)
                    if isinstance(seg, list) and max(bw, bh) >= 90 and min(x, y, e["w"] - x - bw, e["h"] - y - bh) > 3 and n not in ("person", "food"):
                        cut[n].append((name, k))
        i, every = OFFSET, list(cut.values())
        for n in NEW:
            for _ in range(min(int(crops * WEIGHT.get(n, 1)), REPEAT * len(whole[n]))):
                i += 1
                yield md.crop, (split, i, rng.choice(whole[n]), n, rng.getrandbits(40))
            for _ in range(min(int(pastes * WEIGHT.get(n, 1)), REPEAT * len(cut[n]))):
                i += 1
                more = [rng.choice(rng.choice(every)) for _ in range(rng.choice([0, 0, 1, 1, 2]))]
                yield md.paste, (split, i, [rng.choice(cut[n])] + more, rng.getrandbits(40))


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    if sys.argv[1:] in (["pick"], ["finish"]):
        pick() if sys.argv[1] == "pick" else finish()
        sys.exit()
    if OUT.exists():
        shutil.rmtree(OUT)
    for s in PER_CLASS:
        for d in ("images", "labels"):
            (OUT / d / s).mkdir(parents=True)
    md.start()                                                  # 原本的圖照原本的順序和亂數，只是標註變多
    todo, count = list(md.jobs()) + list(things(json.load(open(PICKED)))), collections.Counter()
    random.Random(3).shuffle(todo)
    with Pool(7, start) as pool:
        for done in pool.imap_unordered(md.run, todo, chunksize=16):
            if done:
                count.update((done[0], n) for n in set(done[1]) or {"（空）"})
    (OUT / "data.yaml").write_text(f"path: {OUT.as_posix()}\ntrain: images/train\nval: images/val\nnames:\n" + "".join(f"  {i}: {n}\n" for i, n in enumerate(NAMES)), encoding="utf-8")
    for s in PER_CLASS:
        print(s, len(list((OUT / "images" / s).glob("*.jpg"))), "張：", ", ".join(f"{n} {c}" for (a, n), c in sorted(count.items()) if a == s))
