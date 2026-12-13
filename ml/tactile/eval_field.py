"""盲道偏离传统视觉算法在实拍视频上的标定和事件级测试（规划 §6.4.2“实地视频上的事件级测试”）。

实拍视频只用于测试和演示，不参与训练；视频和抽出的帧都不入库（铁律 8）。在 ai-service 的测试镜像里运行
（镜像里有 OpenCV），仓库根目录执行，例如：

    docker run --rm -v "$PWD:/repo" -w /repo --entrypoint python inchway-ai-service:test \
        ml/tactile/eval_field.py cache --video N01 --out /repo/build/tactile

子命令：
    cache   按 5 帧/秒抽帧并缩到宽 120 像素，存成 frames.npy、times.npy（后面的步骤都读缓存，不再解码视频）
    sweep   在缓存上扫描阈值组合，打印事件级指标
    score   用一组参数跑全片，输出逐帧结果 CSV 和指标 JSON；加 --onnx 改用分割模型（同一套判定和平滑）
    sheet   把指定时刻的原图、掩膜和拟合直线拼成一张图，用来人工核对
    export  把一段时间的帧导出成 JPEG 序列，放进鸿蒙工程的 rawfile 给模拟器回放
"""

from __future__ import annotations

import argparse
import csv
import itertools
import json
import math
import os
import sys
from dataclasses import asdict, replace

import cv2
import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from tactile_cv import (  # noqa: E402
    CENTER,
    LEFT,
    LOST,
    RIGHT,
    DriftSmoother,
    Params,
    detect,
    detect_small,
    open_close,
    resize_to_width,
    yellow_mask,
)

VIDEO_FILES = {"N01": "data/videos/N01.mov", "S01": "data/videos/S01.MOV"}
EVENTS_CSV = "data/manifests/field-drift-events.csv"
# 事件窗口：走偏开始前 1 秒到结束后 3 秒内的提示都算检出（结束后 3 秒是提示冷却和确认需要的时间）
WINDOW_BEFORE_S = 1.0
WINDOW_AFTER_S = 3.0
DIRECTION_STATE = {"right": RIGHT, "left": LEFT}


def load_events(video: str) -> list[dict]:
    with open(EVENTS_CSV, encoding="utf-8") as f:
        return [
            {"start": float(r["start_s"]), "end": float(r["end_s"]), "state": DIRECTION_STATE[r["direction"]]}
            for r in csv.DictReader(f)
            if r["video_id"] == video
        ]


# ---------------------------------------------------------------- cache


def cmd_cache(args: argparse.Namespace) -> None:
    cap = cv2.VideoCapture(VIDEO_FILES[args.video])
    if not cap.isOpened():
        sys.exit(f"打不开视频 {VIDEO_FILES[args.video]}")
    step = 1.0 / args.fps
    next_t = 0.0
    frames: list[np.ndarray] = []
    times: list[float] = []
    while True:
        if not cap.grab():
            break
        t = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000.0
        if t + 1e-6 < next_t:
            continue
        ok, frame = cap.retrieve()
        if not ok:
            break
        frames.append(resize_to_width(frame, args.width))
        times.append(t)
        next_t += step
    os.makedirs(args.out, exist_ok=True)
    np.save(os.path.join(args.out, f"{args.video}_frames.npy"), np.stack(frames))
    np.save(os.path.join(args.out, f"{args.video}_times.npy"), np.array(times))
    print(f"{args.video}: {len(frames)} 帧，{times[-1]:.1f} 秒，尺寸 {frames[0].shape[1]}×{frames[0].shape[0]}")


def load_cache(out: str, video: str) -> tuple[np.ndarray, np.ndarray]:
    return np.load(os.path.join(out, f"{video}_frames.npy")), np.load(os.path.join(out, f"{video}_times.npy"))


# ---------------------------------------------------------------- 打分


def load_model(args: argparse.Namespace):
    """--onnx 指定分割模型时返回 SegModel（onnxruntime 只在训练镜像里有，用到时才导入），否则返回 None 用颜色阈值。"""
    if not getattr(args, "onnx", None):
        return None
    from seg_model import SegModel

    return SegModel(args.onnx)


def run_detections(frames: np.ndarray, p: Params, model=None) -> list:
    if model is None:
        return [detect_small(f, p) for f in frames]
    if frames.shape[2] < model.in_w:
        print(f"注意：缓存帧宽 {frames.shape[2]} 小于模型输入宽 {model.in_w}，建议用 cache --width 240 另建缓存")
    return [model.detect(f, p) for f in frames]


