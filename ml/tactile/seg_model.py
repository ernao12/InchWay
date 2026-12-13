"""盲道分割模型推理的 Python 版，逐步对应鸿蒙端 ModelIO.ets 和 TactileModel.ets：

    letterbox（最近邻、补灰 114）→ ONNX 推理 → 解码候选框和 NMS → 掩膜系数乘原型（只取框内、sigmoid > 0.5）
    → 去掉补边、映射回处理帧（宽 120）→ tactile_cv.detect_from_mask（和颜色阈值共用判定）

用途：在实拍视频上做事件级测试（和颜色阈值对比），以及和模拟器上的逐帧日志对照。舍入方式按 JavaScript
（Math.round 是 floor(x + 0.5)，和 Python 的 round 不同），尽量让两边逐帧结果一致。
"""

from __future__ import annotations

import math
import os
import sys
from dataclasses import dataclass

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from tactile_cv import Detection, Params, detect_from_mask  # noqa: E402

PAD_VALUE = 114 / 255
SEG_CONF = 0.4
SEG_IOU = 0.5
MASK_DIM = 32
DEFAULT_PARAMS = Params()


def js_round(x: float) -> int:
    return math.floor(x + 0.5)


@dataclass
class Letterbox:
    in_w: int
    in_h: int
    scale: float
    pad_x: int
    pad_y: int
    content_w: int
    content_h: int


@dataclass
class Box:
    x1: float
    y1: float
    x2: float
    y2: float
    score: float
    cls: int
    index: int


