"""解析、提示词、pHash、隐私处理。"""

from __future__ import annotations

import io
from pathlib import Path

import httpx2
import numpy as np
import openai
import pytest
from PIL import Image, ImageEnhance

from app.config import Provider, Settings
from app.llm import OpenAiCompatibleClient, failure_summary
from app.parser import ParseError, parse
from app.phash import hamming, phash
from app.privacy import FaceRedactor, blur_box, open_upright, to_jpeg
from app.prompt import load_template, system_prompt
from app.schemas import TypeOption
from tests.conftest import TAXONOMY, encode, pattern_image

CODES = {"A01", "C01", "E99"}


def test_parser_is_tolerant():
    r = parse('结果如下：\n```json\n{"has_obstacle": true, "confidence": 1.7, "type_code": "a01", "severity": 9,'
              ' "description": "单车压盲道"}\n```', CODES)
    assert (r.type_code, r.confidence, r.severity) == ("A01", 1.0, 5)
    assert parse('{"type_code": "Z42", "confidence": 0.6}', CODES).type_code == "E99"


def test_parser_rejects_garbage():
    with pytest.raises(ParseError):
        parse("我看不清这张图", CODES)
    with pytest.raises(ParseError):
        parse("", CODES)


def test_prompt_matches_java_format():
    template = load_template(Settings.from_env().prompts_dir)
    prompt = system_prompt(template, [TypeOption(**t) for t in TAXONOMY])
    assert "- A01 盲道被车辆占压（例：共享单车、电动车停在盲道上）" in prompt
    assert "- E99 其他（需人工判定）\n" in prompt
    assert "{{TYPES}}" not in prompt


def test_phash_is_stable_and_discriminative():
    a = pattern_image(1)
    brighter = ImageEnhance.Brightness(a).enhance(1.15)
    recompressed = Image.open(io.BytesIO(encode(a, "JPEG", quality=70)))
    other = pattern_image(2)
    assert phash(a) == phash(a.copy())
    assert hamming(phash(a), phash(brighter)) <= 8
    assert hamming(phash(a), phash(recompressed)) <= 8
    assert hamming(phash(a), phash(other)) > 8
    assert len(phash(a)) == 16


def test_open_upright_strips_exif_and_rejects_non_images():
    exif = Image.Exif()
    exif[0x0112] = 6  # Orientation：需要顺时针转 90°
    exif[0x010E] = "test"  # ImageDescription：重新编码后应该被去掉
    raw = encode(pattern_image(3, (320, 240)), "JPEG", exif=exif)
    upright = open_upright(raw)
    assert upright.size == (240, 320), "按 EXIF 方向摆正"
    out = Image.open(io.BytesIO(to_jpeg(upright, 1280)))
    assert not out.getexif(), "重新编码后不带 EXIF（手机照片里的拍摄位置就在 EXIF 里）"
    with pytest.raises(ValueError):
        open_upright(b"not an image")
    with pytest.raises(ValueError):
        open_upright(encode(pattern_image(4), "GIF"))


def test_to_jpeg_limits_size():
    big = pattern_image(5, (3000, 2000))
    out = Image.open(io.BytesIO(to_jpeg(big, 1280)))
    assert max(out.size) == 1280


def test_blur_box_only_changes_the_box():
    rng = np.random.default_rng(7)
    bgr = rng.integers(0, 255, size=(200, 200, 3), dtype=np.uint8)
    before = bgr.copy()
    blur_box(bgr, (80, 80, 40, 40), margin=0)
    assert not np.array_equal(bgr[80:120, 80:120], before[80:120, 80:120])
    assert np.array_equal(bgr[:70, :], before[:70, :])


def test_face_model_loads_and_finds_no_face_in_pattern():
    model = Settings.from_env().face_model
    redactor = FaceRedactor(model)
    if not model.is_file():
        assert not redactor.available
        pytest.skip("本机没有人脸模型（镜像里会有）")
    assert redactor.available
    redacted, faces = redactor.redact(pattern_image(8))
    assert faces == 0
    assert redacted.size == (320, 240)


def test_missing_face_model_degrades_gracefully():
    redactor = FaceRedactor(Path("/nonexistent/model.onnx"))
    image, faces = redactor.redact(pattern_image(9))
    assert faces is None and image.size == (320, 240)


def test_broken_face_model_degrades_instead_of_failing(tmp_path):
    broken = tmp_path / "broken.onnx"
    broken.write_bytes(b"this is not an onnx model")
    redactor = FaceRedactor(broken)
    assert not redactor.available
    _, faces = redactor.redact(pattern_image(10))
    assert faces is None


class _FakeCompletions:
    def __init__(self):
        self.kwargs = None

    def create(self, **kwargs):
        self.kwargs = kwargs

        class _Msg:
            content = '{"has_obstacle": false}'

        class _Choice:
            message = _Msg()

        class _Resp:
            choices = [_Choice()]

        return _Resp()


def _client_with_fake(provider_name: str, disable_thinking: bool) -> tuple[OpenAiCompatibleClient, _FakeCompletions]:
    client = OpenAiCompatibleClient(Provider(provider_name, "https://llm.example/v1", "k", "m"), 5, disable_thinking)
    fake = _FakeCompletions()
    client._client = type("C", (), {"chat": type("Ch", (), {"completions": fake})()})()
    return client, fake


def test_llm_turns_thinking_off_per_provider():
    qwen, fake = _client_with_fake("qwen", True)
    qwen.complete("系统提示", b"jpeg")
    assert fake.kwargs["extra_body"] == {"enable_thinking": False}
    assert fake.kwargs["messages"][1]["content"][0]["image_url"]["url"].startswith("data:image/jpeg;base64,")

    glm, fake = _client_with_fake("glm", True)
    glm.complete("系统提示", b"jpeg")
    assert fake.kwargs["extra_body"] == {"thinking": {"type": "disabled"}}

    keep, fake = _client_with_fake("doubao", False)
    keep.complete("系统提示", b"jpeg")
    assert fake.kwargs["extra_body"] is None


def test_failure_summary_drops_upstream_error_body():
    # 账号 ID 是编的；openai SDK 的异常信息里带着错误正文，日志只能留类型、状态码和错误码（D-07）
    body = {"code": "SetLimitExceeded", "message": "Your account [1234567890] has reached the limit"}
    # openai 3.x 的 HTTP 层是它自带依赖的 httpx2
    response = httpx2.Response(429, request=httpx2.Request("POST", "https://llm.example/v1/chat/completions"))
    e = openai.RateLimitError(f"Error code: 429 - {body}", response=response, body=body)
    assert "1234567890" in str(e)
    assert failure_summary(e) == "RateLimitError 429 SetLimitExceeded"
    assert failure_summary(openai.APIConnectionError(request=response.request)) == "APIConnectionError"
    assert failure_summary(ValueError("account 1234567890")) == "ValueError"


def test_settings_disable_thinking_by_default(monkeypatch):
    monkeypatch.delenv("AI_DISABLE_THINKING", raising=False)
    assert Settings.from_env().disable_thinking is True
    monkeypatch.setenv("AI_DISABLE_THINKING", "false")
    assert Settings.from_env().disable_thinking is False