def evaluate(times: np.ndarray, detections: list, events: list[dict]) -> dict:
    smoother = DriftSmoother()
    prompts = []
    for t, d in zip(times, detections, strict=True):
        pr = smoother.update(float(t), d.state)
        if pr is not None:
            prompts.append(pr)
    windows = [(e["start"] - WINDOW_BEFORE_S, e["end"] + WINDOW_AFTER_S) for e in events]
    hits = []
    for e, (lo, hi) in zip(events, windows, strict=True):
        inside = [pr for pr in prompts if lo <= pr.t <= hi and pr.state == e["state"]]
        hits.append(
            {
                "start": e["start"],
                "end": e["end"],
                "detected": bool(inside),
                "latency_s": round(inside[0].t - e["start"], 1) if inside else None,
            }
        )

    def outside(pr) -> bool:
        return not any(lo <= pr.t <= hi for lo, hi in windows)

    drift_prompts = [pr for pr in prompts if pr.state in (LEFT, RIGHT)]
    false_drift = [pr for pr in drift_prompts if outside(pr)]
    wrong_dir = [
        pr
        for pr in drift_prompts
        if not outside(pr)
        and not any(lo <= pr.t <= hi and pr.state == e["state"] for e, (lo, hi) in zip(events, windows, strict=True))
    ]
    duration_min = float(times[-1] - times[0]) / 60.0
    states = [d.state for d in detections]
    n = len(states)
    return {
        "events": len(events),
        "detected": sum(1 for h in hits if h["detected"]),
        "hits": hits,
        "false_drift_prompts": len(false_drift),
        "false_per_min": round(len(false_drift) / duration_min, 2),
        "wrong_direction_prompts": len(wrong_dir),
        "lost_prompts": sum(1 for pr in prompts if pr.state == LOST),
        "state_share": {s: round(states.count(s) / n, 3) for s in (CENTER, LEFT, RIGHT, LOST)},
        "prompts": [{"t": round(pr.t, 1), "state": pr.state} for pr in prompts],
    }


def segment_share(times: np.ndarray, detections: list, lo: float, hi: float) -> dict:
    states = [d.state for t, d in zip(times, detections, strict=True) if lo <= t < hi]
    n = max(1, len(states))
    return {s: round(states.count(s) / n, 3) for s in (CENTER, LEFT, RIGHT, LOST)}


def convert(field: str, raw: str) -> object:
    """按 Params 字段的类型转换命令行里的值。"""
    kind = type(getattr(Params(), field))
    return raw if kind is str else kind(raw)


def params_from(args: argparse.Namespace) -> Params:
    """--set "mode=adaptive,s_min=40" 覆盖默认参数。"""
    p = Params()
    if args.set:
        for item in args.set.split(","):
            key, value = item.split("=")
            p = replace(p, **{key: convert(key, value)})
    return p


def cmd_sweep(args: argparse.Namespace) -> None:
    """--grid "yb_delta=0.15,0.25;offset_threshold=0.3,0.4"：对列出的取值做全组合。"""
    frames, times = load_cache(args.out, args.video)
    events = load_events(args.video)
    base = params_from(args)
    axes = []
    for part in args.grid.split(";"):
        key, values = part.split("=")
        axes.append([(key, convert(key, v)) for v in values.split(",")])
    rows = []
    for combo in itertools.product(*axes):
        p = replace(base, **dict(combo))
        r = evaluate(times, run_detections(frames, p), events)
        rows.append((r["detected"], -r["false_drift_prompts"], combo, r))
    rows.sort(key=lambda x: (x[0], x[1]), reverse=True)
    print("参数 | 检出 误报/分钟 方向错 丢失提示 | CENTER LEFT RIGHT LOST")
    for det, _, combo, r in rows[: args.top]:
        sh = r["state_share"]
        print(
            " ".join(f"{k}={v}" for k, v in combo),
            f"| {det}/{r['events']} {r['false_per_min']:6.2f} {r['wrong_direction_prompts']:3d} "
            f"{r['lost_prompts']:4d} | {sh[CENTER]:.2f} {sh[LEFT]:.2f} {sh[RIGHT]:.2f} {sh[LOST]:.2f}",
        )


