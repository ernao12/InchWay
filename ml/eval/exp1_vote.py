"""实验一补充：多次采样投票（ml/eval/exp1/self-consistency.md）。

读取 sample-1 到 sample-5 的 raw-qwen.jsonl，按事先定好的规则对每张图投票，
合成一份与 exp1_run.py 同格式的 raw-qwen.jsonl，供 exp1_report.py 和 exp1_compare.py 直接计算指标。

规则（见任务卡 T-006 第 5.3 节）：
    - 每张图只用能解析的回复（有 parsed 字段）；同一个目录里有多行时，取最后一行成功的。
    - 能解析的回复少于 3 次，这张图记为失败（写 error，不投票）。
    - 有没有障碍：说“有”的票数 >= 说“没有”的票数就算有（平票也算有）。
    - 类型：在说“有”的回复里取出现最多的 type_code；并列时取采样编号最小的那次。
    - 严重度：投给该类型的回复的严重度中位数；偶数个时取中间两个里较大的那个。
    - 概率：每次按 exp1_report.predict 换算为有障碍的概率（说有取 confidence，说没有取 1 - confidence），
      能解析的几次取平均记作 p_bar；parsed.confidence 写 p_bar（判有时）或 1 - p_bar（判无时），
      使 exp1_report 读出的概率恰好为 p_bar。另记 vote_share = 说有票数 / 能解析次数。
    - 合并统计：latency_s 取 5 次最大值，prompt_tokens / completion_tokens 取 5 次之和，
      strict_problems 取 5 次并集。

在本机 test 环境运行（仓库根目录）：
    python -I -X utf8 ml/eval/exp1_vote.py
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # -I 模式不会自动把脚本目录加进来

from exp1_report import read_jsonl  # noqa: E402

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
MODEL_NAME = "qwen3.5-flash"
MIN_PARSED = 3


def load_sample(path: Path) -> dict[str, dict]:
    """读取单个采样目录的 raw-qwen.jsonl：同一张图取最后一行成功的；都没成功则取最后一行失败的。"""
    rows: dict[str, dict] = {}
    for row in read_jsonl(path):
        old = rows.get(row["id"])
        if old is None or "error" in old or "error" not in row:
            rows[row["id"]] = row
    return rows


def prob_has_obstacle(parsed: dict) -> float:
    """按 exp1_report.predict 口径换算有障碍的概率。"""
    conf = float(parsed["confidence"])
    return conf if parsed["has_obstacle"] else 1.0 - conf


def merge_strict_problems(sample_rows: list[dict | None]) -> list[str]:
    """合并 5 次采样的 strict_problems 并集（保序去重）；有未拿到内容的采样也记入。"""
    problems: list[str] = []
    for r in sample_rows:
        if r is None or "content" not in r:
            if "采样调用失败" not in problems:
                problems.append("采样调用失败")
            continue
        for p in r.get("strict_problems", []):
            if p not in problems:
                problems.append(p)
    return problems


def vote_image(image_id: str, split: str, sample_rows: list[dict | None]) -> dict:
    """按 5 次采样结果为单张图投票，产出与 exp1_run.py 兼容的一行记录。"""
    present = [r for r in sample_rows if r is not None]
    parsed_rows = [r for r in present if "error" not in r and "parsed" in r]
    votes = [
        {"has_obstacle": r["parsed"]["has_obstacle"], "type_code": r["parsed"]["type_code"]}
        if r is not None and "error" not in r and "parsed" in r
        else None
        for r in sample_rows
    ]
    latencies = [r["latency_s"] for r in present if r.get("latency_s") is not None]
    latency_s = round(max(latencies), 2) if latencies else None
    prompt_tokens = sum(r.get("prompt_tokens") or 0 for r in present)
    completion_tokens = sum(r.get("completion_tokens") or 0 for r in present)
    temperature = next((r["temperature"] for r in present if "temperature" in r), 0.7)

    if len(parsed_rows) < MIN_PARSED:
        base = parsed_rows[0] if parsed_rows else (present[0] if present else {})
        return {
            "id": image_id,
            "split": split,
            "provider": base.get("provider", "qwen"),
            "model": MODEL_NAME,
            "prompt_version": base.get("prompt_version", "v1"),
            "prompt_sha": base.get("prompt_sha", ""),
            "host": base.get("host", ""),
            "latency_s": latency_s,
            "prompt_tokens": prompt_tokens,
            "completion_tokens": completion_tokens,
            "temperature": temperature,
            "votes": votes,
            "error": f"能解析的回复不足 {MIN_PARSED} 次（仅 {len(parsed_rows)}/{len(sample_rows)} 次）",
        }

    first = parsed_rows[0]
    yes_rows = [r for r in parsed_rows if r["parsed"]["has_obstacle"]]
    no_rows = [r for r in parsed_rows if not r["parsed"]["has_obstacle"]]
    n_yes = len(yes_rows)
    n_parsed = len(parsed_rows)
    has_obstacle = n_yes >= n_parsed - n_yes

    p_bar = sum(prob_has_obstacle(r["parsed"]) for r in parsed_rows) / n_parsed
    vote_share = round(n_yes / n_parsed, 6)

    if has_obstacle:
        counts = Counter(r["parsed"]["type_code"] for r in yes_rows)
        max_votes = max(counts.values())
        type_code = next(r["parsed"]["type_code"] for r in yes_rows if counts[r["parsed"]["type_code"]] == max_votes)
        type_rows = [r for r in yes_rows if r["parsed"]["type_code"] == type_code]
        sevs = sorted(int(r["parsed"]["severity"]) for r in type_rows)
        severity = sevs[len(sevs) // 2]
        description = type_rows[0]["parsed"]["description"]
        confidence = round(p_bar, 6)
    else:
        type_code = no_rows[0]["parsed"]["type_code"]
        severity = int(no_rows[0]["parsed"]["severity"])
        description = no_rows[0]["parsed"]["description"]
        confidence = round(1.0 - p_bar, 6)

    return {
        "id": image_id,
        "split": split,
        "provider": first["provider"],
        "model": MODEL_NAME,
        "prompt_version": first["prompt_version"],
        "prompt_sha": first["prompt_sha"],
        "host": first["host"],
        "latency_s": latency_s,
        "prompt_tokens": prompt_tokens,
        "completion_tokens": completion_tokens,
        "strict_problems": merge_strict_problems(sample_rows),
        "content": first["content"],
        "parsed": {
            "has_obstacle": has_obstacle,
            "confidence": confidence,
            "type_code": type_code,
            "severity": severity,
            "description": description,
        },
        "temperature": temperature,
        "votes": votes,
        "vote_share": vote_share,
    }


def main() -> None:
    base_dir = REPO / "ml" / "reports" / "exp1" / "self-consistency"
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument(
        "--inputs",
        nargs="+",
        default=[str(base_dir / f"sample-{i}") for i in range(1, 6)],
        help="5 次采样目录，按采样编号从小到大排列",
    )
    ap.add_argument("--candidates", default=str(HERE / "exp1" / "candidates.csv"))
    ap.add_argument("--out", default=str(base_dir / "vote"), help="投票结果输出目录")
    args = ap.parse_args()

    with open(args.candidates, encoding="utf-8") as f:
        items = list(csv.DictReader(f))
    samples = [load_sample(Path(d) / "raw-qwen.jsonl") for d in args.inputs]

    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    out_path = out_dir / "raw-qwen.jsonl"

    ok_count = 0
    fail_count = 0
    with open(out_path, "w", encoding="utf-8", newline="\n") as f:
        for it in items:
            row = vote_image(it["id"], it["split"], [s.get(it["id"]) for s in samples])
            if "error" in row:
                fail_count += 1
            else:
                ok_count += 1
            f.write(json.dumps(row, ensure_ascii=False) + "\n")

    print(f"投票完成：共 {len(items)} 张，有效投票 {ok_count} 张，失败 {fail_count} 张 -> {out_path}")


if __name__ == "__main__":
    main()
