"""实验一评测集的候选图：从 WOTR 的人工标注（VOC）按规则推出本项目分类的预标签，分层抽样（规划 §6.1.5、R24）。

预标签只是给标注人的起点，最终标签由人在 label_server.py 的网页里逐张确认或修改。规则只用 WOTR 自带的人工标注框，
不用大模型预标，免得评测结果偏向被测模型（《公开数据来源》“评测集要自己重新标注”）。

规则（重叠 = 两框交集面积 / 物体框面积）：
    A01 盲道被车辆占压：car、truck、bus、motorcycle、bicycle、tricycle 和 blind_road 重叠 ≥ 30%
    A02 盲道被杂物占用：ashcan、roadblock、reflective_cone、warning_column、fire_hydrant、pole、tree、sign
        和 blind_road 重叠 ≥ 30%
    C02 施工围挡或临时封闭：roadblock、reflective_cone 合计 ≥ 2 个，没有 blind_road
    C01 人行道被占：没有 blind_road 和 crosswalk，画面下半部有 motorcycle、bicycle、tricycle、car 的大框（≥ 画面 8%）
    INVALID（正常路面，负样本）：有 blind_road 或 crosswalk，画面里没有车辆和 ashcan、roadblock、reflective_cone、
        warning_column、fire_hydrant（行人、树、杆、标志可以有）
校准集从 WOTR 的 val 抽、测试集从 test 抽；不要 876×657 的图（PTL 收进来的路口照片，和人行道障碍无关）。
WOTR 只能自然覆盖 A01、A02、C01、C02 和负样本，达不到规划“≥ 12 类”的要求，报告里写明；标注时看到别的问题可以改成别的类。

在 test 环境运行（仓库根目录）：
    python -I -X utf8 ml/eval/wotr_select.py --wotr build/datasets/wotr/WOTR --out ml/eval/exp1/candidates.csv
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import random
import xml.etree.ElementTree as ET
from collections import Counter

VEHICLES = {"car", "truck", "bus", "motorcycle", "bicycle", "tricycle"}
CLUTTER = {"ashcan", "roadblock", "reflective_cone", "warning_column", "fire_hydrant", "pole", "tree", "sign"}
BARRIERS = {"roadblock", "reflective_cone"}
SMALL_VEHICLES = {"motorcycle", "bicycle", "tricycle", "car"}
# 负样本里不许出现的东西（行人、树、杆、标志、狗、红绿灯可以有）
OBSTACLES = VEHICLES | {"ashcan", "roadblock", "reflective_cone", "warning_column", "fire_hydrant"}
OVERLAP = 0.3
BIG_BOX = 0.08
SKIP_SIZE = (876, 657)
# 每个集合各类的目标张数（不够时有多少取多少）
TARGETS = {
    "calib": {"A01": 25, "A02": 25, "C02": 15, "C01": 10, "INVALID": 20},
    "test": {"A01": 45, "A02": 45, "C02": 25, "C01": 15, "INVALID": 30},
}
SPLIT_FILES = {"calib": "val.txt", "test": "test.txt"}
SEVERITY = {"A01": 3, "A02": 3, "C01": 3, "C02": 4, "INVALID": 0}


def read_voc(path: str) -> tuple[int, int, list[tuple[str, float, float, float, float]]]:
    root = ET.parse(path).getroot()
    size = root.find("size")
    w, h = int(size.findtext("width")), int(size.findtext("height"))
    objs = []
    for o in root.iter("object"):
        b = o.find("bndbox")
        objs.append((o.findtext("name"), *(float(b.findtext(k)) for k in ("xmin", "ymin", "xmax", "ymax"))))
    return w, h, objs


def overlap(a: tuple, b: tuple) -> float:
    """a 被 b 盖住的比例（交集 / a 的面积）。"""
    ix = max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    iy = max(0.0, min(a[4], b[4]) - max(a[2], b[2]))
    area = (a[3] - a[1]) * (a[4] - a[2])
    return ix * iy / area if area > 0 else 0.0


def suggest(w: int, h: int, objs: list) -> tuple[str, str] | None:
    """返回 (预标签, 依据)；规则都不符合时返回 None（不进候选）。"""
    roads = [o for o in objs if o[0] == "blind_road"]
    names = Counter(o[0] for o in objs)
    if roads:
        for kind, group in (("A01", VEHICLES), ("A02", CLUTTER)):
            hits = sorted({o[0] for o in objs if o[0] in group and any(overlap(o, r) >= OVERLAP for r in roads)})
            if hits:
                return kind, f"{'、'.join(hits)} 压在 blind_road 上"
        if not any(n in OBSTACLES for n in names):
            return "INVALID", "有 blind_road，画面里没有车辆和杂物"
        return None
    barriers = sum(names[n] for n in BARRIERS)
    if barriers >= 2:
        return "C02", f"roadblock/reflective_cone 共 {barriers} 个"
    if "crosswalk" not in names:
        for o in objs:
            if o[0] in SMALL_VEHICLES and o[4] > h / 2 and (o[3] - o[1]) * (o[4] - o[2]) >= BIG_BOX * w * h:
                return "C01", f"画面下半部有大的 {o[0]}"
        return None
    if not any(n in OBSTACLES for n in names):
        return "INVALID", "有 crosswalk，画面里没有车辆和杂物"
    return None


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--wotr", required=True, help="解压后的 WOTR 目录（含 Annotations、JPEGImages、ImageSets）")
    ap.add_argument("--out", required=True)
    ap.add_argument("--seed", type=int, default=20261211)
    args = ap.parse_args()

    rng = random.Random(args.seed)
    rows = []
    stats = {}
    for split, txt in SPLIT_FILES.items():
        with open(os.path.join(args.wotr, "ImageSets", "Main", txt), encoding="utf-8") as f:
            ids = [line.strip() for line in f if line.strip()]
        pools: dict[str, list] = {k: [] for k in TARGETS[split]}
        for i in ids:
            w, h, objs = read_voc(os.path.join(args.wotr, "Annotations", i + ".xml"))
            if (w, h) == SKIP_SIZE:
                continue
            s = suggest(w, h, objs)
            if s is not None:
                summary = ",".join(f"{n}:{c}" for n, c in sorted(Counter(o[0] for o in objs).items()))
                pools[s[0]].append((i, w, h, s[0], s[1], summary))
        stats[split] = {k: len(v) for k, v in pools.items()}
        for kind, target in TARGETS[split].items():
            for i, w, h, code, reason, summary in rng.sample(pools[kind], min(target, len(pools[kind]))):
                rows.append([i, split, code, SEVERITY[code], reason, w, h, summary])
    rng.shuffle(rows)
    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    with open(args.out, "w", encoding="utf-8", newline="") as f:
        out = csv.writer(f, lineterminator="\n")
        out.writerow(["id", "split", "suggest_code", "suggest_severity", "reason", "width", "height", "wotr_objects"])
        out.writerows(rows)
    print("候选池：", json.dumps(stats, ensure_ascii=False))
    print(f"抽出 {len(rows)} 张：", dict(Counter((r[1], r[2]) for r in rows)))


if __name__ == "__main__":
    main()
