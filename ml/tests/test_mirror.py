"""Python 版推理后处理和鸿蒙端用同样的假数据核对（对应 harmony/entry/src/test/Model.test.ets）：
两边逐步一致，实拍视频上的 Python 评测结果才能代表端侧。

    docker run --rm -v D:/d/InchWay:/repo -w /repo --entrypoint python inchway-ai-service:test -m pytest -q ml/tests
"""

from __future__ import annotations

import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "tactile"))
sys.path.insert(0, os.path.join(HERE, "..", "traffic"))

from light import COCO_TRAFFIC_LIGHT, classify_light, pick_light  # noqa: E402
from seg_model import (  # noqa: E402
    decode_boxes,
    detect_from_seg_outputs,
    letterbox_info,
    nms,
    to_model_input,
)


def fake_seg(proto_nhwc: bool, head_transposed: bool) -> list[np.ndarray]:
    """1 类、64 个候选框，只有第 0 个有分数且盖住 8×8 的输入；原型 2×2，只在右边一列为正。"""
    channels, n = 37, 64
    head = np.zeros((channels, n), dtype=np.float32)
    head[:6, 0] = [4, 4, 8, 8, 0.9, 1]
    protos = np.zeros((32, 2, 2), dtype=np.float32)
    protos[0] = [[-1, 1], [-1, 1]]
    det = head.T[None] if head_transposed else head[None]
    proto = protos.transpose(1, 2, 0)[None] if proto_nhwc else protos[None]
    return [det, proto]


def test_letterbox():
    lb = letterbox_info(240, 427, 320, 320)
    assert (lb.content_w, lb.content_h, lb.pad_x, lb.pad_y) == (180, 320, 70, 0)
    assert letterbox_info(240, 427, 192, 320).pad_x == 6


def test_input_padding():
    x, _ = to_model_input(np.zeros((4, 2, 3), dtype=np.uint8), 4, 4)
    assert abs(x[0, 0, 0, 0] - 114 / 255) < 1e-6
    assert x[0, 0, 0, 1] == 0


def test_decode_and_nms():
    n = 3
    out = np.zeros((6, n), dtype=np.float32)
    out[:4, 0], out[5, 0] = [50, 50, 20, 20], 0.9
    out[:4, 1], out[5, 1] = [52, 51, 20, 20], 0.8
    out[:4, 2], out[4, 2] = [10, 10, 4, 4], 0.2
    boxes = decode_boxes(out, 2, 0.3)
    assert len(boxes) == 2 and boxes[0].cls == 1 and boxes[0].x1 == 40
    assert len(nms(boxes, 0.5)) == 1
    assert decode_boxes(out, 2, 0.3, only_class=0) == []


def test_seg_outputs_any_layout():
    lb = letterbox_info(120, 213, 8, 8)
    for nhwc in (False, True):
        for transposed in (False, True):
            assert detect_from_seg_outputs(fake_seg(nhwc, transposed), lb, 120, 213).state == "LEFT"
    assert detect_from_seg_outputs([], lb, 120, 213).state == "LOST"


def solid(w: int, h: int, rgb: tuple[int, int, int]) -> np.ndarray:
    return np.tile(np.array(rgb, dtype=np.uint8), (h, w, 1))


def test_classify_colors():
    f = solid(60, 20, (20, 20, 20))
    f[2:18, 2:18] = (250, 30, 30)
    f[2:18, 22:38] = (30, 230, 160)
    f[2:18, 42:58] = (250, 190, 20)
    assert classify_light(f, 0, 0, 19, 19) == "RED"
    assert classify_light(f, 20, 0, 39, 19) == "GREEN"
    assert classify_light(f, 40, 0, 59, 19) == "UNKNOWN"
    assert classify_light(solid(20, 20, (60, 20, 20)), 0, 0, 19, 19) == "UNKNOWN"


def test_pick_light_prefers_biggest_coco_light():
    n, channels = 100, 84
    out = np.zeros((channels, n), dtype=np.float32)

    def put(j: int, cx: float, cy: float, w: float, h: float, cls: int, s: float) -> None:
        out[:4, j] = [cx, cy, w, h]
        out[4 + cls, j] = s

    put(0, 50, 50, 10, 20, COCO_TRAFFIC_LIGHT, 0.6)
    put(1, 150, 60, 30, 60, COCO_TRAFFIC_LIGHT, 0.5)
    put(2, 100, 100, 50, 100, 0, 0.95)
    lb = letterbox_info(320, 320, 320, 320)
    b = pick_light([out[None]], lb)
    assert b is not None and round(b.x1) == 135
    assert pick_light([np.zeros((1, channels, n), dtype=np.float32)], lb) is None
