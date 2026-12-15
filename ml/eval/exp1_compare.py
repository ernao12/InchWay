"""实验一补充：同一批图上比较两次运行（提示词 v1 和 v2），给配对差值和检验（ml/eval/exp1/prompt-v2.md）。

输入两个目录里 exp1_run.py 记下的 raw-*.jsonl（--base、--new），人工标签和单价同 exp1_report.py，
只比两边都有结果的模型，按 --split 选校准集或测试集。口径和 exp1_report.py 一致（复用它的 predict 和读文件的函数）：
    - Top-1、无效拒识、漏报是配对比较：两边各自的值，差值（new − base）的 95% 置信区间（同一批图有放回抽样
      2000 次），精确 McNemar 检验（只看两边结论一对一错的图，双侧）。
    - 有无判断的平衡准确率 =（有效图里说有的比例 + 无效图里说没有的比例）/ 2 = (1 + Youden J) / 2，
      不受无效图占比影响：拒识升、漏报也跟着升时，用它区分“真的分得更开”和“只是更爱说没有”。只给差值的置信区间。
    - 严重度 ±1 级和 MAE 两边各算各的（只算人工判为有效、模型也说有障碍的图，分母不同），不做配对检验。
    - 自报概率的取值个数、落在 0.2–0.8 之间的比例：看模型给的概率有没有分档。
    - 严格 JSON 合规、平均 token、延迟 P50、每千张成本：两边各算各的。
调提示词时只看校准集（--split calib）；测试集等提示词定稿后只跑一次（--split test）。

在 test 环境运行（仓库根目录）：
    python -I -X utf8 ml/eval/exp1_compare.py --base ml/reports/exp1 --new ml/reports/exp1/v2 --split test \\
        --md ml/reports/exp1/v2/compare-test.md --json ml/reports/exp1/v2/compare-test.json
--pair 对照模型=新模型 用来比两个不同的模型（如豆包 2.0-lite 和 2.1-lite，同一个提示词）。
--show changes 把两边结论不同的图逐张打印到终端，--show errors 打印 new 判错的图（编号、人工标签、预测、
模型写的观察字段和描述），用来看错例，不写文件。
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import os
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # -I 模式不会自动把脚本目录加进来

from exp1_report import BOOT, FAIL, INVALID, SEED, ci, latest, load_runs, pct, predict, read_jsonl  # noqa: E402

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
CORE = ("has_obstacle", "confidence", "type_code", "severity", "description")


def mcnemar(only_base: int, only_new: int) -> float:
    """精确 McNemar 检验（二项检验，双侧）：参数是只有 base 对、只有 new 对的图数。"""
    n = only_base + only_new
    if n == 0:
        return 1.0
    tail = sum(math.comb(n, i) for i in range(min(only_base, only_new) + 1)) / 2**n
    return min(1.0, 2 * tail)


def paired(base_ok: np.ndarray, new_ok: np.ndarray, rng: np.random.Generator) -> dict:
    """两边逐张对错（True 为对）的配对比较；差值 = new 的比例 − base 的比例。"""
    n = len(base_ok)
    idx = rng.integers(0, n, size=(BOOT, n))
    diff = new_ok[idx].mean(axis=1) - base_ok[idx].mean(axis=1)
    only_base, only_new = int((base_ok & ~new_ok).sum()), int((~base_ok & new_ok).sum())
    return {
        "n": n,
        "base": round(float(base_ok.mean()), 6),
        "new": round(float(new_ok.mean()), 6),
        "diff": round(float(new_ok.mean() - base_ok.mean()), 6),
        "diff_ci": ci(diff),
        "only_base": only_base,
        "only_new": only_new,
        "mcnemar_p": round(mcnemar(only_base, only_new), 6),
    }


def balanced(valid: np.ndarray, base_yes: np.ndarray, new_yes: np.ndarray, rng: np.random.Generator) -> dict:
    """有无判断的平衡准确率（valid：人工判为有效；*_yes：模型说有障碍），差值的置信区间按图有放回抽样。"""

    def score(yes: np.ndarray, v: np.ndarray) -> float:
        return float((yes[v].mean() + (~yes[~v]).mean()) / 2)

    n = len(valid)
    idx = rng.integers(0, n, size=(BOOT, n))
    diffs = np.array([score(new_yes[i], valid[i]) - score(base_yes[i], valid[i]) for i in idx])
    b, w = score(base_yes, valid), score(new_yes, valid)
    return {
        "n": n,
        "base": round(b, 6),
        "new": round(w, 6),
        "diff": round(w - b, 6),
        "diff_ci": ci(diffs),
        "only_base": None,
        "only_new": None,
        "mcnemar_p": None,
    }


def single(rows: dict[str, dict], items: list[dict], gt: dict[str, dict], price: dict | None) -> dict:
    """一次运行自己的指标（不配对）。"""
    preds = {it["id"]: predict(rows.get(it["id"])) for it in items}
    ok = [rows[it["id"]] for it in items if "content" in rows.get(it["id"], {})]
    sev = [
        abs(preds[it["id"]][1] - gt[it["id"]]["severity"])
        for it in items
        if gt[it["id"]]["valid"] and preds[it["id"]][0] not in (INVALID, FAIL)
    ]
    probs = np.array([preds[it["id"]][2] for it in items if preds[it["id"]][2] is not None], float)
    lat = np.array([r["latency_s"] for r in ok if r.get("latency_s") is not None], float)
    tok_in = np.array([r.get("prompt_tokens") or 0 for r in ok], float)
    tok_out = np.array([r.get("completion_tokens") or 0 for r in ok], float)
    shas = sorted({r.get("prompt_sha", "") for r in ok} - {""})
    return {
        "replied": len(ok),
        "prompt_version": sorted({r.get("prompt_version", "") for r in ok}),
        "prompt_sha": shas,
        "severity": {
            "n": len(sev),
            "within1": round(float(np.mean([e <= 1 for e in sev])), 6) if sev else None,
            "mae": round(float(np.mean(sev)), 6) if sev else None,
        },
        "prob_levels": len({round(float(p), 2) for p in probs}),
        "prob_mid_share": round(float(((probs > 0.2) & (probs < 0.8)).mean()), 6) if len(probs) else None,
        "strict_rate": round(sum(1 for r in ok if not r.get("strict_problems")) / len(items), 6),
        "tokens": {"in": round(float(tok_in.mean()), 1), "out": round(float(tok_out.mean()), 1)} if len(ok) else None,
        "latency_p50": round(float(np.percentile(lat, 50)), 2) if len(lat) else None,
        "cost_per_1k_yuan": round(float(((tok_in * price["input"] + tok_out * price["output"]) / 1e6).mean() * 1000), 3)
        if price and len(ok)
        else None,
    }


def observations(row: dict | None) -> str:
    """模型输出里除核心五个字段以外的观察字段（v2 才有），拼成一行。"""
    if not row or "content" not in row:
        return ""
    text = row["content"]
    try:
        data = json.loads(text[text.find("{") : text.rfind("}") + 1])
    except json.JSONDecodeError:
        return ""
    return "；".join(f"{k}={v}" for k, v in data.items() if k not in CORE) if isinstance(data, dict) else ""


def show(kind: str, model: str, items: list[dict], gt: dict, base: dict, new: dict) -> None:
    def fmt(row: dict | None) -> str:
        code, severity, prob = predict(row)
        head = code if severity is None else f"{code} {severity}"
        return head if prob is None else f"{head}（{prob:.2f}）"

    print(f"\n== {model}：{'两边结论不同的图' if kind == 'changes' else 'new 判错的图'}")
    for it in items:
        g = gt[it["id"]]
        b, n = predict(base.get(it["id"]))[0], predict(new.get(it["id"]))[0]
        if (kind == "changes" and b == n) or (kind == "errors" and n == g["code"]):
            continue
        row = new.get(it["id"]) or {}
        label = g["code"] if g["code"] == INVALID else f"{g['code']} {g['severity']}"
        desc = (row.get("parsed") or {}).get("description", "")
        print(f"{it['id']}  人工 {label:<9} base {fmt(base.get(it['id'])):<14} new {fmt(row):<14} {desc}")
        obs = observations(row)
        if obs:
            print(f"{'':10}{obs}")


def summary_md(res: dict) -> str:
    m = res["meta"]
    lines = [
        f"{m['split_name']} {m['n']} 张（无效 {m['n_invalid']}、有效 {m['n_valid']}）。"
        f"base = `{m['base']}`，new = `{m['new']}`。",
        "",
        "| 模型 | 指标 | base | new | 差值（95% CI） | 只 base 对 / 只 new 对 | McNemar p |",
        "|---|---|---|---|---|---|---|",
    ]
    for model, r in res["models"].items():
        names = {
            "top1": "Top-1（{} 张）",
            "invalid_rejection": "无效拒识（{} 张）",
            "miss_rate": "漏报（{} 张，越低越好）",
            "balanced": "有无判断平衡准确率（{} 张）",
        }
        for i, (key, name) in enumerate(names.items()):
            p = r["paired"][key]
            if key == "miss_rate":  # 配对是按“没漏报”算的，展示时换回漏报率；+ 0.0 免得显示成 -0.0
                vb, vn = 1 - p["base"], 1 - p["new"]
                d, lo, hi = -p["diff"] + 0.0, -p["diff_ci"][1] + 0.0, -p["diff_ci"][0] + 0.0
            else:
                vb, vn, d, lo, hi = p["base"], p["new"], p["diff"], p["diff_ci"][0], p["diff_ci"][1]
            lines.append(
                f"| {model if i == 0 else ''} | {name.format(p['n'])} | {pct(round(vb, 6))} | {pct(round(vn, 6))} "
                f"| {d * 100:+.1f} 个百分点（{lo * 100:+.1f}～{hi * 100:+.1f}） "
                + (
                    "| — | — |"
                    if p["mcnemar_p"] is None
                    else f"| {p['only_base']} / {p['only_new']} | {p['mcnemar_p']:.4f} |"
                )
            )
    lines += [
        "",
        "| 模型 | 运行 | 严重度 ±1 级（张数） | 严重度 MAE | 自报概率取值数 / 落在 0.2–0.8 | 严格 JSON | "
        "平均 token 入 / 出 | 延迟 P50 | 每千张成本 |",
        "|---|---|---|---|---|---|---|---|---|",
    ]
    for model, r in res["models"].items():
        for i, side in enumerate(("base", "new")):
            s = r[side]
            sev, tok = s["severity"], s["tokens"] or {}
            mae = "—" if sev["mae"] is None else f"{sev['mae']:.2f}"
            cost = "—" if s["cost_per_1k_yuan"] is None else f"{s['cost_per_1k_yuan']:.2f} 元"
            lines.append(
                f"| {model if i == 0 else ''} | {side}（{'、'.join(s['prompt_version'])}） "
                f"| {pct(sev['within1'])}（{sev['n']}） | {mae} | {s['prob_levels']} / {pct(s['prob_mid_share'])} "
                f"| {pct(s['strict_rate'])} | {tok.get('in', '—')} / {tok.get('out', '—')} "
                f"| {s['latency_p50']} 秒 | {cost} |"
            )
    return "\n".join(lines) + "\n"


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--base", default=str(REPO / "ml" / "reports" / "exp1"), help="对照组的 raw-*.jsonl 所在目录")
    ap.add_argument("--new", required=True, help="新一组的 raw-*.jsonl 所在目录")
    ap.add_argument("--split", choices=("calib", "test"), required=True)
    ap.add_argument("--models", default="", help="只比这些模型（逗号分隔的模型名），默认两边都有的全比")
    ap.add_argument("--pair", default="", help="比两个不同的模型：对照模型=新模型")
    ap.add_argument("--candidates", default=str(HERE / "exp1" / "candidates.csv"))
    ap.add_argument("--labels", default=str(HERE / "exp1" / "labels.jsonl"))
    ap.add_argument("--prices", default=str(HERE / "exp1" / "prices.json"))
    ap.add_argument("--md", help="结果表写到这个 Markdown 文件")
    ap.add_argument("--json", help="全部数字写到这个 JSON 文件")
    ap.add_argument("--show", choices=("changes", "errors"), help="在终端逐张打印，看错例用")
    args = ap.parse_args()

    gt = latest(read_jsonl(Path(args.labels)))
    with open(args.candidates, encoding="utf-8") as f:
        items = [it for it in csv.DictReader(f) if it["split"] == args.split and it["id"] in gt]
    with open(args.prices, encoding="utf-8") as f:
        prices = json.load(f)["models"]
    base_runs, providers = load_runs(Path(args.base))
    new_runs, _ = load_runs(Path(args.new))
    wanted = {m.strip() for m in args.models.split(",") if m.strip()}
    order = ("qwen", "glm", "doubao")  # 和 exp1_report.py 的表一样的顺序
    if args.pair:
        b_model, _, n_model = args.pair.partition("=")
        if b_model not in base_runs or n_model not in new_runs:
            raise SystemExit(f"--base 里要有 {b_model}、--new 里要有 {n_model}")
        pairs = [(b_model, n_model)]
    else:
        models = sorted(
            (m for m in base_runs if m in new_runs and (not wanted or m in wanted)),
            key=lambda m: order.index(providers[m]) if providers[m] in order else len(order),
        )
        if not models:
            raise SystemExit("两个目录里没有共同的模型（或 --models 没对上）")
        pairs = [(m, m) for m in models]

    def rel(p: str) -> str:
        return Path(os.path.relpath(Path(p).resolve(), REPO)).as_posix()

    invalid = np.array([gt[it["id"]]["code"] == INVALID for it in items])
    res = {
        "meta": {
            "split": args.split,
            "split_name": "校准集" if args.split == "calib" else "测试集",
            "n": len(items),
            "n_invalid": int(invalid.sum()),
            "n_valid": int((~invalid).sum()),
            "base": rel(args.base),
            "new": rel(args.new),
            "method": {"bootstrap": BOOT, "seed": SEED, "test": "精确 McNemar（双侧）"},
        },
        "models": {},
    }
    for b_model, n_model in pairs:
        model = b_model if b_model == n_model else f"{b_model} → {n_model}"
        base, new = base_runs[b_model], new_runs[n_model]
        missing = [it["id"] for it in items if it["id"] not in new or it["id"] not in base]
        if missing:
            print(f"注意：{model} 有 {len(missing)} 张图某一边没有结果，按“失败”算错")
        b_pred = [predict(base.get(it["id"]))[0] for it in items]
        n_pred = [predict(new.get(it["id"]))[0] for it in items]
        truth = [gt[it["id"]]["code"] for it in items]
        rng = np.random.default_rng(SEED)
        res["models"][model] = {
            "paired": {
                "top1": paired(
                    np.array([p == t for p, t in zip(b_pred, truth, strict=True)]),
                    np.array([p == t for p, t in zip(n_pred, truth, strict=True)]),
                    rng,
                ),
                "invalid_rejection": paired(
                    np.array([p == INVALID for p in b_pred])[invalid],
                    np.array([p == INVALID for p in n_pred])[invalid],
                    rng,
                ),
                "miss_rate": paired(  # 按“没漏报”配对，展示时换回漏报率
                    np.array([p != INVALID for p in b_pred])[~invalid],
                    np.array([p != INVALID for p in n_pred])[~invalid],
                    rng,
                ),
                "balanced": balanced(
                    ~invalid, np.array([p != INVALID for p in b_pred]), np.array([p != INVALID for p in n_pred]), rng
                ),
            },
            "base": single(base, items, gt, prices.get(b_model)),
            "new": single(new, items, gt, prices.get(n_model)),
        }
        if args.show:
            show(args.show, model, items, gt, base, new)

    md = summary_md(res)
    print("\n" + md)
    if args.md:
        Path(args.md).write_text(md, encoding="utf-8", newline="\n")
    if args.json:
        with open(args.json, "w", encoding="utf-8", newline="\n") as f:
            json.dump(res, f, ensure_ascii=False, indent=2)
            f.write("\n")


if __name__ == "__main__":
    main()
