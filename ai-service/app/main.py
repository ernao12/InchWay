"""寸步无碍 AI 服务（FastAPI）：POST /v1/recognize 识别 + 打码 + pHash，GET /health。

接口契约与 Java 的 PythonAiAdapter 一致：multipart 表单字段 image、taxonomy（JSON 数组）、prompt_version。
大模型调用失败返回 502、未配置返回 503，Java 侧据此熔断并切到直连。
"""

from __future__ import annotations

import base64
import json
import logging
from functools import lru_cache

from fastapi import Depends, FastAPI, File, Form, HTTPException, UploadFile
from pydantic import ValidationError

from app.config import Settings
from app.llm import LlmClient, MockLlm, OpenAiCompatibleClient, failure_summary
from app.parser import ParseError, parse
from app.phash import phash
from app.privacy import FaceRedactor, open_upright, to_jpeg
from app.prompt import PROMPT_VERSION, load_template, system_prompt
from app.schemas import RecognizeResponse, TypeOption

MAX_IMAGE_BYTES = 10 * 1024 * 1024

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
log = logging.getLogger("ai-service")

app = FastAPI(title="寸步无碍 AI 服务", version="0.1.0",
              description="多模型识别、隐私打码、图片去重（规划 §4.9）")


@lru_cache
def get_settings() -> Settings:
    return Settings.from_env()


@lru_cache
def get_template() -> str:
    return load_template(get_settings().prompts_dir)


@lru_cache
def get_redactor() -> FaceRedactor:
    return FaceRedactor(get_settings().face_model)


def get_llm() -> LlmClient | None:
    s = get_settings()
    if s.mock:
        return MockLlm()
    if s.provider.configured:
        return _real_llm(s.provider.name)
    return None


@lru_cache
def _real_llm(name: str) -> LlmClient:
    s = get_settings()
    return OpenAiCompatibleClient(s.provider, s.timeout_s, s.disable_thinking)


@app.get("/health")
def health(settings: Settings = Depends(get_settings), redactor: FaceRedactor = Depends(get_redactor)) -> dict:
    return {
        "status": "ok",
        "mock": settings.mock,
        "provider": settings.provider.name,
        "llm_configured": settings.mock or settings.provider.configured,
        "face_model": redactor.available,
        "prompt_version": PROMPT_VERSION,
    }


@app.post("/v1/recognize", response_model=RecognizeResponse)
def recognize(
    image: UploadFile = File(..., description="照片（JPEG 或 PNG，最大 10 MB）"),
    taxonomy: str = Form(..., description="分类字典：JSON 数组，元素含 code、name、example"),
    prompt_version: str = Form(PROMPT_VERSION),
    settings: Settings = Depends(get_settings),
    template: str = Depends(get_template),
    redactor: FaceRedactor = Depends(get_redactor),
    llm: LlmClient | None = Depends(get_llm),
) -> RecognizeResponse:
    if prompt_version != PROMPT_VERSION:
        raise HTTPException(400, f"提示词版本不一致：服务端是 {PROMPT_VERSION}，请求是 {prompt_version}")
    data = image.file.read(MAX_IMAGE_BYTES + 1)
    if len(data) > MAX_IMAGE_BYTES:
        raise HTTPException(400, "照片不能超过 10 MB")
    try:
        picture = open_upright(data)
    except ValueError as e:
        raise HTTPException(400, str(e)) from e
    try:
        types = [TypeOption(**t) for t in json.loads(taxonomy)]
    except (json.JSONDecodeError, TypeError, ValidationError) as e:
        raise HTTPException(400, "taxonomy 不是合法的 JSON 数组") from e
    if not types:
        raise HTTPException(400, "taxonomy 不能为空")

    picture.thumbnail((settings.max_side, settings.max_side))
    image_hash = phash(picture)
    redacted, faces = redactor.redact(picture)
    jpeg = to_jpeg(redacted, settings.max_side)

    if llm is None:
        raise HTTPException(503, f"大模型 {settings.provider.name} 未配置（地址、密钥、模型名）")
    try:
        content = llm.complete(system_prompt(template, types), jpeg)
    except Exception as e:
        log.warning("调用 %s 失败：%s", llm.name, failure_summary(e))
        raise HTTPException(502, f"调用 {llm.name} 失败") from e
    try:
        rec = parse(content, {t.code for t in types})
    except ParseError as e:
        raise HTTPException(502, f"{llm.name} 的输出无法解析：{e}") from e

    return RecognizeResponse(
        **rec.model_dump(),
        provider=llm.name,
        model=llm.model,
        prompt_version=PROMPT_VERSION,
        phash=image_hash,
        faces=faces,
        redacted_image=base64.b64encode(jpeg).decode("ascii"),
    )
