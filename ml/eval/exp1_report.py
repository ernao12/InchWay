"""实验一（规划 §6.1.5）：对照人工标签算三家模型的识别指标，拟合置信度校准，出结果表和图。

输入：
    ml/eval/exp1/candidates.csv    候选图和划分（calib 校准集 / test 测试集）
    ml/eval/exp1/labels.jsonl      人工标签（label_server.py 写的，同一张图以最后一次为准）
    ml/eval/exp1/relabels.jsonl    隔几天后对 50 张的重标（有就算标注自身一致性 Cohen's κ）
    ml/reports/exp1/raw-*.jsonl    exp1_run.py 记下的模型原始回复（--raw 可以给几个目录，合在一起算）
    ml/eval/exp1/prices.json       各模型单价，注明出处和核对日期
输出（--out，默认 ml/reports/exp1）：
    exp1-results.json      全部指标、分母和 95% 置信区间
    exp1-summary.md        结果表
    exp1-predictions.csv   每张图每个模型的预测，供误差分析
    exp1-confusion.png     测试集混淆矩阵（每个模型一张小图）
    exp1-reliability.png   测试集可靠性曲线，校准前后对比（每个模型一张小图）
    calibration.json       每个模型的保序回归表（自报概率 → 校准概率），给后端用

口径：
    - 预测类别：has_obstacle 为 false 记为“无效”，否则取 type_code；调用失败或解析不出 JSON 记为“失败”，算错。
    - AI 概率和线上一致（AiResultParser）：说有障碍取 confidence，说没有取 1 − confidence。
    - Top-1 准确率按 21 类（20 类 + 无效）算；宏平均 F1 只对测试集人工标签里出现过的类求平均。
    - 严重度 MAE 和 ±1 准确率只算人工判为有效、模型也说有障碍的图。
    - 无效照片拒识率 = 人工判为无效的图里模型说没有障碍的比例；漏报率 = 有效的图里模型说没有障碍的比例。
    - JSON 合规率按 S5 的严格检查（s5_probe.strict_problems，跑的时候已记下）；解析成功率按线上的宽松解析。
    - 校准：在校准集上拟合保序回归，在测试集上算 ECE（10 个等宽区间）；
      校准后的概率截到 [0.01, 0.99]（对数几率不能取 0 和 1）。
    - 给融合用的值（calibration.json 的 y、预测表的 prob_fuse）：融合引擎把 AI 项 logit a 当似然比用
      （a = 0.5 表示没有信息，类型先验另算）。保序回归给的是校准集上的后验，含校准集里有障碍的比例 π_c
      （由候选图怎么抽决定，不是线上的比例），所以减掉：a = σ(logit 后验 − logit π_c)，先验只算一次。
      ECE 和可靠性曲线仍按后验（prob_cal）算。
    - 置信区间：测试集按图有放回抽样 2000 次（三个模型用同一批抽样，可以直接比差值），取 2.5% 和 97.5% 分位。

在 test 环境运行（仓库根目录）：
    python -I -X utf8 ml/eval/exp1_report.py
还没有人工标签时可以加 --dry-run，用预标签代替人工标签，只为检查脚本；
输出写到 build/exp1-dry-run，图上标明，不能当结果。
"""

from __future__ import annotations

import argparse
import csv
import json
import os
from collections import Counter, defaultdict
from decimal import ROUND_HALF_UP, Decimal
from itertools import combinations
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
INVALID, FAIL, OTHER = "INVALID", "FAIL", "OTHER"
SHOW = {INVALID: "无效", FAIL: "失败", OTHER: "其他类"}
ECE_BINS = 10
CLIP = (0.01, 0.99)
BOOT = 2000
SEED = 20261212

# 配色取 dataviz 参考调色板：两条曲线用分类色第 1、2 槽，混淆矩阵用蓝色顺序色阶
SERIES = ("#257de0", "#f47230")
SEQUENTIAL = ("#ffffff", "#cce3fd", "#9dc8f7", "#6aabf1", "#338ced", "#2370cd", "#1757ac", "#0e3d7e")
TEXT, TEXT2, RULE = "#191919", "#666666", "#c9c9c9"


def read_jsonl(path: Path) -> list[dict]:
    if not path.exists():
        return []
    with open(path, encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]


def latest(records: list[dict]) -> dict[str, dict]:
    out: dict[str, dict] = {}
    for rec in records:
        out[rec["id"]] = rec
    return out