def cmd_score(args: argparse.Namespace) -> None:
    frames, times = load_cache(args.out, args.video)
    p = params_from(args)
    model = load_model(args)
    detections = run_detections(frames, p, model)
    result = evaluate(times, detections, load_events(args.video))
    result["method"] = "color" if model is None else f"seg:{os.path.basename(args.onnx)}"
    result["params"] = asdict(p)
    result["video"] = args.video
    result["samples"] = len(times)
    result["fps"] = round(len(times) / float(times[-1] - times[0]), 2)
    if args.segments:
        result["segments"] = {}
        for seg in args.segments.split(";"):
            name, rng = seg.split("=")
            lo, hi = (float(x) for x in rng.split("-"))
            result["segments"][name] = segment_share(times, detections, lo, hi)
    os.makedirs(os.path.dirname(args.json) or ".", exist_ok=True)
    with open(args.json, "w", encoding="utf-8", newline="\n") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
    if args.csv:
        with open(args.csv, "w", encoding="utf-8", newline="") as f:
            w = csv.writer(f)
            w.writerow(["t", "state", "offset", "angle_deg", "area_ratio"])
            for t, d in zip(times, detections, strict=True):
                w.writerow([f"{t:.2f}", d.state, f"{d.offset:.3f}", f"{d.angle_deg:.1f}", f"{d.area_ratio:.4f}"])
    summary = {k: result[k] for k in ("detected", "events", "false_per_min", "wrong_direction_prompts", "lost_prompts")}
    print(json.dumps(summary, ensure_ascii=False), json.dumps(result["state_share"]))
    for h in result["hits"]:
        print(h)


# ---------------------------------------------------------------- 可视化与导出


def annotate(frame: np.ndarray, p: Params, scale: int) -> np.ndarray:
    """原图（缩小）+ 掩膜叠加 + 拟合直线 + 判定结果。"""
    small = resize_to_width(frame, p.width)
    d = detect_small(small, p)
    mask = open_close(yellow_mask(small, p))
    view = cv2.resize(small, (small.shape[1] * scale, small.shape[0] * scale), interpolation=cv2.INTER_NEAREST)
    overlay = view.copy()
    big_mask = cv2.resize(mask, (view.shape[1], view.shape[0]), interpolation=cv2.INTER_NEAREST)
    overlay[big_mask > 0] = (255, 0, 255)
    view = cv2.addWeighted(view, 0.55, overlay, 0.45, 0)
    top = int(small.shape[0] * p.roi_top) * scale
    cv2.line(view, (0, top), (view.shape[1], top), (0, 255, 255), 1)
    if d.state != LOST:
        h = view.shape[0]
        a = -math.tan(math.radians(d.angle_deg))
        x_bottom = (d.offset + 1) * view.shape[1] / 2
        x_top = x_bottom - a * (h - top)
        cv2.line(view, (int(x_bottom), h - 1), (int(x_top), top), (0, 255, 0), 2)
    color = {CENTER: (0, 200, 0), LEFT: (0, 165, 255), RIGHT: (0, 0, 255), LOST: (128, 128, 128)}[d.state]
    cv2.putText(view, d.state, (4, 18), cv2.FONT_HERSHEY_SIMPLEX, 0.55, color, 2)
    label = f"{d.offset:+.2f} {d.area_ratio:.2f}"
    cv2.putText(view, label, (4, 38), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (255, 255, 255), 1)
    return view


def cmd_sheet(args: argparse.Namespace) -> None:
    p = params_from(args)
    cap = cv2.VideoCapture(VIDEO_FILES[args.video])
    tiles = []
    for t in (float(x) for x in args.times.split(",")):
        cap.set(cv2.CAP_PROP_POS_MSEC, t * 1000)
        ok, frame = cap.read()
        if not ok:
            continue
        tile = annotate(frame, p, 2)
        cv2.putText(tile, f"{t:.0f}s", (4, tile.shape[0] - 8), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (0, 255, 255), 2)
        tiles.append(tile)
    cv2.imwrite(args.image, cv2.hconcat(tiles))
    print(f"写出 {args.image}（{len(tiles)} 帧）")


