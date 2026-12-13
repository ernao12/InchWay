"""隐私处理（FR-S02）：按 EXIF 方向摆正、检测人脸并模糊、去掉 EXIF（手机照片里带拍摄位置）。

人脸检测用 OpenCV 的 YuNet（OpenCV Zoo，Apache-2.0）。模型文件不入库，构建镜像时下载并校验 SHA-256；
找不到模型时只去 EXIF、不打码，并在响应里返回 faces = null，调用方据此决定是否人工复核。
车牌打码随后续版本加入（规划 §4.2 的兜底方案是用大模型返回的框在 Java 侧打码）。
"""

from __future__ import annotations

import io
import logging
from pathlib import Path

import cv2
import numpy as np
from PIL import Image, ImageOps

log = logging.getLogger(__name__)


class FaceRedactor:
    def __init__(self, model_path: Path, score_threshold: float = 0.6):
        self._detector = None
        if not model_path.is_file():
            log.warning("人脸模型不存在（%s），只去 EXIF、不打码", model_path)
            return
        try:
            self._detector = cv2.FaceDetectorYN.create(str(model_path), "", (320, 320), score_threshold, 0.3, 50)
        except cv2.error as e:
            # 文件损坏或没有读权限：降级为不打码（响应里 faces = null），而不是让每个请求都失败
            log.error("人脸模型加载失败（%s）：%s", model_path, e)

    @property
    def available(self) -> bool:
        return self._detector is not None

    def detect(self, bgr: np.ndarray) -> list[tuple[int, int, int, int]]:
        if self._detector is None:
            return []
        h, w = bgr.shape[:2]
        self._detector.setInputSize((w, h))
        _, faces = self._detector.detect(bgr)
        if faces is None:
            return []
        return [tuple(int(round(v)) for v in f[:4]) for f in faces]

    def redact(self, image: Image.Image) -> tuple[Image.Image, int | None]:
        """返回打码后的图片和人脸数（模型不可用时人脸数为 None）。"""
        if self._detector is None:
            return image, None
        bgr = cv2.cvtColor(np.asarray(image.convert("RGB")), cv2.COLOR_RGB2BGR)
        boxes = self.detect(bgr)
        for box in boxes:
            blur_box(bgr, box)
        return Image.fromarray(cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)), len(boxes)


def blur_box(bgr: np.ndarray, box: tuple[int, int, int, int], margin: float = 0.2) -> None:
    """把框（外扩 20%）内的像素做强高斯模糊，原地修改。"""
    x, y, w, h = box
    h_img, w_img = bgr.shape[:2]
    dx, dy = int(w * margin), int(h * margin)
    x0, y0 = max(0, x - dx), max(0, y - dy)
    x1, y1 = min(w_img, x + w + dx), min(h_img, y + h + dy)
    if x1 <= x0 or y1 <= y0:
        return
    k = max(31, (max(x1 - x0, y1 - y0) // 3) | 1)
    bgr[y0:y1, x0:x1] = cv2.GaussianBlur(bgr[y0:y1, x0:x1], (k, k), 0)


def open_upright(data: bytes) -> Image.Image:
    """读取图片并按 EXIF 方向摆正；不是图片时抛 ValueError。"""
    try:
        image = Image.open(io.BytesIO(data))
        image.load()
    except Exception as e:  # Pillow 对坏文件会抛多种异常
        raise ValueError("不是可识别的图片") from e
    if image.format not in {"JPEG", "PNG"}:
        raise ValueError(f"不支持的图片格式：{image.format}（只支持 JPEG、PNG）")
    return ImageOps.exif_transpose(image).convert("RGB")


def to_jpeg(image: Image.Image, max_side: int, quality: int = 85) -> bytes:
    """缩到最长边不超过 max_side，重新编码为不带 EXIF 的 JPEG。"""
    img = image.copy()
    img.thumbnail((max_side, max_side), Image.Resampling.LANCZOS)
    out = io.BytesIO()
    img.save(out, format="JPEG", quality=quality, optimize=True)
    return out.getvalue()