def load_runs(raw_dirs: Path | list[Path]) -> tuple[dict[str, dict[str, dict]], dict[str, str]]:
    """{模型: {图片编号: 行}}：同一张图取最后一次拿到回复的行，一次都没拿到就取最后一次失败的行。"""
    runs: dict[str, dict[str, dict]] = defaultdict(dict)
    providers: dict[str, str] = {}
    dirs = [raw_dirs] if isinstance(raw_dirs, Path) else raw_dirs
    for path in (p for d in dirs for p in sorted(d.glob("raw-*.jsonl"))):
        for row in read_jsonl(path):
            providers[row["model"]] = row["provider"]
            old = runs[row["model"]].get(row["id"])
            if old is None or "error" in old or "error" not in row:
                runs[row["model"]][row["id"]] = row
    return runs, providers


def predict(row: dict | None) -> tuple[str, int | None, float | None]:
    """(预测类别, 严重度, 有障碍的概率)。"""
    if row is None or "parsed" not in row:
        return FAIL, None, None
    p = row["parsed"]
    if not p["has_obstacle"]:
        return INVALID, None, 1.0 - p["confidence"]
    return p["type_code"], p["severity"], p["confidence"]


def ece(prob: np.ndarray, y: np.ndarray) -> float:
    idx = np.minimum((prob * ECE_BINS).astype(int), ECE_BINS - 1)
    total = 0.0
    for b in range(ECE_BINS):
        m = idx == b
        if m.any():
            total += m.mean() * abs(y[m].mean() - prob[m].mean())
    return float(total)


def reliability(prob: np.ndarray, y: np.ndarray) -> list[dict]:
    idx = np.minimum((prob * ECE_BINS).astype(int), ECE_BINS - 1)
    return [
        {
            "bin": b,
            "n": int((idx == b).sum()),
            "mean_prob": float(prob[idx == b].mean()),
            "frac_pos": float(y[idx == b].mean()),
        }
        for b in range(ECE_BINS)
        if (idx == b).any()
    ]


def ci(samples: np.ndarray) -> list[float]:
    return [round(float(np.percentile(samples, 2.5)), 6), round(float(np.percentile(samples, 97.5)), 6)]


def macro_f1(y_true: list[str], y_pred: list[str]) -> float:
    from sklearn.metrics import f1_score

    return float(f1_score(y_true, y_pred, labels=sorted(set(y_true)), average="macro", zero_division=0))


def per_class(y_true: list[str], y_pred: list[str]) -> dict[str, dict]:
    out = {}
    for c in sorted(set(y_true)):
        tp = sum(t == c and p == c for t, p in zip(y_true, y_pred, strict=True))
        n_pred = sum(p == c for p in y_pred)
        n_true = sum(t == c for t in y_true)
        prec = tp / n_pred if n_pred else 0.0
        rec = tp / n_true
        out[c] = {
            "n": n_true,
            "precision": round(prec, 6),
            "recall": round(rec, 6),
            "f1": round(2 * prec * rec / (prec + rec), 6) if prec + rec else 0.0,
        }
    return out


def kappa(path: Path, labels: dict[str, dict]) -> dict | None:
    """标注人自身一致性：重标和第一次标注比，类别（21 类）、是否有效、严重度（二次加权）。"""
    from sklearn.metrics import cohen_kappa_score

    again = latest(read_jsonl(path))
    ids = sorted(i for i in again if i in labels)
    if not ids:
        return None
    a, b = [labels[i] for i in ids], [again[i] for i in ids]
    both_valid = [(x["severity"], y["severity"]) for x, y in zip(a, b, strict=True) if x["valid"] and y["valid"]]

    def k(x: list, y: list, **kw) -> float | None:
        v = float(cohen_kappa_score(x, y, **kw)) if len(x) > 1 else float("nan")
        return None if np.isnan(v) else round(v, 6)  # 两次全是同一个值时 κ 没有定义

    return {
        "n": len(ids),
        "code": k([x["code"] for x in a], [y["code"] for y in b]),
        "valid": k([x["valid"] for x in a], [y["valid"] for y in b]),
        "severity_quadratic": k([s for s, _ in both_valid], [s for _, s in both_valid], weights="quadratic"),
        "code_agreement": round(sum(x["code"] == y["code"] for x, y in zip(a, b, strict=True)) / len(ids), 6),
    }