def cmd_export(args: argparse.Namespace) -> None:
    """导出 [start, end) 秒、每秒 fps 帧的 JPEG，文件名 f0000.jpg…，供鸿蒙 ImageSequenceFrameSource 回放。

    只定位一次，之后顺序解码（HEVC 每次定位都要从关键帧解起，逐帧定位很慢）。"""
    cap = cv2.VideoCapture(VIDEO_FILES[args.video])
    os.makedirs(args.dir, exist_ok=True)
    cap.set(cv2.CAP_PROP_POS_MSEC, args.start * 1000)
    count = 0
    next_t = args.start
    while next_t < args.end and cap.grab():
        t = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000.0
        if t + 1e-6 < next_t:
            continue
        ok, frame = cap.retrieve()
        if not ok:
            break
        small = resize_to_width(frame, args.width)
        cv2.imwrite(os.path.join(args.dir, f"f{count:04d}.jpg"), small, [cv2.IMWRITE_JPEG_QUALITY, args.quality])
        count += 1
        next_t += 1.0 / args.fps
    meta = {
        "title": args.title or f"{args.video} {args.start:.0f}–{args.end:.0f} 秒",
        "video": args.video,
        "start_s": args.start,
        "fps": args.fps,
        "frames": count,
        "width": args.width,
    }
    with open(os.path.join(args.dir, "meta.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, ensure_ascii=False)
    print(f"导出 {count} 帧到 {args.dir}")


def cmd_replay(args: argparse.Namespace) -> None:
    """在导出的 JPEG 序列上跑检测和平滑：输入和模拟器上回放的完全一样，用来和鸿蒙端日志逐帧对照。"""
    p = params_from(args)
    with open(os.path.join(args.dir, "meta.json"), encoding="utf-8") as f:
        meta = json.load(f)
    names = sorted(n for n in os.listdir(args.dir) if n.endswith(".jpg"))
    model = load_model(args)
    smoother = DriftSmoother()
    rows = []
    for i, name in enumerate(names):
        img = cv2.imread(os.path.join(args.dir, name))
        d = detect(img, p) if model is None else model.detect(img, p)
        t = i / meta["fps"]
        pr = smoother.update(t, d.state)
        rows.append((i, t, d, pr))
        if pr is not None:
            print(f"{t:6.1f} 秒（原视频 {meta['start_s'] + t:6.1f} 秒）提示 {pr.state}")
    states = [r[2].state for r in rows]
    print({s: states.count(s) for s in (CENTER, LEFT, RIGHT, LOST)})
    if args.csv:
        with open(args.csv, "w", encoding="utf-8", newline="") as f:
            w = csv.writer(f)
            w.writerow(["index", "t", "state", "offset", "area_ratio", "prompt"])
            for i, t, d, pr in rows:
                w.writerow([i, f"{t:.1f}", d.state, f"{d.offset:.3f}", f"{d.area_ratio:.4f}", pr.state if pr else ""])


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)

    def common(sp: argparse.ArgumentParser) -> None:
        sp.add_argument("--video", required=True, choices=sorted(VIDEO_FILES))
        sp.add_argument("--out", default="build/tactile", help="缓存目录")
        sp.add_argument("--set", help='覆盖算法参数，如 "mode=adaptive,s_min=40"（字段见 tactile_cv.Params）')

    sp = sub.add_parser("cache")
    common(sp)
    sp.add_argument("--fps", type=float, default=5.0)
    sp.add_argument("--width", type=int, default=Params().width)
    sp.set_defaults(func=cmd_cache)

    sp = sub.add_parser("sweep")
    common(sp)
    sp.add_argument("--grid", required=True, help='如 "s_min=40,60;offset_threshold=0.3,0.4"')
    sp.add_argument("--top", type=int, default=15)
    sp.set_defaults(func=cmd_sweep)

    sp = sub.add_parser("score")
    common(sp)
    sp.add_argument("--json", required=True)
    sp.add_argument("--csv")
    sp.add_argument("--segments", help="分段统计状态占比，如 beige=0-440;yellow=490-622")
    sp.add_argument("--onnx", help="用分割模型代替颜色阈值（在训练镜像里运行，缓存帧宽至少 192）")
    sp.set_defaults(func=cmd_score)

    sp = sub.add_parser("sheet")
    common(sp)
    sp.add_argument("--times", required=True)
    sp.add_argument("--image", required=True)
    sp.set_defaults(func=cmd_sheet)

    sp = sub.add_parser("export")
    common(sp)
    sp.add_argument("--start", type=float, required=True)
    sp.add_argument("--end", type=float, required=True)
    sp.add_argument("--fps", type=float, default=5.0)
    sp.add_argument("--width", type=int, default=240)
    sp.add_argument("--quality", type=int, default=80)
    sp.add_argument("--dir", required=True)
    sp.add_argument("--title", help="片段名，鸿蒙页面上显示")
    sp.set_defaults(func=cmd_export)

    sp = sub.add_parser("replay")
    sp.add_argument("--dir", required=True, help="export 导出的目录")
    sp.add_argument("--set", help="覆盖算法参数")
    sp.add_argument("--csv")
    sp.add_argument("--onnx", help="用分割模型代替颜色阈值（和模拟器上选“分割模型”时逐帧对照）")
    sp.set_defaults(func=cmd_replay)

    args = ap.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
