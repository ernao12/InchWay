"""红绿灯辅助的灯色判断（FR-H08）的 Python 版，逐步对应鸿蒙端 TrafficLight.ets：

    COCO 检测模型的原始输出 → 只看“交通信号灯”类（80 类时；自训练的少类别模型看所有类）→ NMS → 取面积最大的框
    → 框内统计亮像素（S ≥ 90、V ≥ 140）的色调：红（H ≤ 10 或 ≥ 160）或绿（H 40–95）占亮像素 70% 以上才判定

HSV 按 OpenCV 8 位尺度，舍入方式按 JavaScript（Math.round），和鸿蒙端 rgbToHsv 一致。
"""

from __future__ import annotations

import math
import os
import sys

import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "tactile"))
from seg_model import Box, Letterbox, decode_boxes, head_output, nms  # noqa: E402

COCO_TRAFFIC_LIGHT = 9
LIGHT_CONF = 0.35
LIGHT_IOU = 0.5
LIT_S = 90
LIT_V = 140
MIN_LIT_RATIO = 0.04
DOMINANT = 0.7


def box_to_frame(b: Box, lb: Letterbox) -> Box:
    return Box(
        (b.x1 - lb.pad_x) / lb.scale,
        (b.y1 - lb.pad_y) / lb.scale,
        (b.x2 - lb.pad_x) / lb.scale,
        (b.y2 - lb.pad_y) / lb.scale,
        b.score,
        b.cls,
        b.index,
    )


def pick_light(outs: list[np.ndarray], lb: Letterbox) -> Box | None:
    det = next((o for o in outs if o.ndim == 3), None)
    if det is None:
        return None
    head = head_output(det)
    nc = head.shape[0] - 4
    if nc < 1:
        return None
    only = COCO_TRAFFIC_LIGHT if nc == 80 else -1
    boxes = nms(decode_boxes(head, nc, LIGHT_CONF, only), LIGHT_IOU)
    if not boxes:
        return None
    best = max(boxes, key=lambda b: (b.x2 - b.x1) * (b.y2 - b.y1))
    return box_to_frame(best, lb)


def rgb_to_hsv(rgb: np.ndarray) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """RGB（uint8）→ H 0–179、S 0–255、V 0–255，和鸿蒙端 rgbToHsv 相同的公式和舍入。"""
    r, g, b = (rgb[..., i].astype(np.float64) for i in range(3))
    v = np.maximum(np.maximum(r, g), b)
    diff = v - np.minimum(np.minimum(r, g), b)
    with np.errstate(divide="ignore", invalid="ignore"):
        s = np.where(v == 0, 0, np.floor(diff * 255 / np.where(v == 0, 1, v) + 0.5))
        safe = np.where(diff == 0, 1, diff)
        h_g = np.where(v == g, 120 + 60 * (b - r) / safe, 240 + 60 * (r - g) / safe)
        h = np.where(v == r, 60 * (g - b) / safe, h_g)
    h = np.where(diff == 0, 0, h)
    h = np.where(h < 0, h + 360, h)
    return np.floor(h / 2 + 0.5) % 180, s, v


def classify_light(rgb: np.ndarray, x1: float, y1: float, x2: float, y2: float) -> str:
    height, width = rgb.shape[:2]
    xa, ya = max(0, math.floor(x1)), max(0, math.floor(y1))
    xb, yb = min(width - 1, math.ceil(x2)), min(height - 1, math.ceil(y2))
    if xb <= xa or yb <= ya:
        return "UNKNOWN"
    h, s, v = rgb_to_hsv(rgb[ya : yb + 1, xa : xb + 1])
    lit = (s >= LIT_S) & (v >= LIT_V)
    n_lit = int(lit.sum())
    area = (xb - xa + 1) * (yb - ya + 1)
    if n_lit < MIN_LIT_RATIO * area:
        return "UNKNOWN"
    red = int((lit & ((h <= 10) | (h >= 160))).sum())
    if red >= DOMINANT * n_lit:
        return "RED"
    green = int((lit & (h >= 40) & (h <= 95)).sum())
    return "GREEN" if green >= DOMINANT * n_lit else "UNKNOWN"