def evaluate(
    model: str, rows: dict[str, dict], items: list[dict], gt: dict[str, dict], price: dict | None, boot_idx: np.ndarray
) -> tuple[dict, list[dict], dict, np.ndarray]:
    from sklearn.isotonic import IsotonicRegression

    preds = {it["id"]: predict(rows.get(it["id"])) for it in items}
    ok = [r for r in (rows.get(it["id"]) for it in items) if r is not None and "content" in r]
    problems = Counter(p for r in ok for p in r.get("strict_problems", []))

    # 校准：校准集拟合，测试集评估
    def xy(split: str) -> tuple[np.ndarray, np.ndarray]:
        pairs = [(preds[it["id"]][2], gt[it["id"]]["valid"]) for it in items if it["split"] == split]
        pairs = [(p, v) for p, v in pairs if p is not None]
        return np.array([p for p, _ in pairs], float), np.array([v for _, v in pairs], float)

    x_cal, y_cal = xy("calib")
    iso = IsotonicRegression(y_min=0.0, y_max=1.0, increasing=True, out_of_bounds="clip").fit(x_cal, y_cal)
    base = float(np.mean(y_cal))
    prior_shift = float(np.log(base / (1 - base)))

    def to_fuse(q: float) -> float:
        q = float(np.clip(q, *CLIP))
        return float(np.clip(1 / (1 + np.exp(prior_shift - np.log(q / (1 - q)))), *CLIP))

    posterior = np.clip(iso.y_thresholds_, *CLIP)
    table = {
        "x": [round(float(v), 4) for v in iso.X_thresholds_],
        "y": [round(to_fuse(v), 4) for v in posterior],
        "y_posterior": [round(float(v), 4) for v in posterior],
        "base_rate": round(base, 4),
        "n_calib": len(x_cal),
    }

    def calibrate(p: float | None) -> float | None:
        return None if p is None else float(np.clip(iso.predict([p])[0], *CLIP))

    test = [it for it in items if it["split"] == "test"]
    y_true = [gt[it["id"]]["code"] for it in test]
    y_pred = [preds[it["id"]][0] for it in test]
    correct = np.array([t == p for t, p in zip(y_true, y_pred, strict=True)])
    cat = np.mean(
        [
            t[0] == p[0] if t not in (INVALID,) and p not in (INVALID, FAIL) else t == p
            for t, p in zip(y_true, y_pred, strict=True)
        ]
    )
    invalid = [p for t, p in zip(y_true, y_pred, strict=True) if t == INVALID]
    valid = [p for t, p in zip(y_true, y_pred, strict=True) if t != INVALID]
    sev = [
        (preds[it["id"]][1], gt[it["id"]]["severity"])
        for it in test
        if gt[it["id"]]["valid"] and preds[it["id"]][0] not in (INVALID, FAIL)
    ]
    sev_err = np.array([abs(p - g) for p, g in sev], float)

    probs = [(preds[it["id"]][2], gt[it["id"]]["valid"]) for it in test]
    has_p = np.array([p is not None for p, _ in probs])
    p_raw = np.array([p if p is not None else np.nan for p, _ in probs], float)
    y_bin = np.array([v for _, v in probs], float)
    p_cal = np.clip(iso.predict(np.nan_to_num(p_raw)), *CLIP)
    p_cal[~has_p] = np.nan

    # 自助抽样
    acc_boot = correct[boot_idx].mean(axis=1)
    f1_boot, ece_raw_boot, ece_cal_boot = [], [], []
    for row in boot_idx:
        f1_boot.append(macro_f1([y_true[i] for i in row], [y_pred[i] for i in row]))
        m = row[has_p[row]]
        ece_raw_boot.append(ece(p_raw[m], y_bin[m]))
        ece_cal_boot.append(ece(p_cal[m], y_bin[m]))

    e_raw, e_cal = ece(p_raw[has_p], y_bin[has_p]), ece(p_cal[has_p], y_bin[has_p])
    lat = np.array([r["latency_s"] for r in ok], float)
    tok_in = np.array([r.get("prompt_tokens") or 0 for r in ok], float)
    tok_out = np.array([r.get("completion_tokens") or 0 for r in ok], float)
    cost = None
    if price and len(ok):
        per_call = (tok_in * price["input"] + tok_out * price["output"]) / 1e6
        cost = {
            "per_1k_yuan": round(float(per_call.mean() * 1000), 3),
            "run_total_yuan": round(float(per_call.sum()), 3),
            "price": price,
        }

    res = {
        "model": model,
        "calls": {
            "images": len(items),
            "replied": len(ok),
            "failed": len(items) - len(ok),
            "parsed": sum(1 for r in ok if "parsed" in r),
            "strict_ok": sum(1 for r in ok if not r.get("strict_problems")),
            "retries_after_429": sum(max(0, (rows.get(it["id"]) or {}).get("attempts", 1) - 1) for it in items),
        },
        "json": {
            "strict_rate": round(sum(1 for r in ok if not r.get("strict_problems")) / len(items), 6),
            "parse_rate": round(sum(1 for r in ok if "parsed" in r) / len(items), 6),
            "problems": dict(problems.most_common()),
        },
        "latency_s": {
            "p50": round(float(np.percentile(lat, 50)), 2),
            "p95": round(float(np.percentile(lat, 95)), 2),
            "mean": round(float(lat.mean()), 2),
        }
        if len(lat)
        else None,
        "tokens": {"prompt_mean": round(float(tok_in.mean()), 1), "completion_mean": round(float(tok_out.mean()), 1)}
        if len(ok)
        else None,
        "cost": cost,
        "test": {
            "n": len(test),
            "top1": {"value": round(float(correct.mean()), 6), "ci": ci(acc_boot)},
            "macro_f1": {
                "value": round(macro_f1(y_true, y_pred), 6),
                "ci": ci(np.array(f1_boot)),
                "classes": sorted(set(y_true)),
            },
            "category_acc": round(float(cat), 6),
            "per_class": per_class(y_true, y_pred),
            "fail_rate": round(y_pred.count(FAIL) / len(test), 6),
            "invalid_rejection": {
                "value": round(invalid.count(INVALID) / len(invalid), 6) if invalid else None,
                "n": len(invalid),
            },
            "miss_rate": {"value": round(valid.count(INVALID) / len(valid), 6) if valid else None, "n": len(valid)},
            "severity": {
                "mae": round(float(sev_err.mean()), 6) if len(sev) else None,
                "within1": round(float((sev_err <= 1).mean()), 6) if len(sev) else None,
                "n": len(sev),
            },
            "calibration": {
                "n": int(has_p.sum()),
                "base_rate": round(float(y_bin[has_p].mean()), 6),
                "mean_prob_raw": round(float(p_raw[has_p].mean()), 6),
                "ece_raw": {"value": round(e_raw, 6), "ci": ci(np.array(ece_raw_boot))},
                "ece_cal": {"value": round(e_cal, 6), "ci": ci(np.array(ece_cal_boot))},
                "ece_reduction": round(1 - e_cal / e_raw, 6) if e_raw > 0 else None,
                "brier_raw": round(float(np.mean((p_raw[has_p] - y_bin[has_p]) ** 2)), 6),
                "brier_cal": round(float(np.mean((p_cal[has_p] - y_bin[has_p]) ** 2)), 6),
                "bins_raw": reliability(p_raw[has_p], y_bin[has_p]),
                "bins_cal": reliability(p_cal[has_p], y_bin[has_p]),
            },
        },
    }
    rows_out = []
    for it in items:
        code, severity, prob = preds[it["id"]]
        rows_out.append(
            {
                "id": it["id"],
                "split": it["split"],
                "model": model,
                "gt_code": gt[it["id"]]["code"],
                "gt_severity": gt[it["id"]]["severity"],
                "pred_code": code,
                "pred_severity": "" if severity is None else severity,
                "prob_raw": "" if prob is None else round(prob, 6),
                "prob_cal": "" if prob is None else round(calibrate(prob), 6),
                "prob_fuse": "" if prob is None else round(to_fuse(calibrate(prob)), 6),
                "correct": int(code == gt[it["id"]]["code"]),
            }
        )
    return res, rows_out, table, acc_boot


