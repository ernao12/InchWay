"""把 TP-Dataset（GRFB-UNet 作者发布的盲道分割数据集）转成 Ultralytics YOLO 分割格式（规划 §6.4.2 D1–D2）。

TP-Dataset 的结构（GRFB-UNet 仓库的 README 和 my_dataset.py）：
    JPEGImages/<名字>.jpg     原图（可能按 Part01… 分子目录，这时名字里带子目录）
    GroundTruth/<名字>.png    掩膜，0 是背景、255 是盲道
    Index/train.txt、val.txt、predict.txt   划分，每行一个名字，不带扩展名

转换方法：
    - 掩膜二值化后取外轮廓，每个连通块算一个“盲道”实例（类别 0），多边形化简（1 像素）后按宽高归一化；
      面积小于图像 0.05% 的碎块丢掉；没有盲道的图保留为空标注（负样本，减少误检）。
    - 图片按长边缩到 640 存 JPEG（训练输入 320，缩小后读盘快、内存缓存放得下）。
    - 划分沿用数据集自带的 train / val，predict 作测试集，不自己重新划分（同一场景的相邻帧不会跨集合）。

数据集只在本机使用，不入库（铁律 8）；输出在 build/ 下，统计数字另存一份到 ml/reports/tactile/ 供报告引用。

在训练镜像里运行（仓库根目录，Git Bash 加 MSYS_NO_PATHCONV=1）：
    docker run --rm -v D:/d/InchWay:/repo -w /repo inchway-train python ml/tactile/prepare_tp.py \\
        --src build/datasets/TP-Dataset --dst build/datasets/tp-yolo --stats ml/reports/tactile/tp-dataset.json
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from concurrent.futures import ThreadPoolExecutor

import cv2
import numpy as np

SPLITS = {"train": "train.txt", "val": "val.txt", "test": "predict.txt"}
IMAGE_EXTS = (".jpg", ".jpeg", ".png", ".bmp", ".JPG", ".JPEG", ".PNG")
LONG_SIDE = 640
MIN_AREA_RATIO = 0.0005
APPROX_EPS_PX = 1.0


def find_root(src: str) -> str:
    """接受数据集目录本身或它的上一级（解压后可能多一层 TP-Dataset/）。"""
    for cand in (src, os.path.join(src, "TP-Dataset"), os.path.join(src, "TP-dataset")):
        if os.path.isdir(os.path.join(cand, "JPEGImages")) and os.path.isdir(os.path.join(cand, "GroundTruth")):
            return cand
    sys.exit(f"{src} 下没找到 JPEGImages/ 和 GroundTruth/")


def index_files(folder: str) -> dict[str, str]:
    """目录下所有图片：去掉扩展名的相对路径 → 完整路径；另按不含目录的文件名登记一份，名字带不带子目录都能找到。"""
    found: dict[str, str] = {}
    for dirpath, _, names in os.walk(folder):
        for n in names:
            stem, ext = os.path.splitext(n)
            if ext not in IMAGE_EXTS:
                continue
            full = os.path.join(dirpath, n)
            rel = os.path.relpath(os.path.join(dirpath, stem), folder).replace(os.sep, "/")
            found.setdefault(rel, full)
            found.setdefault(stem, full)
    return found


def read_split(root: str, txt: str) -> list[str]:
    path = os.path.join(root, "Index", txt)
    if not os.path.isfile(path):
        return []
    with open(path, encoding="utf-8") as f:
        return [line.strip().replace("\\", "/") for line in f if line.strip()]


def polygons(mask: np.ndarray) -> list[np.ndarray]:
    """二值掩膜 → 归一化多边形列表（每个外轮廓一个）。"""
    h, w = mask.shape
    contours, _ = cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    out = []
    for c in contours:
        if cv2.contourArea(c) < MIN_AREA_RATIO * h * w:
            continue
        poly = cv2.approxPolyDP(c, APPROX_EPS_PX, True).reshape(-1, 2).astype(np.float64)
        if len(poly) < 3:
            continue
        poly[:, 0] /= w
        poly[:, 1] /= h
        out.append(np.clip(poly, 0.0, 1.0))
    return out


def convert_one(name: str, image_path: str, mask_path: str, dst: str, split: str) -> dict:
    img = cv2.imread(image_path, cv2.IMREAD_COLOR)
    gt = cv2.imread(mask_path, cv2.IMREAD_GRAYSCALE)
    if img is None or gt is None:
        return {"name": name, "error": "读不出图片或掩膜"}
    h, w = img.shape[:2]
    resized_mask = gt.shape != (h, w)
    if resized_mask:
        gt = cv2.resize(gt, (w, h), interpolation=cv2.INTER_NEAREST)
    scale = min(1.0, LONG_SIDE / max(h, w))
    if scale < 1.0:
        size = (max(1, round(w * scale)), max(1, round(h * scale)))
        img = cv2.resize(img, size, interpolation=cv2.INTER_AREA)
        gt = cv2.resize(gt, size, interpolation=cv2.INTER_NEAREST)
    binary = (gt > 127).astype(np.uint8)
    polys = polygons(binary)
    flat = name.replace("/", "_")
    cv2.imwrite(os.path.join(dst, "images", split, flat + ".jpg"), img, [cv2.IMWRITE_JPEG_QUALITY, 95])
    with open(os.path.join(dst, "labels", split, flat + ".txt"), "w", encoding="utf-8") as f:
        for p in polys:
            f.write("0 " + " ".join(f"{v:.6f}" for v in p.reshape(-1)) + "\n")
    return {
        "name": name,
        "width": w,
        "height": h,
        "instances": len(polys),
        "area_ratio": float(binary.mean()),
        "mask_resized": resized_mask,
    }


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--src", required=True, help="解压后的 TP-Dataset 目录（或它的上一级）")
    ap.add_argument("--dst", required=True, help="输出目录，会生成 images/、labels/ 和 data.yaml")
    ap.add_argument("--stats", help="统计数字另存的 JSON（入库，供报告引用）")
    ap.add_argument("--workers", type=int, default=8)
    args = ap.parse_args()

    root = find_root(args.src)
    images = index_files(os.path.join(root, "JPEGImages"))
    masks = index_files(os.path.join(root, "GroundTruth"))
    splits = {s: read_split(root, txt) for s, txt in SPLITS.items()}
    if not splits["train"]:
        sys.exit(f"{root}/Index/train.txt 不存在或为空")
    dst = os.path.abspath(args.dst)
    for s in SPLITS:
        os.makedirs(os.path.join(dst, "images", s), exist_ok=True)
        os.makedirs(os.path.join(dst, "labels", s), exist_ok=True)

    stats: dict = {"source": "TP-Dataset（GRFB-UNet）", "root": os.path.basename(root), "splits": {}}
    missing: list[str] = []
    for split, names in splits.items():
        jobs = []
        for n in names:
            ip, mp = images.get(n), masks.get(n)
            if ip is None or mp is None:
                missing.append(n)
                continue
            jobs.append((n, ip, mp))
        with ThreadPoolExecutor(args.workers) as ex:
            rows = list(ex.map(lambda j, s=split: convert_one(j[0], j[1], j[2], dst, s), jobs))
        ok = [r for r in rows if "error" not in r]
        widths = sorted(r["width"] for r in ok)
        heights = sorted(r["height"] for r in ok)
        stats["splits"][split] = {
            "listed": len(names),
            "converted": len(ok),
            "errors": [r["name"] for r in rows if "error" in r],
            "with_paving": sum(1 for r in ok if r["instances"] > 0),
            "instances": sum(r["instances"] for r in ok),
            "mean_area_ratio": round(float(np.mean([r["area_ratio"] for r in ok])), 4) if ok else 0.0,
            "median_size": [widths[len(widths) // 2], heights[len(heights) // 2]] if ok else None,
            "mask_resized": sum(1 for r in ok if r["mask_resized"]),
        }
        print(split, json.dumps(stats["splits"][split], ensure_ascii=False))
    stats["missing"] = len(missing)
    stats["missing_examples"] = missing[:10]
    stats["params"] = {"long_side": LONG_SIDE, "min_area_ratio": MIN_AREA_RATIO, "approx_eps_px": APPROX_EPS_PX}

    with open(os.path.join(dst, "data.yaml"), "w", encoding="utf-8") as f:
        f.write(f"path: {dst}\ntrain: images/train\nval: images/val\n")
        if stats["splits"]["test"]["converted"]:
            f.write("test: images/test\n")
        f.write("names:\n  0: tactile_paving\n")
    if args.stats:
        os.makedirs(os.path.dirname(args.stats) or ".", exist_ok=True)
        with open(args.stats, "w", encoding="utf-8", newline="\n") as f:
            json.dump(stats, f, ensure_ascii=False, indent=2)
    if missing:
        print(f"有 {len(missing)} 个名字找不到图片或掩膜，例如 {missing[:3]}")
    print(f"写出 {dst}/data.yaml")


if __name__ == "__main__":
    main()
