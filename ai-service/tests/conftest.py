"""测试共用的图片和客户端。不调用真实大模型（规划 §8.3）。"""

from __future__ import annotations

import io

import numpy as np
import pytest
from fastapi.testclient import TestClient
from PIL import Image

from app import main

TAXONOMY = [
    {"code": "A01", "name": "盲道被车辆占压", "example": "共享单车、电动车停在盲道上"},
    {"code": "C01", "name": "人行道被占、净宽不足", "example": "机动车违停、店铺外摆占道"},
    {"code": "E99", "name": "其他（需人工判定）", "example": "—"},
]


def pattern_image(seed: int = 0, size: tuple[int, int] = (320, 240)) -> Image.Image:
    """可复现的随机色块图（没有人脸）。"""
    rng = np.random.default_rng(seed)
    w, h = size
    blocks = rng.integers(0, 255, size=(h // 20, w // 20, 3), dtype=np.uint8)
    arr = np.kron(blocks, np.ones((20, 20, 1), dtype=np.uint8))
    return Image.fromarray(arr, "RGB")


def encode(image: Image.Image, fmt: str = "PNG", **kwargs) -> bytes:
    out = io.BytesIO()
    image.save(out, format=fmt, **kwargs)
    return out.getvalue()


class FakeLlm:
    """记录收到的提示词，返回预设的输出。"""

    name = "fake"
    model = "fake-vision"

    def __init__(self, reply: str | Exception):
        self.reply = reply
        self.prompts: list[str] = []

    def complete(self, system_prompt: str, image_jpeg: bytes) -> str:
        self.prompts.append(system_prompt)
        assert image_jpeg[:2] == b"\xff\xd8", "发给大模型的应该是 JPEG"
        if isinstance(self.reply, Exception):
            raise self.reply
        return self.reply


@pytest.fixture
def client_with():
    """client_with(llm) 返回一个把大模型替换成 llm 的测试客户端。"""
    clients = []

    def make(llm):
        main.app.dependency_overrides[main.get_llm] = lambda: llm
        c = TestClient(main.app)
        clients.append(c)
        return c

    yield make
    main.app.dependency_overrides.clear()