def setup_fonts() -> None:
    import matplotlib

    matplotlib.use("Agg")
    import matplotlib.pyplot as plt

    plt.rcParams.update(
        {
            "font.sans-serif": ["Microsoft YaHei", "SimHei", "Noto Sans CJK SC", "DejaVu Sans"],
            "axes.unicode_minus": False,
            "font.size": 8,
            "axes.edgecolor": RULE,
            "axes.labelcolor": TEXT2,
            "xtick.color": TEXT2,
            "ytick.color": TEXT2,
            "axes.titlesize": 9,
            "axes.titlecolor": TEXT,
        }
    )


def plot_reliability(results: list[dict], path: Path, stamp: str) -> None:
    import matplotlib.pyplot as plt

    fig, axes = plt.subplots(1, len(results), figsize=(2.4 * len(results), 2.9), sharey=True, squeeze=False)
    for ax, res in zip(axes[0], results, strict=True):
        cal = res["test"]["calibration"]
        ax.plot([0, 1], [0, 1], color=RULE, lw=1, ls=(0, (4, 3)), zorder=1)
        for key, color, marker, label in (
            ("bins_raw", SERIES[0], "o", "校准前"),
            ("bins_cal", SERIES[1], "s", "校准后"),
        ):
            b = cal[key]
            ax.plot(
                [x["mean_prob"] for x in b],
                [x["frac_pos"] for x in b],
                color=color,
                lw=1.5,
                marker=marker,
                ms=5,
                mec="white",
                mew=1,
                label=label,
                zorder=2,
            )
        ax.text(
            0.04,
            0.96,
            f"ECE {cal['ece_raw']['value']:.3f} → {cal['ece_cal']['value']:.3f}\n测试集 {cal['n']} 张",
            transform=ax.transAxes,
            va="top",
            ha="left",
            color=TEXT,
            fontsize=7.5,
        )
        ax.set_title(res["model"])
        ax.set_xlim(0, 1)
        ax.set_ylim(0, 1.02)
        ax.set_xticks([0, 0.5, 1])
        ax.set_yticks([0, 0.5, 1])
        ax.set_aspect("equal")
        ax.grid(color="#eeeeee", lw=0.6)
        ax.set_axisbelow(True)
        ax.set_xlabel("模型给的有障碍概率")
    axes[0][0].set_ylabel("人工判为有障碍的比例")
    handles, labels = axes[0][0].get_legend_handles_labels()
    fig.legend(handles, labels, loc="upper center", ncol=2, frameon=False, bbox_to_anchor=(0.5, 1.0))
    fig.tight_layout(rect=(0, 0, 1, 0.92))
    if stamp:
        fig.text(0.5, -0.03, stamp, ha="center", va="top", fontsize=7.5, color=TEXT2)
    fig.savefig(path, dpi=200, bbox_inches="tight")
    plt.close(fig)


