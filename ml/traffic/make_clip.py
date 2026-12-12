"""把 PTL 测试集里的几张照片拼成鸿蒙模拟器上的红绿灯回放片段（模拟器没有相机，只能回放）。

挑法：用和端侧同一条流水线（light.py）在整张图上判定，挑出判对的红灯、判对的绿灯和没有检出灯的无灯图；
每张以灯框为中心裁成竖屏 3:4（无灯图取中间），缩到宽 360，重复若干帧，顺序是红 → 绿 → 无灯。
片段在模拟器上应依次播报“检测到红灯”“检测到绿灯”，无灯 2 秒后播报“看不清信号灯了”。
这是功能演示，不是评测（评测见 eval_ptl.py）；照片来自 PTL 数据集，只在本机使用，不入库。

    python ml/traffic/make_clip.py --onnx build/models/traffic_det_eval640.onnx --images build/datasets/ptl \\
        --csv build/datasets/ptl/testing_file.csv --dir harmony/entry/src/main/resources/rawfile/traffic/ptl-red-green
"""

from __future__ import annotations

import argparse
import json
import os
import sys

import cv2
import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "tactile"))
from eval_ptl import GT_NAMES, index_images, read_rows  # noqa: E402
from light import classify_light, pick_light  # noqa: E402
from seg_model import to_model_input  # noqa: E402

OUT_W = 360
OUT_H = 480


def crop_portrait(bgr: np.ndarray, cx: float) -> np.ndarray:
    h, w = bgr.shape[:2]
    cw = min(w, round(h * 3 / 4))
    x0 = int(min(max(0, cx - cw / 2), w - cw))
    return cv2.resize(bgr[:, x0 : x0 + cw], (OUT_W, OUT_H), interpolation=cv2.INTER_AREA)


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--onnx", required=True)
    ap.add_argument("--images", required=True)
    ap.add_argument("--csv", required=True)
    ap.add_argument("--dir", required=True)
    ap.add_argument("--per-color", type=int, default=3, help="每种取几张")
    ap.add_argument("--repeat", type=int, default=8, help="每张重复几帧（5 帧/秒）")
    args = ap.parse_args()

    import onnxruntime as ort

    sess = ort.InferenceSession(args.onnx, providers=["CPUExecutionProvider"])
    inp = sess.get_inputs()[0]
    in_h, in_w = int(inp.shape[2]), int(inp.shape[3])
    images = index_images(args.images)
    picked: dict[str, list[tuple[str, np.ndarray]]] = {"RED": [], "GREEN": [], "NONE": []}
    for name, cls in read_rows(args.csv):
        gt = GT_NAMES[cls]
        if gt not in picked or len(picked[gt]) >= args.per_color or name.lower() not in images:
            continue
        bgr = cv2.imread(images[name.lower()], cv2.IMREAD_COLOR)
        rgb = np.ascontiguousarray(bgr[:, :, ::-1])
        x, lb = to_model_input(rgb, in_w, in_h)
        box = pick_light(sess.run(None, {inp.name: x}), lb)
        if gt == "NONE":
            if box is None:
                picked[gt].append((name, crop_portrait(bgr, bgr.shape[1] / 2)))
            continue
        # 要求灯框不太小（裁成竖屏、端侧输入 480×288 后还认得出）且判对
        if box is not None and box.y2 - box.y1 >= 40 and classify_light(rgb, box.x1, box.y1, box.x2, box.y2) == gt:
            picked[gt].append((name, crop_portrait(bgr, (box.x1 + box.x2) / 2)))
        if all(len(v) >= args.per_color for v in picked.values()):
            break

    os.makedirs(args.dir, exist_ok=True)
    frames = 0
    for gt in ("RED", "GREEN", "NONE"):
        for _, img in picked[gt]:
            for _ in range(args.repeat):
                cv2.imwrite(os.path.join(args.dir, f"f{frames:04d}.jpg"), img, [cv2.IMWRITE_JPEG_QUALITY, 85])
                frames += 1
    meta = {
        "title": "PTL 照片拼接：红灯 → 绿灯 → 无灯",
        "video": "PTL",
        "start_s": 0.0,
        "fps": 5.0,
        "frames": frames,
        "width": OUT_W,
        "sources": {k: [n for n, _ in v] for k, v in picked.items()},
    }
    with open(os.path.join(args.dir, "meta.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, ensure_ascii=False)
    print(f"导出 {frames} 帧到 {args.dir}：", {k: len(v) for k, v in picked.items()})


if __name__ == "__main__":
    main()
