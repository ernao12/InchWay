"""红绿灯辅助（FR-H08）在 PTL 测试集上的逐张评测（SRS FR-H08 验收：红灯、绿灯各自的精确率和召回率，以及误报率）。

PTL 数据集（ImVisible 仓库，上海路口的行人信号灯）每张图标一个状态：0 红、1 绿、2 倒计时绿、3 倒计时空白、4 无灯；
没有灯框。这里把 1 和 2 都算绿灯；3（倒计时屏没亮）的灯色不确定，只统计输出分布，不计入精确率和召回率。

单张图评测不含端侧的 1 秒多帧投票（投票只会更保守），所以这里的误报率是上限。
评测用同一份 COCO 权重的 480×480 正方形导出（PTL 是横图，端侧是竖屏 480×288，长边都是 480，灯的像素尺度相近）。

在训练镜像里运行（仓库根目录，Git Bash 加 MSYS_NO_PATHCONV=1）：
    docker run --rm -v D:/d/InchWay:/repo -w /repo inchway-train python ml/traffic/eval_ptl.py \\
        --onnx build/models/traffic_det_eval.onnx --images build/datasets/PTL \\
        --csv build/datasets/PTL/testing_file.csv --json ml/reports/traffic/ptl-test.json
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import statistics
import sys
import time

import cv2
import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "tactile"))
from light import classify_light, pick_light  # noqa: E402
from seg_model import to_model_input  # noqa: E402

GT_NAMES = {0: "RED", 1: "GREEN", 2: "GREEN", 3: "BLANK", 4: "NONE"}
OUTCOMES = ("RED", "GREEN", "UNKNOWN", "NO_BOX")
ROTATIONS = {0: None, 90: cv2.ROTATE_90_CLOCKWISE, 180: cv2.ROTATE_180, 270: cv2.ROTATE_90_COUNTERCLOCKWISE}


def read_rows(path: str) -> list[tuple[str, int]]:
    rows = []
    with open(path, encoding="utf-8") as f:
        for rec in csv.reader(f):
            if len(rec) < 2 or not rec[1].strip().isdigit():
                continue
            rows.append((rec[0].strip(), int(rec[1])))
    return rows


def index_images(folder: str) -> dict[str, str]:
    found = {}
    for dirpath, _, names in os.walk(folder):
        for n in names:
            if n.lower().endswith((".jpg", ".jpeg", ".png")):
                found.setdefault(n.lower(), os.path.join(dirpath, n))
    return found


def ratio(a: int, b: int) -> float | None:
    return round(a / b, 4) if b else None


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--onnx", required=True)
    ap.add_argument("--images", required=True, help="解压后的 PTL 图片目录（递归查找文件名）")
    ap.add_argument("--csv", required=True, help="ImVisible 仓库 Annotations/testing_file.csv")
    ap.add_argument("--json", required=True)
    ap.add_argument("--rotate", type=int, default=0, choices=sorted(ROTATIONS), help="图片存成横躺时先转正")
    ap.add_argument("--limit", type=int, default=0, help="只评前 N 张（调试用）")
    args = ap.parse_args()

    import onnxruntime as ort

    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 2
    sess = ort.InferenceSession(args.onnx, opts, providers=["CPUExecutionProvider"])
    inp = sess.get_inputs()[0]
    in_h, in_w = int(inp.shape[2]), int(inp.shape[3])

    rows = read_rows(args.csv)
    if args.limit:
        rows = rows[: args.limit]
    images = index_images(args.images)
    table = {g: dict.fromkeys(OUTCOMES, 0) for g in ("RED", "GREEN", "BLANK", "NONE")}
    missing, times = [], []
    for name, cls in rows:
        path = images.get(name.lower())
        bgr = cv2.imread(path, cv2.IMREAD_COLOR) if path else None
        if bgr is None:
            missing.append(name)
            continue
        if ROTATIONS[args.rotate] is not None:
            bgr = cv2.rotate(bgr, ROTATIONS[args.rotate])
        rgb = np.ascontiguousarray(bgr[:, :, ::-1])
        t0 = time.perf_counter()
        x, lb = to_model_input(rgb, in_w, in_h)
        outs = sess.run(None, {inp.name: x})
        box = pick_light(outs, lb)
        outcome = "NO_BOX" if box is None else classify_light(rgb, box.x1, box.y1, box.x2, box.y2)
        times.append((time.perf_counter() - t0) * 1000)
        table[GT_NAMES[cls]][outcome] += 1

    def count(gt: str, out: str) -> int:
        return table[gt][out]

    pred_red = sum(table[g]["RED"] for g in ("RED", "GREEN", "NONE"))
    pred_green = sum(table[g]["GREEN"] for g in ("RED", "GREEN", "NONE"))
    n = {g: sum(table[g].values()) for g in table}
    lights = n["RED"] + n["GREEN"]
    result = {
        "images": sum(n.values()),
        "missing": len(missing),
        "per_class": n,
        "confusion": table,
        "red": {"precision": ratio(count("RED", "RED"), pred_red), "recall": ratio(count("RED", "RED"), n["RED"])},
        "green": {
            "precision": ratio(count("GREEN", "GREEN"), pred_green),
            "recall": ratio(count("GREEN", "GREEN"), n["GREEN"]),
        },
        "false_alarm_on_no_light": ratio(count("NONE", "RED") + count("NONE", "GREEN"), n["NONE"]),
        "red_called_green": count("RED", "GREEN"),
        "green_called_red": count("GREEN", "RED"),
        "decided_share_on_lights": ratio(sum(count(g, o) for g in ("RED", "GREEN") for o in ("RED", "GREEN")), lights),
        "pc_cpu_ms_median": round(statistics.median(times), 1) if times else None,
        "onnx": os.path.basename(args.onnx),
        "input_hw": [in_h, in_w],
        "rotate": args.rotate,
        "note": "单张图、无多帧投票；BLANK（倒计时屏没亮）不计入精确率和召回率",
    }
    os.makedirs(os.path.dirname(args.json) or ".", exist_ok=True)
    with open(args.json, "w", encoding="utf-8", newline="\n") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
    print(
        json.dumps(
            {
                k: result[k]
                for k in (
                    "images",
                    "red",
                    "green",
                    "false_alarm_on_no_light",
                    "red_called_green",
                    "decided_share_on_lights",
                )
            },
            ensure_ascii=False,
        )
    )
    if missing:
        print(f"有 {len(missing)} 张找不到，例如 {missing[:3]}")


if __name__ == "__main__":
    main()