def plot_confusion(results: list[dict], preds: list[dict], classes: list[str], path: Path, stamp: str) -> None:
    import matplotlib.pyplot as plt
    from matplotlib.colors import LinearSegmentedColormap

    cmap = LinearSegmentedColormap.from_list("seq", SEQUENTIAL)
    test = [p for p in preds if p["split"] == "test"]
    extra = [OTHER] if any(p["pred_code"] not in classes and p["pred_code"] != FAIL for p in test) else []
    extra += [FAIL] if any(p["pred_code"] == FAIL for p in test) else []
    cols = classes + extra
    fig, axes = plt.subplots(1, len(results), figsize=(2.55 * len(results) + 0.5, 3.1), squeeze=False)
    for ax, res in zip(axes[0], results, strict=True):
        m = np.zeros((len(classes), len(cols)), int)
        for p in test:
            if p["model"] != res["model"]:
                continue
            c = p["pred_code"] if p["pred_code"] in cols else OTHER
            m[classes.index(p["gt_code"]), cols.index(c)] += 1
        share = m / np.maximum(m.sum(axis=1, keepdims=True), 1)
        im = ax.imshow(share, cmap=cmap, vmin=0, vmax=1, aspect="auto")
        for i in range(m.shape[0]):
            for j in range(m.shape[1]):
                if m[i, j]:
                    ax.text(
                        j,
                        i,
                        str(m[i, j]),
                        ha="center",
                        va="center",
                        fontsize=6.5,
                        color="white" if share[i, j] > 0.55 else TEXT,
                    )
        ax.set_xticks(
            range(len(cols)),
            [SHOW.get(c, c) for c in cols],
            rotation=45,
            ha="right",
            rotation_mode="anchor",
            fontsize=6.5,
        )
        ax.set_yticks(range(len(classes)), [SHOW.get(c, c) for c in classes], fontsize=6.5)
        ax.set_xticks(np.arange(len(cols) + 1) - 0.5, minor=True)
        ax.set_yticks(np.arange(len(classes) + 1) - 0.5, minor=True)
        ax.grid(which="minor", color="white", lw=1.2)
        ax.tick_params(which="minor", length=0)
        ax.tick_params(length=0)
        for s in ax.spines.values():
            s.set_visible(False)
        ax.set_title(f"{res['model']}\nTop-1 {res['test']['top1']['value']:.1%}", fontsize=8)
        ax.set_xlabel("模型预测")
    axes[0][0].set_ylabel("人工标签")
    bar = fig.colorbar(im, ax=axes[0].tolist(), fraction=0.025, pad=0.02)
    bar.set_label("占该行（人工标签）的比例", color=TEXT2)
    bar.outline.set_visible(False)
    if stamp:
        fig.text(0.5, -0.06, stamp, ha="center", va="top", fontsize=7.5, color=TEXT2)
    fig.savefig(path, dpi=200, bbox_inches="tight")
    plt.close(fig)


