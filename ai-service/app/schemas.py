"""接口数据结构。字段名与 Java 的 PythonAiAdapter / AiResultParser 约定一致。"""

from __future__ import annotations

from pydantic import BaseModel, Field


class TypeOption(BaseModel):
    """分类字典里的一个类型（Java 侧序列化 RecognitionRequest.TypeOption 传过来）。"""

    code: str
    name: str
    example: str | None = None


class Recognition(BaseModel):
    """模型给出的判断。"""

    has_obstacle: bool
    confidence: float = Field(ge=0, le=1, description="对 has_obstacle 这个判断的把握")
    type_code: str
    severity: int = Field(ge=1, le=5)
    description: str


class RecognizeResponse(Recognition):
    """POST /v1/recognize 的响应。"""

    provider: str = Field(description="python-mock、qwen、glm、doubao")
    model: str
    prompt_version: str
    phash: str = Field(description="64 位感知哈希（16 位十六进制），汉明距离 ≤ 8 视为相似图片")
    faces: int | None = Field(description="打码的人脸数；人脸模型不可用时为 null")
    redacted_image: str = Field(description="打码并去掉 EXIF 后的 JPEG（base64），供公开展示")
