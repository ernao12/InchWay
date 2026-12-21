"""S5 大模型接入预研（规划 §10.5 S5）。

对同一张照片分别调用各平台的多模态模型，检查输出是否符合识别 Schema，记录延迟和 token 用量。
请求与线上完全一致：复用 ai-service 的提示词模板、人脸打码和 JPEG 压缩，消息格式同 app/llm.py。

本机不装 Python，在 ai-service 镜像里运行（仓库根目录执行）：

    docker run --rm --env-file deploy/.env -v "$PWD:/repo" inchway-ai-service:latest \
        python /repo/ml/eval/s5_probe.py --video /repo/data/videos/N01.mov --at 95 \
        --targets qwen,glm,doubao --out /repo/ml/reports/s5-probe.json

--targets 写“平台”或“平台=模型”：平台决定用哪组 {平台}_BASE_URL / {平台}_API_KEY，不写模型时用 {平台}_MODEL。
--no-thinking 关掉深度思考（千问传 enable_thinking=false，其他平台传 thinking.type=disabled），看延迟能降多少。
--question 不跑识别，只问一个看图才能答对的问题，用来确认模型真的看到了图片（纯文本模型会忽略图片瞎猜）。
输出里不含密钥；照片只在内存里处理，不落盘（--save-image 指定时才保存打码后的图，便于核对）。
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time
from datetime import UTC, datetime
from pathlib import Path
from urllib.parse import urlparse

sys.path.insert(0, "/app")  # ai-service 镜像里的代码目录

from app.llm import USER_TEXT  # noqa: E402
from app.parser import ParseError, parse  # noqa: E402
from app.privacy import FaceRedactor, open_upright, to_jpeg  # noqa: E402
from app.prompt import PROMPT_VERSION, load_template, system_prompt  # noqa: E402
from app.schemas import TypeOption  # noqa: E402

FIELDS: dict[str, tuple[type, ...]] = {
    "has_obstacle": (bool,),
    "confidence": (int, float),
    "type_code": (str,),
    "severity": (int,),
    "description": (str,),
}


def expected_fields(template: str) -> dict[str, tuple[type, ...]]:
    """模板里输出格式那行 JSON 样例的字段和类型，严格检查按它来：v1 就是 FIELDS，v2 在结论前多了几个观察字段。"""
    kinds = {bool: (bool,), int: (int,), float: (int, float), str: (str,)}
    for line in reversed(template.splitlines()):
        line = line.strip()
        if not (line.startswith("{") and line.endswith("}")):
            continue
        try:
            sample = json.loads(line)
        except json.JSONDecodeError:
            continue  # 比如 {{TYPES}} 占位符
        if isinstance(sample, dict) and sample:
            return {k: kinds.get(type(v), (type(v),)) for k, v in sample.items()}
    return FIELDS


def strict_problems(content: str, valid_codes: set[str], fields: dict[str, tuple[type, ...]] = FIELDS) -> list[str]:
    """比线上解析更严的检查：线上会容忍代码块、截断越界值，这里把这些都记下来，作为选模型的依据。"""
    problems: list[str] = []
    text = content.strip()
    start, end = text.find("{"), text.rfind("}")
    if start < 0 or end <= start:
        return ["输出里没有 JSON 对象"]
    if start > 0 or end < len(text) - 1:
        problems.append("JSON 外面还有其他文字（如代码块、说明）")
    try:
        data = json.loads(text[start:end + 1])
    except json.JSONDecodeError:
        return problems + ["JSON 不合法"]
    if not isinstance(data, dict):
        return problems + ["不是 JSON 对象"]
    for key, types in fields.items():
        if key not in data:
            problems.append(f"缺少 {key}")
        elif not isinstance(data[key], types) or (types == (int,) and isinstance(data[key], bool)):
            problems.append(f"{key} 类型不对")
    extra = sorted(set(data) - set(fields))
    if extra:
        problems.append("多了字段 " + "、".join(extra))
    conf = data.get("confidence")
    if isinstance(conf, (int, float)) and not isinstance(conf, bool) and not 0 <= conf <= 1:
        problems.append("confidence 不在 0–1")
    sev = data.get("severity")
    if isinstance(sev, int) and not isinstance(sev, bool) and not 1 <= sev <= 5:
        problems.append("severity 不在 1–5")
    if isinstance(data.get("type_code"), str) and data["type_code"] not in valid_codes:
        problems.append("type_code 不在分类表里")
    if isinstance(data.get("description"), str) and len(data["description"]) > 40:
        problems.append("description 超过 40 字")
    return problems


def load_frame(video: str, at_s: float):
    """从视频里取一帧（OpenCV），返回 PIL 图片。"""
    import cv2
    from PIL import Image

    cap = cv2.VideoCapture(video)
    if not cap.isOpened():
        raise SystemExit(f"打不开视频 {video}")
    cap.set(cv2.CAP_PROP_POS_MSEC, at_s * 1000)
    ok, bgr = cap.read()
    cap.release()
    if not ok:
        raise SystemExit(f"视频第 {at_s} 秒取不到画面")
    return Image.fromarray(cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB))


def thinking_off(provider: str) -> dict:
    """各平台关深度思考的参数：千问 enable_thinking，智谱和方舟 thinking.type。"""
    return {"enable_thinking": False} if provider == "qwen" else {"thinking": {"type": "disabled"}}


def thinking_on(provider: str) -> dict:
    """打开深度思考（实验一补充，ml/eval/exp1/thinking.md）：参数同 thinking_off，取值相反。"""
    return {"enable_thinking": True} if provider == "qwen" else {"thinking": {"type": "enabled"}}


def call(provider: str, model: str, prompt: str | None, jpeg: bytes, timeout_s: float, text: str = USER_TEXT,
         no_thinking: bool = False, thinking: bool = False, temperature: float = 0.1) -> dict:
    import base64

    from openai import OpenAI

    prefix = provider.upper()
    base_url = os.getenv(f"{prefix}_BASE_URL", "").strip()
    api_key = os.getenv(f"{prefix}_API_KEY", "").strip()
    row: dict = {"provider": provider, "model": model, "host": urlparse(base_url).netloc}
    if not base_url or not api_key or not model:
        row["error"] = f"{prefix}_BASE_URL / {prefix}_API_KEY / 模型名没配齐"
        return row
    client = OpenAI(base_url=base_url, api_key=api_key, timeout=timeout_s, max_retries=0)
    data_url = "data:image/jpeg;base64," + base64.b64encode(jpeg).decode("ascii")
    messages = ([{"role": "system", "content": prompt}] if prompt else []) + [
        {"role": "user", "content": [
            {"type": "image_url", "image_url": {"url": data_url}},
            {"type": "text", "text": text},
        ]},
    ]
    extra = thinking_off(provider) if no_thinking else thinking_on(provider) if thinking else None
    started = time.perf_counter()
    for attempt in range(2):
        try:
            resp = client.chat.completions.create(model=model, temperature=temperature, messages=messages,
                                                  extra_body=extra)
            break
        except Exception as e:  # noqa: BLE001  记录各平台的原始报错，便于判断是否支持图片
            msg = str(e)
            # 有的推理模型只接受固定的 temperature（如 1 或 0.6），按报错里的值再试一次并记下来
            fixed = re.search(r"temperature.{0,20}only ([0-9.]+) is allowed", msg)
            if attempt == 0 and fixed:
                temperature = float(fixed.group(1))
                row["note"] = f"这个模型只接受 temperature={fixed.group(1)}"
                started = time.perf_counter()
                continue
            row["latency_s"] = round(time.perf_counter() - started, 2)
            row["error"] = f"{type(e).__name__}: {msg[:300]}"
            return row
    row["latency_s"] = round(time.perf_counter() - started, 2)
    usage = getattr(resp, "usage", None)
    if usage is not None:
        row["prompt_tokens"] = getattr(usage, "prompt_tokens", None)
        row["completion_tokens"] = getattr(usage, "completion_tokens", None)
        reasoning_tokens = getattr(getattr(usage, "completion_tokens_details", None), "reasoning_tokens", None)
        if reasoning_tokens:  # 已含在 completion_tokens 里，按输出计费
            row["reasoning_tokens"] = reasoning_tokens
    message = resp.choices[0].message
    row["content"] = message.content or ""
    reasoning = getattr(message, "reasoning_content", None)  # 开了深度思考时平台另给的思考过程
    if reasoning:
        row["reasoning"] = reasoning
    return row


def main() -> None:
    ap = argparse.ArgumentParser(description="S5：同一张照片分别调用各平台，检查输出是否符合 Schema")
    src = ap.add_mutually_exclusive_group(required=True)
    src.add_argument("--image", help="照片路径")
    src.add_argument("--video", help="视频路径，配合 --at 取一帧")
    ap.add_argument("--at", type=float, default=0, help="从视频第几秒取帧")
    ap.add_argument("--targets", default="qwen,glm,doubao", help="逗号分隔：平台 或 平台=模型")
    ap.add_argument("--taxonomy", default="/repo/data/taxonomy/obstacle-types.json")
    ap.add_argument("--repeat", type=int, default=1, help="每个模型调用几次（看延迟波动和输出稳定性）")
    ap.add_argument("--timeout", type=float, default=60)
    ap.add_argument("--out", help="结果写成 JSON")
    ap.add_argument("--save-image", help="把打码后的照片存下来，便于人工核对")
    ap.add_argument("--no-thinking", action="store_true", help="关掉深度思考")
    ap.add_argument("--question", help="不跑识别，只问这个看图问题（确认模型看得到图片）")
    args = ap.parse_args()

    with open(args.taxonomy, encoding="utf-8") as f:
        types = [TypeOption(code=t["code"], name=t["name"], example=t.get("example")) for t in json.load(f)["types"]]
    valid = {t.code for t in types}
    # 默认用仓库里当前的提示词（镜像里那份是构建时复制的，可能过期）
    repo_prompts = "/repo/prompts" if Path("/repo/prompts").is_dir() else "/app/prompts"
    prompts_dir = Path(os.getenv("PROMPTS_DIR") or repo_prompts)
    prompt = system_prompt(load_template(prompts_dir), types)

    if args.image:
        with open(args.image, "rb") as f:
            picture = open_upright(f.read())
        source = os.path.basename(args.image)
    else:
        picture = load_frame(args.video, args.at)
        source = f"{os.path.basename(args.video)}@{args.at:g}s"
    picture.thumbnail((1280, 1280))
    redactor = FaceRedactor(Path(os.getenv("FACE_MODEL", "/app/models/face_detection_yunet_2023mar.onnx")))
    redacted, faces = redactor.redact(picture)
    jpeg = to_jpeg(redacted, 1280)
    if args.save_image:
        with open(args.save_image, "wb") as f:
            f.write(jpeg)

    rows = []
    for target in [t.strip() for t in args.targets.split(",") if t.strip()]:
        provider, _, model = target.partition("=")
        provider = provider.strip().lower()
        model = model.strip() or os.getenv(f"{provider.upper()}_MODEL", "").strip()
        for i in range(args.repeat):
            if args.question:
                row = call(provider, model, None, jpeg, args.timeout, text=args.question, no_thinking=args.no_thinking)
                row["run"] = i + 1
                rows.append(row)
                print(f"{provider:7} {model:24} {row.get('latency_s', '-'):>6}s  "
                      f"{row.get('error') or (row.get('content') or '').strip()[:60]}", flush=True)
                continue
            row = call(provider, model, prompt, jpeg, args.timeout, no_thinking=args.no_thinking)
            row["run"] = i + 1
            row["no_thinking"] = args.no_thinking
            if "content" in row:
                row["schema_problems"] = strict_problems(row["content"], valid)
                try:
                    rec = parse(row["content"], valid)
                    row["parsed"] = rec.model_dump()
                except ParseError as e:
                    row["parse_error"] = str(e)
            rows.append(row)
            ok = "符合" if row.get("schema_problems") == [] else ("可解析" if "parsed" in row else "失败")
            print(f"{provider:7} {model:24} 第{i + 1}次 {row.get('latency_s', '-'):>6}s  {ok}  "
                  f"{row.get('error') or row.get('schema_problems') or row.get('parsed', {}).get('description', '')}",
                  flush=True)

    result = {
        "generated_at": datetime.now(UTC).isoformat(timespec="seconds"),
        "prompt_version": PROMPT_VERSION,
        "source": source,
        "image_px": list(redacted.size),
        "jpeg_bytes": len(jpeg),
        "faces_blurred": faces,
        "question": args.question,
        "no_thinking": args.no_thinking,
        "rows": rows,
    }
    if args.out:
        os.makedirs(os.path.dirname(args.out), exist_ok=True)
        with open(args.out, "w", encoding="utf-8", newline="\n") as f:
            json.dump(result, f, ensure_ascii=False, indent=2)
        print("已写出", args.out)


if __name__ == "__main__":
    main()
