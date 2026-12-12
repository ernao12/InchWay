"""训练盲道分割模型（YOLO11n-seg，从 COCO 预训练权重起步，规划 §6.4.2 D3），在测试集上评估，导出端侧用的 ONNX。

在训练镜像里运行（仓库根目录，Git Bash 加 MSYS_NO_PATHCONV=1；--shm-size 给数据加载进程用）：
    docker run --rm --gpus all --shm-size=8g -v D:/d/InchWay:/repo -w /repo inchway-train \\
        python ml/tactile/train_seg.py --data build/datasets/tp-yolo/data.yaml

默认训练输入 320：和端侧推理同一尺度（竖屏画面长边 320），也比 640 快得多。最多 100 轮，30 轮没提升就停。
输出：
    build/runs/tactile-seg-320/weights/best.pt    训练结果（不入库，铁律 8）
    build/models/tactile_seg.onnx                 端侧用的 ONNX，输入 1×3×320×192
    ml/reports/tactile/seg-train-320.json         参数、各集合指标、耗时、环境、ONNX 信息（入库，只有数字）
    ml/reports/tactile/seg-train-320.png          训练曲线
止损闸门（规划 §6.4.2）：测试集 mask mAP50 ≥ 0.6 且模拟器单帧 ≤ 150 毫秒（后者在模拟器上另测）。
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "export"))
from onnx_export import configure_ultralytics, export_onnx  # noqa: E402

GATE_MAP50 = 0.6


def metrics_of(m) -> dict:
    return {
        "mask_map50": round(float(m.seg.map50), 4),
        "mask_map50_95": round(float(m.seg.map), 4),
        "mask_precision": round(float(m.seg.mp), 4),
        "mask_recall": round(float(m.seg.mr), 4),
        "box_map50": round(float(m.box.map50), 4),
        "box_map50_95": round(float(m.box.map), 4),
    }


def read_results(path: str) -> list[dict]:
    with open(path, encoding="utf-8") as f:
        return [{k.strip(): float(v) for k, v in row.items()} for row in csv.DictReader(f)]


def plot_curves(rows: list[dict], png: str) -> None:
    import matplotlib

    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    epochs = [r["epoch"] for r in rows]
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(9, 3.4), dpi=110)
    for key, label in (
        ("metrics/mAP50(M)", "mask mAP50"),
        ("metrics/mAP50-95(M)", "mask mAP50-95"),
        ("metrics/mAP50(B)", "box mAP50"),
    ):
        if key in rows[0]:
            ax1.plot(epochs, [r[key] for r in rows], label=label)
    ax1.axhline(GATE_MAP50, color="gray", linestyle="--", linewidth=1, label="gate 0.6")
    ax1.set_xlabel("epoch")
    ax1.set_ylim(0, 1)
    ax1.legend(fontsize=8)
    ax1.set_title("validation")
    for key, label in (("train/seg_loss", "train seg loss"), ("val/seg_loss", "val seg loss")):
        if key in rows[0]:
            ax2.plot(epochs, [r[key] for r in rows], label=label)
    ax2.set_xlabel("epoch")
    ax2.legend(fontsize=8)
    ax2.set_title("loss")
    fig.tight_layout()
    fig.savefig(png)
    plt.close(fig)


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--data", required=True, help="prepare_tp.py 生成的 data.yaml")
    ap.add_argument("--weights", default="build/weights/yolo11n-seg.pt")
    ap.add_argument("--imgsz", type=int, default=320)
    ap.add_argument("--epochs", type=int, default=100)
    ap.add_argument("--patience", type=int, default=30)
    ap.add_argument("--batch", type=int, default=32)
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--export-hw", default="320,192", help="导出 ONNX 的输入高,宽")
    ap.add_argument("--onnx-out", default="build/models/tactile_seg.onnx")
    ap.add_argument("--report-dir", default="ml/reports/tactile")
    ap.add_argument("--skip-train", action="store_true", help="已经训练过，只重新评估和导出")
    args = ap.parse_args()

    repo = os.getcwd()
    configure_ultralytics(repo)
    import torch
    import ultralytics
    from ultralytics import YOLO

    name = f"tactile-seg-{args.imgsz}"
    project = os.path.join(repo, "build", "runs")
    run_dir = os.path.join(project, name)
    train_s = None
    if not args.skip_train:
        t0 = time.time()
        YOLO(args.weights).train(
            data=args.data,
            imgsz=args.imgsz,
            epochs=args.epochs,
            patience=args.patience,
            batch=args.batch,
            workers=args.workers,
            seed=0,
            deterministic=True,
            project=project,
            name=name,
            exist_ok=True,
            plots=False,
            cache="ram",
            verbose=True,
        )
        train_s = round(time.time() - t0)

    best = os.path.join(run_dir, "weights", "best.pt")
    model = YOLO(best)
    with open(args.data, encoding="utf-8") as f:
        has_test = any(line.startswith("test:") for line in f)
    metrics = {}
    for split in ("val", "test") if has_test else ("val",):
        m = model.val(data=args.data, split=split, imgsz=args.imgsz, batch=args.batch, plots=False, verbose=False)
        metrics[split] = metrics_of(m)
        print(split, metrics[split])

    rows = read_results(os.path.join(run_dir, "results.csv"))
    os.makedirs(args.report_dir, exist_ok=True)
    png = os.path.join(args.report_dir, f"seg-train-{args.imgsz}.png")
    plot_curves(rows, png)

    export_hw = tuple(int(v) for v in args.export_hw.split(","))
    onnx_info = export_onnx(best, export_hw, args.onnx_out)

    final = metrics.get("test", metrics["val"])
    report = {
        "model": "YOLO11n-seg（COCO 预训练起步）",
        "data": os.path.relpath(args.data, repo),
        "hyper": {
            "imgsz": args.imgsz,
            "epochs": args.epochs,
            "patience": args.patience,
            "batch": args.batch,
            "seed": 0,
            "cache": "ram",
            "augment": "Ultralytics 默认（mosaic、HSV、左右翻转、缩放平移）",
        },
        "epochs_run": len(rows),
        "train_seconds": train_s,
        "metrics": metrics,
        "gate": {
            "mask_map50_min": GATE_MAP50,
            "split": "test" if "test" in metrics else "val",
            "passed": final["mask_map50"] >= GATE_MAP50,
        },
        "onnx": onnx_info,
        "env": {
            "torch": torch.__version__,
            "cuda": torch.version.cuda,
            "ultralytics": ultralytics.__version__,
            "gpu": torch.cuda.get_device_name(0) if torch.cuda.is_available() else "cpu",
        },
    }
    out = os.path.join(args.report_dir, f"seg-train-{args.imgsz}.json")
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    verdict = "通过" if report["gate"]["passed"] else "未通过"
    print(f"{report['gate']['split']} mask mAP50 = {final['mask_map50']}，闸门 {GATE_MAP50}：{verdict}；报告 {out}")


if __name__ == "__main__":
    main()
