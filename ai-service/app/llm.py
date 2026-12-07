"""大模型客户端：一个 openai SDK 改 base_url 和 model 就能调三家 OpenAI 兼容接口（规划 §4.9）。"""

from __future__ import annotations

import base64
from typing import Protocol

from app.config import Provider

USER_TEXT = "请判断这张照片，只输出 JSON。"

MOCK_REPLY = (
    '{"has_obstacle": true, "confidence": 0.8, "type_code": "E99", "severity": 2,'
    ' "description": "模拟识别结果（未接入大模型）"}'
)


class LlmClient(Protocol):
    name: str
    model: str

    def complete(self, system_prompt: str, image_jpeg: bytes) -> str: ...


def thinking_off_params(provider_name: str) -> dict:
    """各平台关掉深度思考的参数（与 Java 的 DirectLlmAdapter 一致）：百炼 enable_thinking，智谱和方舟 thinking.type。"""
    return {"enable_thinking": False} if provider_name == "qwen" else {"thinking": {"type": "disabled"}}


class OpenAiCompatibleClient:
    """与 Java 的 DirectLlmAdapter 发同样的请求：system 提示词 + 图片 data URL + 一句说明；默认关掉深度思考。"""

    def __init__(self, provider: Provider, timeout_s: float, disable_thinking: bool = True):
        from openai import OpenAI

        self.name = provider.name
        self.model = provider.model
        self._extra_body = thinking_off_params(provider.name) if disable_thinking else None
        self._client = OpenAI(base_url=provider.base_url, api_key=provider.api_key, timeout=timeout_s, max_retries=1)

    def complete(self, system_prompt: str, image_jpeg: bytes) -> str:
        data_url = "data:image/jpeg;base64," + base64.b64encode(image_jpeg).decode("ascii")
        resp = self._client.chat.completions.create(
            model=self.model,
            temperature=0.1,
            extra_body=self._extra_body,
            messages=[
                {"role": "system", "content": system_prompt},
                {
                    "role": "user",
                    "content": [
                        {"type": "image_url", "image_url": {"url": data_url}},
                        {"type": "text", "text": USER_TEXT},
                    ],
                },
            ],
        )
        return resp.choices[0].message.content or ""


class MockLlm:
    """模拟模式（AI_SERVICE_MOCK=true）：不调用大模型，返回固定结果，来源标为 python-mock。"""

    name = "python-mock"
    model = "mock"

    def complete(self, system_prompt: str, image_jpeg: bytes) -> str:
        return MOCK_REPLY