def letterbox_info(src_w: int, src_h: int, in_w: int, in_h: int) -> Letterbox:
    scale = min(in_w / src_w, in_h / src_h)
    content_w = min(in_w, js_round(src_w * scale))
    content_h = min(in_h, js_round(src_h * scale))
    return Letterbox(in_w, in_h, scale, (in_w - content_w) // 2, (in_h - content_h) // 2, content_w, content_h)


def to_model_input(rgb: np.ndarray, in_w: int, in_h: int) -> tuple[np.ndarray, Letterbox]:
    """RGB 帧（H×W×3，uint8）→ 1×3×in_h×in_w 的 float32 输入，0–1。"""
    h, w = rgb.shape[:2]
    lb = letterbox_info(w, h, in_w, in_h)
    ys = np.minimum(h - 1, np.floor((np.arange(lb.content_h) + 0.5) / lb.scale).astype(np.int64))
    xs = np.minimum(w - 1, np.floor((np.arange(lb.content_w) + 0.5) / lb.scale).astype(np.int64))
    data = np.full((3, in_h, in_w), PAD_VALUE, dtype=np.float32)
    content = rgb[ys][:, xs].astype(np.float32) / 255.0
    data[:, lb.pad_y : lb.pad_y + lb.content_h, lb.pad_x : lb.pad_x + lb.content_w] = content.transpose(2, 0, 1)
    return data[None], lb


def head_output(out: np.ndarray) -> np.ndarray:
    """[1, C, N] 或 [1, N, C] → C×N。候选框有上千个、通道只有几十个，较小的一维是通道。"""
    a, b = out.shape[1], out.shape[2]
    return out[0] if a <= b else out[0].T


def decode_boxes(head: np.ndarray, num_classes: int, conf: float, only_class: int = -1) -> list[Box]:
    scores = head[4 : 4 + num_classes]
    if only_class >= 0:
        cls = np.full(head.shape[1], only_class)
        best = scores[only_class]
    else:
        cls = scores.argmax(axis=0)
        best = scores.max(axis=0)
    boxes = []
    for j in np.nonzero((best > 0) & (best >= conf))[0]:
        cx, cy, w, h = (float(v) for v in head[:4, j])
        boxes.append(Box(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, float(best[j]), int(cls[j]), int(j)))
    return boxes


def iou(a: Box, b: Box) -> float:
    w = max(0.0, min(a.x2, b.x2) - max(a.x1, b.x1))
    h = max(0.0, min(a.y2, b.y2) - max(a.y1, b.y1))
    inter = w * h
    union = (a.x2 - a.x1) * (a.y2 - a.y1) + (b.x2 - b.x1) * (b.y2 - b.y1) - inter
    return inter / union if union > 0 else 0.0


def nms(boxes: list[Box], thr: float) -> list[Box]:
    kept: list[Box] = []
    for b in sorted(boxes, key=lambda x: -x.score):
        if all(iou(k, b) <= thr for k in kept):
            kept.append(b)
    return kept


def decode_seg_mask(
    head: np.ndarray, num_classes: int, boxes: list[Box], protos: np.ndarray, in_w: int, in_h: int, y_min: int = 0
) -> np.ndarray:
    """protos：32×mh×mw。返回原型分辨率的 0/1 掩膜（各框的并集）；只算 y_min 行及以下（判定区以上不用算）。"""
    _, mh, mw = protos.shape
    mask = np.zeros((mh, mw), dtype=np.uint8)
    p64 = protos.astype(np.float64)
    for b in boxes:
        coef = head[4 + num_classes : 4 + num_classes + MASK_DIM, b.index].astype(np.float64)
        x0 = max(0, math.floor(b.x1 * mw / in_w))
        x1 = min(mw - 1, math.ceil(b.x2 * mw / in_w))
        y0 = max(y_min, math.floor(b.y1 * mh / in_h))
        y1 = min(mh - 1, math.ceil(b.y2 * mh / in_h))
        if x1 < x0 or y1 < y0:
            continue
        v = np.tensordot(coef, p64[:, y0 : y1 + 1, x0 : x1 + 1], axes=1)
        mask[y0 : y1 + 1, x0 : x1 + 1] |= (v > 0).astype(np.uint8)
    return mask


def mask_to_frame(mask: np.ndarray, lb: Letterbox, out_w: int, out_h: int) -> np.ndarray:
    mh, mw = mask.shape
    yin = lb.pad_y + (np.arange(out_h) + 0.5) * lb.content_h / out_h
    my = np.minimum(mh - 1, np.floor(yin * mh / lb.in_h).astype(np.int64))
    xin = lb.pad_x + (np.arange(out_w) + 0.5) * lb.content_w / out_w
    mx = np.minimum(mw - 1, np.floor(xin * mw / lb.in_w).astype(np.int64))
    return mask[my][:, mx]


def mask_from_outputs(
    outs: list[np.ndarray], lb: Letterbox, frame_w: int, frame_h: int, proc_w: int, roi_top: float = 0.0
) -> np.ndarray:
    """模型输出 → 处理帧（宽 proc_w、和原图同比例）上的盲道掩膜（对应 TactileModel.detectFromSegOutputs 的前半段）。
    检测头可以是 [1, C, N] 或 [1, N, C]，原型可以是 NCHW 或 NHWC；缺输出时返回全 0（判为丢失）。"""
    proc_h = max(1, js_round(frame_h * proc_w / frame_w))
    det = next((o for o in outs if o.ndim == 3), None)
    proto = next((o for o in outs if o.ndim == 4), None)
    if det is None or proto is None:
        return np.zeros((proc_h, proc_w), dtype=np.uint8)
    head = head_output(det)
    nc = head.shape[0] - 4 - MASK_DIM
    nhwc = proto.shape[3] == MASK_DIM and proto.shape[1] != MASK_DIM
    protos = proto[0].transpose(2, 0, 1) if nhwc else proto[0]
    boxes = nms(decode_boxes(head, nc, SEG_CONF), SEG_IOU) if nc >= 1 else []
    _, mh, _ = protos.shape
    # 判定只看 roi_top 以下：对应的原型行以上不用算；多减一行，免得取整误差丢掉判定区的第一行
    y_min = max(0, math.floor((lb.pad_y + roi_top * lb.content_h) * mh / lb.in_h) - 1)
    m = decode_seg_mask(head, nc, boxes, protos, lb.in_w, lb.in_h, y_min)
    return mask_to_frame(m, lb, proc_w, proc_h)


def detect_from_seg_outputs(
    outs: list[np.ndarray], lb: Letterbox, frame_w: int, frame_h: int, p: Params = DEFAULT_PARAMS
) -> Detection:
    return detect_from_mask(mask_from_outputs(outs, lb, frame_w, frame_h, p.width, p.roi_top), p)


class SegModel:
    """ONNX 分割模型（输入 1×3×H×W）。threads 只影响本机耗时，不影响结果（鸿蒙端用 4 线程）。"""

    def __init__(self, path: str, threads: int = 2) -> None:
        import onnxruntime as ort

        opts = ort.SessionOptions()
        opts.intra_op_num_threads = threads
        self.session = ort.InferenceSession(path, opts, providers=["CPUExecutionProvider"])
        inp = self.session.get_inputs()[0]
        self.input_name = inp.name
        self.in_h, self.in_w = int(inp.shape[2]), int(inp.shape[3])

    def detect(self, frame_bgr: np.ndarray, p: Params = DEFAULT_PARAMS) -> Detection:
        h, w = frame_bgr.shape[:2]
        x, lb = to_model_input(np.ascontiguousarray(frame_bgr[:, :, ::-1]), self.in_w, self.in_h)
        outs = self.session.run(None, {self.input_name: x})
        return detect_from_seg_outputs(outs, lb, w, h, p)
