"""给 MindSpore Lite 的 benchmark 工具准备输入和标杆输出（规划 §6.4.2 D4）：一张图按端侧同样的方式
（等比缩放、居中补灰、最近邻、RGB 0–1、NCHW）做成输入，用 onnxruntime 算出标杆输出。

    <prefix>.input.bin    输入张量的原始 float32（小端）
    <prefix>.calib.txt    每个输出两行：“名字 维数 各维大小”，然后是全部数值（空格分隔）
"""

from __future__ import annotations

import argparse
import os
import sys

import cv2

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "tactile"))
from seg_model import to_model_input  # noqa: E402


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--onnx", required=True)
    ap.add_argument("--image", required=True)
    ap.add_argument("--prefix", required=True)
    args = ap.parse_args()

    import onnxruntime as ort

    sess = ort.InferenceSession(args.onnx, providers=["CPUExecutionProvider"])
    inp = sess.get_inputs()[0]
    in_h, in_w = int(inp.shape[2]), int(inp.shape[3])
    bgr = cv2.imread(args.image, cv2.IMREAD_COLOR)
    if bgr is None:
        sys.exit(f"读不出 {args.image}")
    x, _ = to_model_input(bgr[:, :, ::-1], in_w, in_h)
    x.astype("<f4").tofile(args.prefix + ".input.bin")
    outs = sess.run(None, {inp.name: x})
    with open(args.prefix + ".calib.txt", "w", encoding="utf-8", newline="\n") as f:
        for meta, arr in zip(sess.get_outputs(), outs, strict=True):
            f.write(f"{meta.name} {arr.ndim} {' '.join(str(d) for d in arr.shape)}\n")
            f.write(" ".join(f"{v:.6g}" for v in arr.reshape(-1)) + "\n")
    shapes = ", ".join(f"{m.name}{list(a.shape)}" for m, a in zip(sess.get_outputs(), outs, strict=True))
    print(f"输入 {list(x.shape)}，标杆输出 {shapes}")


if __name__ == "__main__":
    main()
