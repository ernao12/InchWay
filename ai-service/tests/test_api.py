"""接口契约（与 Java 的 PythonAiAdapter 对齐）。"""

from __future__ import annotations

import base64
import io
import json

from PIL import Image

from app.prompt import PROMPT_VERSION
from tests.conftest import TAXONOMY, FakeLlm, encode, pattern_image

GOOD_REPLY = ('```json\n{"has_obstacle": true, "confidence": 0.9, "type_code": "A01", "severity": 3,'
              ' "description": "两辆共享单车停在盲道上"}\n```')


def post(client, image_bytes=None, taxonomy=None, prompt_version=PROMPT_VERSION):
    return client.post(
        "/v1/recognize",
        files={"image": ("photo.png", image_bytes or encode(pattern_image(1)), "image/png")},
        data={"taxonomy": json.dumps(taxonomy if taxonomy is not None else TAXONOMY, ensure_ascii=False),
              "prompt_version": prompt_version},
    )


def test_recognize_returns_contract_fields(client_with):
    llm = FakeLlm(GOOD_REPLY)
    r = post(client_with(llm))
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["has_obstacle"] is True
    assert body["confidence"] == 0.9
    assert body["type_code"] == "A01"
    assert body["severity"] == 3
    assert body["provider"] == "fake" and body["model"] == "fake-vision"
    assert body["prompt_version"] == PROMPT_VERSION
    assert len(body["phash"]) == 16
    redacted = Image.open(io.BytesIO(base64.b64decode(body["redacted_image"])))
    assert redacted.format == "JPEG"
    assert "A01 盲道被车辆占压" in llm.prompts[0], "分类字典注入了提示词"


def test_bad_inputs_are_400(client_with):
    c = client_with(FakeLlm(GOOD_REPLY))
    assert post(c, image_bytes=b"not an image").status_code == 400
    assert post(c, taxonomy=[]).status_code == 400
    assert c.post("/v1/recognize", files={"image": ("p.png", encode(pattern_image(1)), "image/png")},
                  data={"taxonomy": "{not json"}).status_code == 400
    assert post(c, prompt_version="v0").status_code == 400


def test_llm_failures_are_5xx_so_java_falls_back(client_with):
    assert post(client_with(FakeLlm(RuntimeError("timeout")))).status_code == 502
    assert post(client_with(FakeLlm("我看不清"))).status_code == 502
    assert post(client_with(None)).status_code == 503


def test_health(client_with):
    r = client_with(FakeLlm(GOOD_REPLY)).get("/health")
    assert r.status_code == 200
    assert r.json()["status"] == "ok"
