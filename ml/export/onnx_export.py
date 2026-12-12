"""把 Ultralytics 权重导出成端侧用的 ONNX（规划 §6.4.2 D4、§6.4.3），记录输入输出形状和本机 CPU 耗时。

约定（鸿蒙端 ModelIO.ets 按这个格式处理）：
    - 输入固定 1×3×H×W，float32，RGB，0–1，等比缩放后居中补灰 114。H、W 是 32 的倍数，竖屏画面用 H > W：
      盲道分割 320×192（实拍视频竖屏 9:16，左右只补几像素），红绿灯检测 480×288（灯小，要更高分辨率）。
    - 输出保持 YOLO 原始格式、不做 NMS：检测 [1, 4 + 类别数, N]，分割另有原型 [1, 32, H/4, W/4]。
    - opset 12：MindSpore Lite 转换工具对老 opset 支持最稳（新 opset 把 Split、Reduce 等的属性改成了输入）。

在训练镜像里运行（仓库根目录，Git Bash 加 MSYS_NO_PATHCONV=1）：
    docker run --rm -v D:/d/InchWay:/repo -w /repo inchway-train python ml/export/onnx_export.py \\
        --weights build/weights/yolo11n.pt --imgsz 480,288 --out build/models/traffic_det.onnx \\
        --json ml/reports/traffic/traffic-det-onnx.json
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import statistics
import time

import numpy as np


def configure_ultralytics(repo: str) -> None:
    """权重和训练输出都放在仓库的 build/ 下；关掉使用统计上报（镜像里另外设了离线模式）。"""
    from ultralytics import settings

    settings.update(
        {
            "sync": False,
            "weights_dir": os.path.join(repo, "build", "weights"),
            "runs_dir": os.path.join(repo, "build", "runs"),
            "datasets_dir": os.path.join(repo, "build", "datasets"),
        }
    )


def sha256(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def describe(path: str, threads: int = 2, runs: int = 30) -> dict:
    """ONNX 的输入输出形状，以及本机 CPU（2 线程，和端侧一样）单次推理耗时的中位数，仅作参考。"""
    import onnxruntime as ort

    opts = ort.SessionOptions()
    opts.intra_op_num_threads = threads
    sess = ort.InferenceSession(path, opts, providers=["CPUExecutionProvider"])
    inp = sess.get_inputs()[0]
    x = np.random.default_rng(0).random(inp.shape, dtype=np.float32)
    for _ in range(3):
        sess.run(None, {inp.name: x})
    times = []
    for _ in range(runs):
        t0 = time.perf_counter()
        sess.run(None, {inp.name: x})
        times.append((time.perf_counter() - t0) * 1000)
    return {
        "file": os.path.basename(path),
        "bytes": os.path.getsize(path),
        "sha256": sha256(path),
        "inputs": [{"name": i.name, "shape": i.shape} for i in sess.get_inputs()],
        "outputs": [{"name": o.name, "shape": o.shape} for o in sess.get_outputs()],
        "pc_cpu_ms_median": round(statistics.median(times), 1),
        "pc_cpu_threads": threads,
    }


def patch_dfl_for_mslite() -> None:
    """检测头的 DFL 用一个权重固定为 0..15 的 1×1 卷积求期望，MindSpore Lite 2.7 转换时推断不出这个卷积的形状
    （输入是 reshape、transpose 过的 [b, 16, 4, N]，不是图像布局）。换成数学上等价的“乘 0..15 再求和”。"""
    import torch
    from ultralytics.nn.modules.block import DFL

    def forward(self, x):
        b, _, a = x.shape
        p = x.view(b, 4, self.c1, a).transpose(2, 1).softmax(1)
        w = torch.arange(self.c1, dtype=p.dtype, device=p.device).view(1, self.c1, 1, 1)
        return (p * w).sum(1)

    DFL.forward = forward


def export_onnx(weights: str, imgsz_hw: tuple[int, int], out: str, opset: int = 12) -> dict:
    from ultralytics import YOLO

    patch_dfl_for_mslite()
    model = YOLO(weights)
    path = model.export(
        format="onnx",
        imgsz=list(imgsz_hw),
        opset=opset,
        simplify=True,
        dynamic=False,
        half=False,
        nms=False,
        batch=1,
        device="cpu",
    )
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    shutil.copyfile(path, out)
    info = describe(out)
    info.update({"weights": os.path.basename(weights), "imgsz_hw": list(imgsz_hw), "opset": opset})
    return info


def parse_hw(raw: str) -> tuple[int, int]:
    h, w = (int(v) for v in raw.split(","))
    if h % 32 or w % 32:
        raise argparse.ArgumentTypeError("高和宽都要是 32 的倍数")
    return h, w


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--weights", required=True)
    ap.add_argument("--imgsz", type=parse_hw, required=True, help="高,宽，如 480,288")
    ap.add_argument("--out", required=True)
    ap.add_argument("--opset", type=int, default=12)
    ap.add_argument("--json", help="把形状、大小、校验和、耗时写进这个 JSON")
    args = ap.parse_args()
    configure_ultralytics(os.getcwd())
    info = export_onnx(args.weights, args.imgsz, args.out, args.opset)
    print(json.dumps(info, ensure_ascii=False, indent=2))
    if args.json:
        os.makedirs(os.path.dirname(args.json) or ".", exist_ok=True)
        with open(args.json, "w", encoding="utf-8", newline="\n") as f:
            json.dump(info, f, ensure_ascii=False, indent=2)


if __name__ == "__main__":
    main()