def pct(v: float | None) -> str:
    # 比例存 6 位小数：只存 4 位时 72/148 = 0.486486 先舍成 0.4865，再舍到 0.1% 就成了 48.7%（应为 48.6%）。
    # 用二进制浮点格式化又会把 0.8235 显示成 82.3%：按十进制四舍五入
    if v is None:
        return "—"
    return f"{(Decimal(str(v)) * 100).quantize(Decimal('0.1'), rounding=ROUND_HALF_UP)}%"


def summary_md(results: list[dict], meta: dict) -> str:
    def spread(part: dict) -> str:
        return "、".join(f"{SHOW.get(c, c)} {n}" for c, n in part["classes"].items())

    lines = [
        f"测试集 {meta['test']['n']} 张（{spread(meta['test'])}），",
        f"校准集 {meta['calib']['n']} 张（{spread(meta['calib'])}）。",
        "",
        "| 模型 | Top-1（95% CI） | 宏平均 F1（95% CI） | 大类准确率 | 严重度 MAE / ±1 级 | 无效拒识 | 漏报 "
        "| 严格 JSON 合规 | 延迟 P50 / P95 | 每千张成本 | ECE 校准前 → 后 |",
        "|---|---|---|---|---|---|---|---|---|---|---|",
    ]
    for r in results:
        t, c = r["test"], r["test"]["calibration"]
        lat = r["latency_s"] or {}
        cost = f"{r['cost']['per_1k_yuan']:.2f} 元" if r["cost"] else "—"
        sev = t["severity"]
        mae = "—" if sev["mae"] is None else f"{sev['mae']:.2f}"
        lines.append(
            f"| {r['model']} | {pct(t['top1']['value'])}（{pct(t['top1']['ci'][0])}–{pct(t['top1']['ci'][1])}） "
            f"| {t['macro_f1']['value']:.3f}（{t['macro_f1']['ci'][0]:.3f}–{t['macro_f1']['ci'][1]:.3f}） "
            f"| {pct(t['category_acc'])} "
            f"| {mae} / {pct(sev['within1'])}（{sev['n']} 张） "
            f"| {pct(t['invalid_rejection']['value'])} | {pct(t['miss_rate']['value'])} "
            f"| {pct(r['json']['strict_rate'])} "
            f"| {lat.get('p50', '—')} / {lat.get('p95', '—')} 秒 | {cost} "
            f"| {c['ece_raw']['value']:.3f} → {c['ece_cal']['value']:.3f}（降 {pct(c['ece_reduction'])}） |"
        )
    return "\n".join(lines) + "\n"


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--candidates", default=str(HERE / "exp1" / "candidates.csv"))
    ap.add_argument("--labels", default=str(HERE / "exp1" / "labels.jsonl"))
    ap.add_argument("--relabels", default=str(HERE / "exp1" / "relabels.jsonl"))
    ap.add_argument("--raw", nargs="+", default=[str(REPO / "ml" / "reports" / "exp1")], help="可以给几个目录")
    ap.add_argument("--prices", default=str(HERE / "exp1" / "prices.json"))
    ap.add_argument("--out", default=None, help="默认 ml/reports/exp1；--dry-run 时默认 build/exp1-dry-run")
    ap.add_argument("--dry-run", action="store_true", help="用预标签代替人工标签，只为检查脚本")
    args = ap.parse_args()

    with open(args.candidates, encoding="utf-8") as f:
        items = list(csv.DictReader(f))
    if args.dry_run:
        gt = {
            it["id"]: {
                "code": it["suggest_code"],
                "severity": int(it["suggest_severity"]),
                "valid": it["suggest_code"] != INVALID,
            }
            for it in items
        }
        stamp = "预标签试运行：用 WOTR 预标签代替人工标签，只为检查脚本，不是实验结果"
        out = Path(args.out or REPO / "build" / "exp1-dry-run")
    else:
        gt = latest(read_jsonl(Path(args.labels)))
        stamp = ""
        out = Path(args.out or args.raw[0])
    unlabeled = [it["id"] for it in items if it["id"] not in gt]
    items = [it for it in items if it["id"] in gt]
    if not items:
        raise SystemExit("还没有人工标签：先在标注网页里标完（或加 --dry-run 检查脚本）")
    if unlabeled:
        print(f"注意：{len(unlabeled)} 张还没标，不计入指标")

    runs, providers = load_runs([Path(d) for d in args.raw])
    if not runs:
        raise SystemExit(f"{args.raw} 里没有 raw-*.jsonl：先跑 exp1_run.py")
    with open(args.prices, encoding="utf-8") as f:
        prices = json.load(f)["models"]
    out.mkdir(parents=True, exist_ok=True)

    with open(REPO / "data" / "taxonomy" / "obstacle-types.json", encoding="utf-8") as f:
        order = {t["code"]: i for i, t in enumerate(json.load(f)["types"])}
    order[INVALID] = len(order)
    test = [it for it in items if it["split"] == "test"]
    classes = sorted({gt[it["id"]]["code"] for it in test}, key=lambda c: order.get(c, 99))
    rng = np.random.default_rng(SEED)
    boot_idx = rng.integers(0, len(test), size=(BOOT, len(test)))

    results, preds, tables, accs = [], [], {}, {}
    for model in sorted(
        runs,
        key=lambda m: ["qwen", "glm", "doubao"].index(providers[m]) if providers[m] in ("qwen", "glm", "doubao") else 9,
    ):
        res, rows, table, acc_boot = evaluate(model, runs[model], items, gt, prices.get(model), boot_idx)
        res["provider"] = providers[model]
        results.append(res)
        preds += rows
        tables[model] = table
        accs[model] = acc_boot

    def composition(split: str) -> dict:
        part = [it for it in items if it["split"] == split]
        return {"n": len(part), "classes": dict(Counter(gt[it["id"]]["code"] for it in part).most_common())}

    meta = {
        "dry_run": args.dry_run,
        "unlabeled": len(unlabeled),
        "calib": composition("calib"),
        "test": composition("test"),
        "prelabel_kept": None
        if args.dry_run
        else round(sum(gt[it["id"]]["code"] == it["suggest_code"] for it in items) / len(items), 6),
        "kappa": None if args.dry_run else kappa(Path(args.relabels), gt),
        "accuracy_diff": {
            f"{a} − {b}": {"value": round(float(accs[a].mean() - accs[b].mean()), 6), "ci": ci(accs[a] - accs[b])}
            for a, b in combinations(accs, 2)
        },
        "method": {"ece_bins": ECE_BINS, "clip": CLIP, "bootstrap": BOOT, "seed": SEED},
    }
    with open(out / "exp1-results.json", "w", encoding="utf-8", newline="\n") as f:
        json.dump({"meta": meta, "models": results}, f, ensure_ascii=False, indent=2)
        f.write("\n")
    with open(out / "calibration.json", "w", encoding="utf-8", newline="\n") as f:
        json.dump(
            {
                "method": "保序回归（校准集拟合），表外的值取两端，表内线性插值；y 是给融合用的值："
                "去掉校准集里有障碍的比例 base_rate 后的校准概率，a = σ(logit y_posterior − logit base_rate)",
                "clip": CLIP,
                "models": tables,
            },
            f,
            ensure_ascii=False,
            indent=2,
        )
        f.write("\n")
    with open(out / "exp1-predictions.csv", "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(preds[0]), lineterminator="\n")
        w.writeheader()
        w.writerows(preds)
    md = summary_md(results, meta)
    with open(out / "exp1-summary.md", "w", encoding="utf-8", newline="\n") as f:
        f.write((f"> {stamp}\n\n" if stamp else "") + md)

    setup_fonts()
    plot_reliability(results, out / "exp1-reliability.png", stamp)
    plot_confusion(results, preds, classes, out / "exp1-confusion.png", stamp)
    print(md)
    print("输出：", os.path.relpath(out, REPO))


if __name__ == "__main__":
    main()
