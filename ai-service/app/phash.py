"""64 位感知哈希（pHash）：灰度 → 缩到 32×32 → 二维 DCT → 取左上 8×8 低频 → 与中位数比较。

汉明距离 ≤ 8 视为相似图片（规划 §6.2.1）：同一用户连拍触发多样性折扣，不同用户高度相似则疑似盗图。
用 numpy 实现 DCT，不依赖 scipy。
"""

from __future__ import annotations

import numpy as np
from PIL import Image

_N = 32
_LOW = 8


def _dct_matrix(n: int) -> np.ndarray:
    k = np.arange(n).reshape(-1, 1)
    i = np.arange(n).reshape(1, -1)
    m = np.cos(np.pi * (2 * i + 1) * k / (2 * n))
    m[0, :] *= 1 / np.sqrt(2)
    return m * np.sqrt(2 / n)


_DCT = _dct_matrix(_N)


def phash(image: Image.Image) -> str:
    gray = image.convert("L").resize((_N, _N), Image.Resampling.LANCZOS)
    pixels = np.asarray(gray, dtype=np.float64)
    coeffs = _DCT @ pixels @ _DCT.T
    low = coeffs[:_LOW, :_LOW]
    bits = (low > np.median(low)).flatten()
    value = 0
    for b in bits:
        value = (value << 1) | int(b)
    return f"{value:016x}"


def hamming(a: str, b: str) -> int:
    return bin(int(a, 16) ^ int(b, 16)).count("1")
