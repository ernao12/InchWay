"""配置：全部从环境变量读取，变量名与 deploy/.env 一致（Java 服务端读同一份）。"""

from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class Provider:
    """一个 OpenAI 兼容的大模型平台。"""

    name: str
    base_url: str
    api_key: str
    model: str

    @property
    def configured(self) -> bool:
        return bool(self.base_url and self.api_key and self.model)


@dataclass(frozen=True)
class Settings:
    provider: Provider
    mock: bool
    timeout_s: float
    prompts_dir: Path
    face_model: Path
    max_side: int

    @staticmethod
    def from_env() -> Settings:
        name = os.getenv("AI_DEFAULT_PROVIDER", "qwen").strip().lower()
        prefix = name.upper()
        provider = Provider(
            name=name,
            base_url=os.getenv(f"{prefix}_BASE_URL", "").strip(),
            api_key=os.getenv(f"{prefix}_API_KEY", "").strip(),
            model=os.getenv(f"{prefix}_MODEL", "").strip(),
        )
        return Settings(
            provider=provider,
            mock=os.getenv("AI_SERVICE_MOCK", "false").strip().lower() in {"1", "true", "yes"},
            timeout_s=float(os.getenv("AI_SERVICE_LLM_TIMEOUT", "30")),
            prompts_dir=Path(os.getenv("PROMPTS_DIR", Path(__file__).resolve().parents[2] / "prompts")),
            face_model=Path(os.getenv("FACE_MODEL", Path(__file__).resolve().parents[1] / "models"
                                      / "face_detection_yunet_2023mar.onnx")),
            max_side=int(os.getenv("AI_SERVICE_MAX_SIDE", "1280")),
        )
