"""解析模型输出，规则与 Java 的 AiResultParser 一致：容忍代码块和说明文字，越界截断，未知类型归为 E99。"""

from __future__ import annotations

import json

from app.schemas import Recognition


class ParseError(ValueError):
    """模型输出里解析不出合法的 JSON 对象。"""


def _clamp(v: float, lo: float, hi: float) -> float:
    return max(lo, min(hi, v))


def parse(content: str | None, valid_codes: set[str]) -> Recognition:
    if not content or not content.strip():
        raise ParseError("模型没有返回内容")
    start, end = content.find("{"), content.rfind("}")
    if start < 0 or end <= start:
        raise ParseError("模型输出里没有 JSON 对象")
    try:
        data = json.loads(content[start:end + 1])
    except json.JSONDecodeError as e:
        raise ParseError("模型输出的 JSON 不合法") from e
    if not isinstance(data, dict):
        raise ParseError("模型输出不是 JSON 对象")

    code = str(data.get("type_code", "E99")).strip().upper()
    if code not in valid_codes:
        code = "E99"
    try:
        confidence = float(data.get("confidence", 0.5))
    except (TypeError, ValueError):
        confidence = 0.5
    try:
        severity = int(data.get("severity", 2))
    except (TypeError, ValueError):
        severity = 2
    description = str(data.get("description", ""))[:80]
    return Recognition(
        has_obstacle=bool(data.get("has_obstacle", True)),
        confidence=_clamp(confidence, 0.0, 1.0),
        type_code=code,
        severity=int(_clamp(severity, 1, 5)),
        description=description,
    )
