"""实验一补充：三家模型组合（ml/eval/exp1/ensemble.md）。

不调接口，用 exp1_run.py 已经记下的原始回复，按几种规则把三家的结论组合成一个，和单个模型在同一批图上比较。
口径和 exp1_report.py、exp1_compare.py 一致（复用它们的函数）：
    - 每家的预测：has_obstacle 为 false 记为无效，否则取 type_code；调用失败的不投票。
    - 规则：多数票（主规则）、一家说有就算、三家都说有才算、平均概率 ≥ t。
    - 类型：说有的几家里取最多的类型，并列按优先顺序（校准集上“人工判为有效、自己也说有”的图里类型判对的比例，
      从高到低）；严重度取给出这个类型、排在最前的那一家；组合说有而三家都说没有时记 E99。
    - 平均概率：各家的校准后验（--calibration 的 x → y_posterior，表内线性插值，和保序回归的 predict 一致）取平均；
      t 在校准集上取有无判断平衡准确率最高的值，并列取最小的。
    - 优先顺序和 t 只用校准集（--calib-raw，默认同 --raw）定，再用到 --split 指定的划分上。
    - 配对比较（差值的自助法置信区间、精确 McNemar）用 exp1_compare.py 的函数，每组对比用同一个种子。
    - 时延：并发调用时取三家里最慢的那家，按每张图的最大值算 P50 / P95；每千张成本是三家之和。

在 test 环境运行（仓库根目录）：
    python -I -X utf8 ml/eval/exp1_ensemble.py --raw ml/reports/exp1 --split calib \\
        --md ml/reports/exp1/ensemble/v1-calib.md --json ml/reports/exp1/ensemble/v1-calib.json
只有测试集的重跑没有校准集，用 --calib-raw 指定定规则用的那次运行（--calibration 默认取它目录下的 calibration.json）。
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import sys
from collections import Counter
from pathlib import Path

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # -I 模式不会自动把脚本目录加进来

from exp1_compare import balanced, paired, single  # noqa: E402
from exp1_report import BOOT, FAIL, INVALID, SEED, ci, latest, load_runs, pct, predict, read_jsonl  # noqa: E402

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
ORDER = ("qwen", "glm", "doubao")  # 和 exp1_report.py 的表一样的顺序
RULES = {"majority": "多数票（主规则）", "any": "一家说有就算", "all": "三家都说有才算", "mean_prob": "平均概率"}
MAIN = "majority"

Vote = tuple[str, str, int | None, float | None]  # (模型, 预测类别, 严重度, 校准后验)


def votes_for(runs: dict, models: list[str], tables: dict, item_id: str) -> list[Vote]:
    out = []
    for m in models:
        code, sev, prob = predict(runs[m].get(item_id))
        post = None if prob is None else float(np.interp(prob, tables[m]["x"], tables[m]["y_posterior"]))
        out.append((m, code, sev, post))
    return out


def mean_post(votes: list[Vote]) -> float | None:
    posts = [v[3] for v in votes if v[1] != FAIL and v[3] is not None]
    return float(np.mean(posts)) if posts else None


def combine(votes: list[Vote], rule: str, t: float, priority: list[str]) -> tuple[str, int | None]:
    cast = [v for v in votes if v[1] != FAIL]
    if not cast:
        return FAIL, None
    yes = [v for v in cast if v[1] != INVALID]
    if rule == "majority":
        is_yes = 2 * len(yes) >= len(cast)  # 三家投票时至少两家；只有两家投票、一有一没有时算有
    elif rule == "any":
        is_yes = bool(yes)
    elif rule == "all":
        is_yes = len(yes) == len(cast)
    else:
        m = mean_post(cast)
        is_yes = m is not None and m >= t
    if not is_yes:
        return INVALID, None
    if not yes:
        return "E99", None
    counts = Counter(v[1] for v in yes)
    tied = {c for c, n in counts.items() if n == max(counts.values())}
    first = min((v for v in yes if v[1] in tied), key=lambda v: priority.index(v[0]))
    return first[1], first[2]


def priority_order(runs: dict, models: list[str], items: list[dict], gt: dict) -> tuple[list[str], dict]:
    """校准集上各家“人工判为有效、自己也说有”的图里类型判对的比例，从高到低；并列按 ORDER。"""
    score = {}
    for m in models:
        codes = [(predict(runs[m].get(it["id"]))[0], gt[it["id"]]["code"]) for it in items if gt[it["id"]]["valid"]]
        said = [(p, t) for p, t in codes if p not in (INVALID, FAIL)]
        score[m] = {"k": sum(p == t for p, t in said), "n": len(said)}
    rate = {m: s["k"] / s["n"] if s["n"] else 0.0 for m, s in score.items()}
    return sorted(models, key=lambda m: (-rate[m], models.index(m))), score


def pick_threshold(means: list[float | None], valid: np.ndarray) -> tuple[float, float]:
    """平均概率 ≥ t 算有：取平衡准确率最高的 t，并列取最小的。"""
    arr = np.array([np.nan if m is None else m for m in means], float)
    best: tuple[float, float] | None = None
    for t in np.unique(arr[~np.isnan(arr)]):
        yes = np.nan_to_num(arr, nan=-1.0) >= t
        ba = float((yes[valid].mean() + (~yes[~valid]).mean()) / 2)
        if best is None or ba > best[1] + 1e-12:
            best = (float(t), ba)
    if best is None:
        raise SystemExit("校准集上没有可用的概率")
    return best


def metrics(preds: list[tuple[str, int | None]], items: list[dict], gt: dict, boot_idx: np.ndarray) -> dict:
    truth = [gt[it["id"]]["code"] for it in items]
    codes = [p[0] for p in preds]
    correct = np.array([c == t for c, t in zip(codes, truth, strict=True)])
    invalid = np.array([t == INVALID for t in truth])
    yes = np.array([c != INVALID for c in codes])
    sev = [
        abs(p[1] - gt[it["id"]]["severity"])
        for p, it in zip(preds, items, strict=True)
        if gt[it["id"]]["valid"] and p[0] not in (INVALID, FAIL) and p[1] is not None
    ]
    n_inv, n_val = int(invalid.sum()), int((~invalid).sum())
    return {
        "top1": {"value": round(float(correct.mean()), 6), "ci": ci(correct[boot_idx].mean(axis=1))},
        "invalid_rejection": {"k": int((~yes & invalid).sum()), "n": n_inv},
        "misses": {"k": int((~yes & ~invalid).sum()), "n": n_val},
        "balanced": round(float((yes[~invalid].mean() + (~yes[invalid]).mean()) / 2), 6),
        "valid_type_correct": {
            "k": int(sum(c == t for c, t in zip(codes, truth, strict=True) if t != INVALID)),
            "n": n_val,
        },
        "severity": {
            "n": len(sev),
            "within1": round(float(np.mean([e <= 1 for e in sev])), 6) if sev else None,
            "mae": round(float(np.mean(sev)), 6) if sev else None,
        },
    }


def compare(base: list[str], new: list[str], truth: list[str]) -> dict:
    """单个模型（base）和组合（new）逐张配对，口径同 exp1_compare.py。"""
    invalid = np.array([t == INVALID for t in truth])
    b, n = np.array(base, dtype=object), np.array(new, dtype=object)
    rng = np.random.default_rng(SEED)
    return {
        "top1": paired(b == np.array(truth, dtype=object), n == np.array(truth, dtype=object), rng),
        "invalid_rejection": paired((b == INVALID)[invalid], (n == INVALID)[invalid], rng),
        "miss_rate": paired((b != INVALID)[~invalid], (n != INVALID)[~invalid], rng),  # 按“没漏报”配对
        "balanced": balanced(~invalid, b != INVALID, n != INVALID, rng),
    }


def frac(part: dict) -> str:
    return f"{pct(round(part['k'] / part['n'], 6))}（{part['k']}/{part['n']}）" if part["n"] else "—"


def summary_md(res: dict) -> str:
    meta = res["meta"]
    pri = "、".join(f"{m}（{s['k']}/{s['n']}）" for m, s in ((m, meta["priority_score"][m]) for m in meta["priority"]))
    lines = [
        f"{meta['split_name']} {meta['n']} 张（无效 {meta['n_invalid']}、有效 {meta['n_valid']}）。"
        f"原始回复 `{meta['raw']}`；优先顺序和阈值由 `{meta['calib_raw']}` 的校准集定。",
        "",
        f"- 类型并列时的优先顺序（校准集上人工判为有效、自己也说有的图里类型判对的张数）：{pri}",
        f"- 平均概率的阈值 t = {meta['threshold']:.4f}"
        f"（校准集上的平衡准确率 {pct(round(meta['threshold_calib_balanced'], 6))}）",
        f"- 三家并发调用：每张图取最慢的那家，时延 P50 {res['latency_max']['p50']} 秒、"
        f"P95 {res['latency_max']['p95']} 秒；每千张成本 {res['cost_per_1k_yuan']:.2f} 元（三家之和）",
        "",
        "| 预测 | Top-1（95% CI） | 无效拒识 | 漏报 | 有无判断平衡准确率 | 有效图类型判对 | 严重度 ±1 级（张数） |",
        "|---|---|---|---|---|---|---|",
    ]
    rows = [(m, r) for m, r in res["singles"].items()] + [(RULES[k], r) for k, r in res["rules"].items()]
    for name, r in rows:
        t, s = r["top1"], r["severity"]
        lines.append(
            f"| {name} | {pct(t['value'])}（{pct(t['ci'][0])}–{pct(t['ci'][1])}） | {frac(r['invalid_rejection'])} "
            f"| {frac(r['misses'])} | {pct(r['balanced'])} "
            f"| {r['valid_type_correct']['k']}/{r['valid_type_correct']['n']} "
            f"| {pct(s['within1'])}（{s['n']}） |"
        )
    lines += [
        "",
        f"{RULES[MAIN]}和单个模型逐张配对（差值 = 组合 − 单个模型）：",
        "",
        "| 单个模型 | 指标 | 单个模型 | 组合 | 差值（95% CI） | 只单个模型对 / 只组合对 | McNemar p |",
        "|---|---|---|---|---|---|---|",
    ]
    names = {
        "top1": "Top-1",
        "invalid_rejection": "无效拒识",
        "miss_rate": "漏报（越低越好）",
        "balanced": "平衡准确率",
    }
    for m, comp in res["paired"][MAIN].items():
        for i, (key, name) in enumerate(names.items()):
            p = comp[key]
            vb, vn, d, (lo, hi) = p["base"], p["new"], p["diff"], p["diff_ci"]
            if key == "miss_rate":  # 存的是“没漏报”的比例，换回漏报率
                vb, vn, d, lo, hi = 1 - vb, 1 - vn, 0.0 - d, 0.0 - hi, 0.0 - lo
            only = "—" if p["only_base"] is None else f"{p['only_base']} / {p['only_new']}"
            test = "—" if p["mcnemar_p"] is None else f"{p['mcnemar_p']:.4f}"
            lines.append(
                f"| {m if i == 0 else ''} | {name} | {pct(round(vb, 6))} | {pct(round(vn, 6))} "
                f"| {d * 100:+.1f} 个百分点（{lo * 100:+.1f}～{hi * 100:+.1f}） | {only} | {test} |"
            )
    return "\n".join(lines) + "\n"


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--raw", required=True, help="要组合的那次运行（raw-*.jsonl 所在目录）")
    ap.add_argument("--calib-raw", help="定优先顺序和阈值用的运行，默认同 --raw")
    ap.add_argument("--calibration", help="各家的校准表，默认取 --calib-raw 目录下的 calibration.json")
    ap.add_argument("--split", choices=("calib", "test"), required=True)
    ap.add_argument("--candidates", default=str(HERE / "exp1" / "candidates.csv"))
    ap.add_argument("--labels", default=str(HERE / "exp1" / "labels.jsonl"))
    ap.add_argument("--prices", default=str(HERE / "exp1" / "prices.json"))
    ap.add_argument("--md", help="结果表写到这个 Markdown 文件")
    ap.add_argument("--json", help="全部数字写到这个 JSON 文件")
    args = ap.parse_args()
    calib_raw = Path(args.calib_raw or args.raw)
    calibration = Path(args.calibration or calib_raw / "calibration.json")

    gt = latest(read_jsonl(Path(args.labels)))
    with open(args.candidates, encoding="utf-8") as f:
        all_items = [it for it in csv.DictReader(f) if it["id"] in gt]
    items = [it for it in all_items if it["split"] == args.split]
    calib_items = [it for it in all_items if it["split"] == "calib"]
    with open(args.prices, encoding="utf-8") as f:
        prices = json.load(f)["models"]
    with open(calibration, encoding="utf-8") as f:
        tables = json.load(f)["models"]
    runs, providers = load_runs(Path(args.raw))
    calib_runs, _ = load_runs(calib_raw)
    models = sorted(runs, key=lambda m: ORDER.index(providers[m]) if providers[m] in ORDER else len(ORDER))
    lacking = [m for m in models if m not in calib_runs or m not in tables]
    if len(models) != 3 or lacking:
        raise SystemExit(f"要三家都有原始回复、校准集运行和校准表：{models}，缺 {lacking}")
    missing = [(m, it["id"]) for m in models for it in items if it["id"] not in runs[m]]
    if missing:
        print(f"注意：有 {len(missing)} 个（模型, 图）没有结果，按“失败”不投票")

    priority, score = priority_order(calib_runs, models, calib_items, gt)
    calib_votes = [votes_for(calib_runs, models, tables, it["id"]) for it in calib_items]
    t, t_ba = pick_threshold(
        [mean_post(v) for v in calib_votes], np.array([gt[it["id"]]["valid"] for it in calib_items])
    )

    votes = [votes_for(runs, models, tables, it["id"]) for it in items]
    truth = [gt[it["id"]]["code"] for it in items]
    boot_idx = np.random.default_rng(SEED).integers(0, len(items), size=(BOOT, len(items)))
    single_preds = {m: [(v[i][1], v[i][2]) for v in votes] for i, m in enumerate(models)}
    rule_preds = {k: [combine(v, k, t, priority) for v in votes] for k in RULES}

    def rel(p: Path) -> str:
        return Path(os.path.relpath(p.resolve(), REPO)).as_posix()

    lat = np.array(
        [max(runs[m][it["id"]].get("latency_s") or 0.0 for m in models if it["id"] in runs[m]) for it in items], float
    )
    costs = [single(runs[m], items, gt, prices.get(m))["cost_per_1k_yuan"] for m in models]
    invalid = np.array([c == INVALID for c in truth])
    res = {
        "meta": {
            "split": args.split,
            "split_name": "校准集" if args.split == "calib" else "测试集",
            "n": len(items),
            "n_invalid": int(invalid.sum()),
            "n_valid": int((~invalid).sum()),
            "raw": rel(Path(args.raw)),
            "calib_raw": rel(calib_raw),
            "calibration": rel(calibration),
            "models": models,
            "priority": priority,
            "priority_score": score,
            "threshold": round(t, 6),
            "threshold_calib_balanced": round(t_ba, 6),
            "method": {"bootstrap": BOOT, "seed": SEED, "test": "精确 McNemar（双侧）"},
        },
        "singles": {m: metrics(p, items, gt, boot_idx) for m, p in single_preds.items()},
        "rules": {k: metrics(p, items, gt, boot_idx) for k, p in rule_preds.items()},
        "paired": {
            k: {m: compare([c for c, _ in single_preds[m]], [c for c, _ in p], truth) for m in models}
            for k, p in rule_preds.items()
        },
        "latency_max": {"p50": round(float(np.percentile(lat, 50)), 2), "p95": round(float(np.percentile(lat, 95)), 2)},
        "cost_per_1k_yuan": round(float(sum(c for c in costs if c is not None)), 3),
    }

    md = summary_md(res)
    print(md)
    if args.md:
        Path(args.md).parent.mkdir(parents=True, exist_ok=True)
        Path(args.md).write_text(md, encoding="utf-8", newline="\n")
    if args.json:
        Path(args.json).parent.mkdir(parents=True, exist_ok=True)
        with open(args.json, "w", encoding="utf-8", newline="\n") as f:
            json.dump(res, f, ensure_ascii=False, indent=2)
            f.write("\n")


if __name__ == "__main__":
    main()
