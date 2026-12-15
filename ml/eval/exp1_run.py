"""实验一（规划 §6.1.5）：三家多模态大模型在评测集上的识别结果，原样记录下来，供 exp1_report.py 对照人工标签算指标。

请求和线上完全一致：复用 ai-service 的提示词模板、人脸打码、缩到 1280、JPEG 压缩和输出解析，深度思考按线上默认关闭；
消息格式和 S5 预研相同（s5_probe.call）。每家模型一个线程、按顺序调用；结果一张图一行追加写入，
中断后重跑会跳过已经成功的图、重试失败的图。模型输出和人工标签无关，可以和标注同时进行。

在 ai-service 镜像里运行（仓库根目录，Git Bash 加 MSYS_NO_PATHCONV=1；密钥从 deploy/.env 读，输出里没有密钥和图片）：
    docker run --rm --user 0 --env-file deploy/.env -v D:/d/InchWay:/repo inchway-ai-service:latest \\
        python /repo/ml/eval/exp1_run.py --targets qwen,glm=glm-4.6v,doubao
输出 ml/reports/exp1/raw-<平台>.jsonl（镜像默认用户不能写挂载目录，所以加 --user 0）。
智谱用付费的 glm-4.6v：免费的 glm-4.6v-flash 从 S5 到 12-12 凌晨一直返回 429（该模型当前访问量过大）。

提示词 v2 实验（ml/eval/exp1/prompt-v2.md）：镜像里只打包了线上用的模板，--prompts 改读仓库里的 prompts/，
--prompt-version 选版本，--split calib 只跑校准集（调提示词时用），--out 换个目录，免得和 v1 的结果混在一起：
    docker run --rm --user 0 --env-file deploy/.env -v D:/d/InchWay:/repo inchway-ai-service:latest \\
        python /repo/ml/eval/exp1_run.py --targets qwen,glm=glm-4.6v,doubao \\
        --prompts /repo/prompts --prompt-version v2 --out /repo/ml/reports/exp1/v2
每行记下提示词版本和模板 SHA-256 的前 12 位（prompt_sha），调参时同一个版本号改过几稿也分得清；
严格 JSON 检查的字段按模板里的 JSON 样例来（s5_probe.expected_fields）。

深度思考实验（ml/eval/exp1/thinking.md）：--thinking 打开深度思考（千问 enable_thinking=true），每行记下
thinking、思考用的 token（reasoning_tokens，已含在 completion_tokens 里）和平台返回的思考过程（reasoning）；
思考慢，--workers 让同一家并发调用几张，--timeout 放宽：
    docker run --rm --user 0 --env-file deploy/.env -v D:/d/InchWay:/repo inchway-ai-service:latest \\
        python /repo/ml/eval/exp1_run.py --targets qwen --thinking --workers 6 --timeout 180 \\
        --prompts /repo/prompts --prompt-version v1 --out /repo/ml/reports/exp1/thinking/v1

多次采样投票实验（ml/eval/exp1/self-consistency.md）：--temperature 指定采样温度（默认 0.1，和线上一致），
每行记下 temperature；同一张图采样多次后用 exp1_vote.py 投票合成：
    docker run --rm --user 0 --env-file deploy/.env -v D:/d/InchWay:/repo inchway-ai-service:latest \\
        python /repo/ml/eval/exp1_run.py --targets qwen --prompts /repo/prompts --prompt-version v1 \\
        --temperature 0.7 --workers 4 --out /repo/ml/reports/exp1/self-consistency/sample-1
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import os
import re
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, "/app")  # ai-service 镜像里的代码目录
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from app.parser import ParseError, parse  # noqa: E402
from app.privacy import FaceRedactor, open_upright, to_jpeg  # noqa: E402
from app.prompt import PROMPT_VERSION, load_template, system_prompt  # noqa: E402
from app.schemas import TypeOption  # noqa: E402
from s5_probe import call, expected_fields, strict_problems  # noqa: E402

MAX_SIDE = 1280
# 限流（429，免费模型高峰期常见）时的重试次数；每次等 5、10、20、40、60 秒
RETRIES = 6
# 连续这么多张重试完还被限流，就停掉这一家（智谱免费的 glm-4.6v-flash 从 S5 起一直 429，不白等几个小时）
GIVE_UP_AFTER = 3
# 平台报错里可能带账号编号（如豆包的用量上限提示），写进结果前隐去
ACCOUNT_ID = re.compile(r"(account|账号)\s*\[?\d{6,}\]?", re.IGNORECASE)


def prepare(path: Path, redactor: FaceRedactor) -> tuple[bytes, int]:
    """和线上 /v1/recognize 一样：转正、缩到 1280、人脸打码、JPEG。"""
    picture = open_upright(path.read_bytes())
    picture.thumbnail((MAX_SIDE, MAX_SIDE))
    redacted, faces = redactor.redact(picture)
    return to_jpeg(redacted, MAX_SIDE), faces


def finished(path: Path, model: str) -> set[str]:
    """这个模型已经拿到回复的图（解析失败也算拿到了：那是要统计的结果，不重跑）。"""
    done: set[str] = set()
    if path.exists():
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.strip():
                row = json.loads(line)
                if "error" not in row and row.get("model") == model:
                    done.add(row["id"])
    return done


def run_target(
    target: str,
    items: list[dict],
    jpegs: dict,
    prompt: str,
    codes: set[str],
    fields: dict,
    version: tuple[str, str],
    out_dir: Path,
    timeout_s: float,
    lock: threading.Lock,
    thinking: bool = False,
    workers: int = 1,
    temperature: float = 0.1,
) -> None:
    provider, _, model = target.partition("=")
    model = model or os.getenv(f"{provider.upper()}_MODEL", "").strip()
    out = out_dir / f"raw-{provider}.jsonl"
    done = finished(out, model)
    todo = [it for it in items if it["id"] not in done]
    state = {"errors": 0, "limited_in_a_row": 0, "stopped": False}

    def one(it: dict) -> None:
        with lock:
            if not state["stopped"] and state["limited_in_a_row"] >= GIVE_UP_AFTER:
                state["stopped"] = True
                print(f"{provider}（{model}）连续 {GIVE_UP_AFTER} 张都被限流，先停下，过一阵重跑会接着做", flush=True)
            if state["stopped"]:
                return
        jpeg, faces = jpegs[it["id"]]
        for attempt in range(RETRIES):
            row = call(
                provider,
                model,
                prompt,
                jpeg,
                timeout_s,
                no_thinking=not thinking,
                thinking=thinking,
                temperature=temperature,
            )
            limited = "error" in row and ("429" in row["error"] or "RateLimit" in row["error"])
            if not limited or attempt == RETRIES - 1:
                break
            time.sleep(min(60, 5 * 2**attempt))
        with lock:
            state["limited_in_a_row"] = state["limited_in_a_row"] + 1 if limited else 0
        if provider == "glm":
            time.sleep(1)  # 智谱限流严，请求之间隔一下
        if "error" in row:
            row["error"] = ACCOUNT_ID.sub(r"\1 [已隐去]", row["error"])
        row.update(
            {
                "id": it["id"],
                "split": it["split"],
                "faces_blurred": faces,
                "prompt_version": version[0],
                "prompt_sha": version[1],
                "temperature": temperature,
                "attempts": attempt + 1,
            }
        )
        if thinking:
            row["thinking"] = True
        if "content" in row:
            row["strict_problems"] = strict_problems(row["content"], codes, fields)
            try:
                row["parsed"] = parse(row["content"], codes).model_dump()
            except ParseError as e:
                row["parse_error"] = str(e)
        with lock, open(out, "a", encoding="utf-8", newline="\n") as f:
            if "content" not in row:
                state["errors"] += 1
            f.write(json.dumps(row, ensure_ascii=False) + "\n")

    with ThreadPoolExecutor(max_workers=max(1, workers)) as pool:
        list(pool.map(one, todo))
    with lock:
        summary = f"本次调用 {len(todo)} 张，失败 {state['errors']} 张，之前已完成 {len(done)} 张"
        print(f"{provider}（{model}）：{summary}", flush=True)


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--targets", default="qwen,glm,doubao", help="平台或“平台=模型”，逗号分隔")
    ap.add_argument("--candidates", default="/repo/ml/eval/exp1/candidates.csv")
    ap.add_argument("--images", default="/repo/build/datasets/wotr/WOTR/JPEGImages")
    ap.add_argument("--taxonomy", default="/repo/data/taxonomy/obstacle-types.json")
    ap.add_argument("--out", default="/repo/ml/reports/exp1")
    ap.add_argument("--timeout", type=float, default=60.0)
    ap.add_argument("--limit", type=int, default=0, help="只跑前 N 张（试跑用）")
    ap.add_argument("--prompts", default="/app/prompts", help="提示词模板目录，默认镜像里打包的那份")
    ap.add_argument("--prompt-version", default=PROMPT_VERSION, help="读 recognize-<版本>.txt")
    ap.add_argument("--split", choices=("all", "calib", "test"), default="all", help="只跑校准集或测试集")
    ap.add_argument("--thinking", action="store_true", help="打开深度思考（默认按线上关闭）")
    ap.add_argument("--workers", type=int, default=1, help="同一家同时调用几张（默认 1，按顺序）")
    ap.add_argument("--temperature", type=float, default=0.1, help="采样温度（默认 0.1，和线上一致）")
    args = ap.parse_args()

    with open(args.candidates, encoding="utf-8") as f:
        items = [it for it in csv.DictReader(f) if args.split in ("all", it["split"])]
    if args.limit:
        items = items[: args.limit]
    with open(args.taxonomy, encoding="utf-8") as f:
        types = [TypeOption(code=t["code"], name=t["name"], example=t.get("example")) for t in json.load(f)["types"]]
    codes = {t.code for t in types}
    template = load_template(Path(args.prompts), args.prompt_version)
    prompt = system_prompt(template, types)
    version = (args.prompt_version, hashlib.sha256(template.encode("utf-8")).hexdigest()[:12])
    fields = expected_fields(template)
    redactor = FaceRedactor(Path(os.getenv("FACE_MODEL", "/app/models/face_detection_yunet_2023mar.onnx")))
    jpegs = {it["id"]: prepare(Path(args.images) / f"{it['id']}.jpg", redactor) for it in items}
    faces = sum(v[1] for v in jpegs.values())
    print(f"评测集 {len(items)} 张（{args.split}），提示词 {version[0]}（{version[1]}），", end="")
    print(f"打码人脸共 {faces} 张" + ("，深度思考打开" if args.thinking else ""), flush=True)

    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    lock = threading.Lock()
    threads = [
        threading.Thread(
            target=run_target,
            args=(t, items, jpegs, prompt, codes, fields, version, out_dir, args.timeout, lock),
            kwargs={"thinking": args.thinking, "workers": args.workers, "temperature": args.temperature},
        )
        for t in args.targets.split(",")
    ]
    for t in threads:
        t.start()
    for t in threads:
        t.join()


if __name__ == "__main__":
    main()
