"""实验二（规划 §6.2.9）：生成世界 → FusionSim.java 回放 → 算指标、出图。

场景：恶意用户占比 0%、10%、20%、30%、40% 各 3 个随机种子；另加女巫攻击（不含恶意用户，每天 3 次）。
方法：本文方法（FULL）、三个基线（B1 计数阈值、B2 多数投票、B3 只看 AI）、五个消融（去掉衰减 / 信誉 / AI 校准 /
多样性折扣 / 迟滞阈值）、半衰期设错（×0.5、×2）。

指标（只算预热期之后的 7 天）：
    - 时间平均 Precision、Recall、F1：按时长积分，P = 生效且真有障碍的时长 / 生效总时长，R = 同上 / 真有障碍的总时长。
    - 发现：障碍出现后第一次“生效”的时延（中位数）和发现率；出现时这个路段已经在生效的（之前的误报或幽灵）
      不算发现，单独计数。
    - 幽灵残留：障碍消失时仍在生效的，再过多久才不生效（中位数，换算成该类型的半衰期个数）。
    - 误报：和任何真实障碍都不重叠的生效区间，每天几次。
KPI（规划 §1.8）：20% 恶意用户时 F1 比最佳基线高 ≥ 10 个百分点；临时障碍幽灵残留中位时长 ≤ 3 个半衰期。

在 test 环境运行（仓库根目录；要有 Java 17 和 fusion-core 的 jar：
cd backend && ./mvnw -q -pl fusion-core package -DskipTests）：
    python -I -X utf8 ml/sim/exp2_report.py --model qwen3.5-flash
AI 概率取实验一测试集上这个模型的预测；实验一还没有人工标签时用 --dry-run（取预标签试运行的预测），
输出写到 build/exp2-dry-run，图上标明，不能当结果。
"""

from __future__ import annotations

import argparse
import json
import os
import statistics
import subprocess
import sys
from collections import defaultdict
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
JAR = REPO / "backend" / "fusion-core" / "target" / "fusion-core-0.1.0-SNAPSHOT.jar"
SEEDS = (1, 2, 3)
MALICIOUS = (0.0, 0.1, 0.2, 0.3, 0.4)
DEFAULT_M = 0.2
SYBIL_PER_DAY = 3.0
HALF_LIFE_H = {"A01": 2.0, "D01": 24.0}
COMPARE = ("FULL", "B1", "B2", "B3")
ABLATIONS = ("NO_DECAY", "NO_REP", "NO_CAL", "NO_DIV", "NO_HYST", "HL_X0.5", "HL_X2")
NAMES = {
    "FULL": "本文方法",
    "B1": "B1 计数阈值",
    "B2": "B2 多数投票",
    "B3": "B3 只看 AI",
    "NO_DECAY": "去掉时效衰减",
    "NO_REP": "去掉上报者信誉",
    "NO_CAL": "去掉 AI 校准",
    "NO_DIV": "去掉多样性折扣",
    "NO_HYST": "去掉迟滞阈值",
    "HL_X0.5": "半衰期设成一半",
    "HL_X2": "半衰期设成两倍",
}
# 分类色取 dataviz 参考调色板的前 4 槽（固定按方法分配，不按排名）
COLORS = {"FULL": "#257de0", "B1": "#f47230", "B2": "#00b894", "B3": "#f2a600"}
NEUTRAL, TEXT, TEXT2, RULE = "#9c9c9c", "#191919", "#666666", "#c9c9c9"


def read_world(path: Path) -> tuple[dict, dict[int, list[tuple[str, float, float]]]]:
    truth: dict[int, list[tuple[str, float, float]]] = defaultdict(list)
    with open(path, encoding="utf-8") as f:
        header = dict(kv.split("=", 1) for kv in f.readline()[1:].split())
        for line in f:
            if line.startswith("O\t"):
                _, site, kind, start, end = line.rstrip("\n").split("\t")
                truth[int(site)].append((kind, float(start), float(end)))
    return header, truth


def read_out(path: Path) -> tuple[dict[str, dict[int, list[tuple[float, bool]]]], dict[str, str]]:
    toggles: dict[str, dict[int, list[tuple[float, bool]]]] = defaultdict(lambda: defaultdict(list))
    stats = {}
    with open(path, encoding="utf-8") as f:
        f.readline()
        for line in f:
            parts = line.rstrip("\n").split("\t")
            if parts[0] == "#stats":
                stats[parts[1]] = parts[2]
            else:
                toggles[parts[0]][int(parts[1])].append((float(parts[2]), parts[3] == "1"))
    return toggles, stats


def to_intervals(changes: list[tuple[float, bool]], lo: float, hi: float) -> list[tuple[float, float]]:
    out, start = [], None
    for t, on in changes:
        if on and start is None:
            start = t
        elif not on and start is not None:
            out.append((start, t))
            start = None
    if start is not None:
        out.append((start, hi))
    return [(max(a, lo), min(b, hi)) for a, b in out if b > lo and a < hi]


def overlap(xs: list[tuple[float, float]], ys: list[tuple[float, float]]) -> float:
    return sum(max(0.0, min(b, d) - max(a, c)) for a, b in xs for c, d in ys)


def metrics(header: dict, truth: dict, toggles: dict[int, list]) -> dict:
    lo, hi = float(header["warmup_days"]) * 86400, float(header["days"]) * 86400
    days = (hi - lo) / 86400
    tp = active_len = truth_len = 0.0
    latencies: dict[str, list[float]] = defaultdict(list)
    found: dict[str, int] = defaultdict(int)
    total: dict[str, int] = defaultdict(int)
    pre_active = 0
    ghosts, cleared = [], 0
    false_on = 0
    for site in range(int(header["sites"])):
        act = to_intervals(toggles.get(site, []), 0, hi)
        act_eval = [(max(a, lo), b) for a, b in act if b > lo]
        tru = [(max(s, lo), min(e, hi)) for _, s, e in truth.get(site, []) if e > lo and s < hi]
        tp += overlap(act_eval, tru)
        active_len += sum(b - a for a, b in act_eval)
        truth_len += sum(b - a for a, b in tru)
        false_on += sum(1 for iv in act_eval if overlap([iv], [(s, e) for _, s, e in truth.get(site, [])]) == 0)
        for kind, s, e in truth.get(site, []):
            if lo <= s < hi:
                if any(a <= s < b for a, b in act):
                    pre_active += 1
                else:
                    total[kind] += 1
                    first = next((a for a, b in act if s < a < min(e, hi)), None)
                    if first is not None:
                        found[kind] += 1
                        latencies[kind].append((first - s) / 3600)
            if kind in HALF_LIFE_H and lo <= e < hi:
                cleared += 1
                live = next(((a, b) for a, b in act if a <= e < b), None)
                if live is not None:
                    ghosts.append((kind, (live[1] - e) / 3600))
    prec = tp / active_len if active_len else 0.0
    rec = tp / truth_len if truth_len else 0.0
    all_lat = [x for v in latencies.values() for x in v]
    return {
        "precision": prec,
        "recall": rec,
        "f1": 2 * prec * rec / (prec + rec) if prec + rec else 0.0,
        "found_rate": sum(found.values()) / sum(total.values()) if total else None,
        "found_rate_A01": found["A01"] / total["A01"] if total["A01"] else None,
        "found_rate_D01": found["D01"] / total["D01"] if total["D01"] else None,
        "pre_active": pre_active,
        "latency_h": statistics.median(all_lat) if all_lat else None,
        "latency_h_by_type": {k: statistics.median(v) for k, v in latencies.items()},
        "ghost_share": len(ghosts) / cleared if cleared else None,
        "ghost_h": statistics.median([g for _, g in ghosts]) if ghosts else 0.0,
        "ghost_half_lives": statistics.median([g / HALF_LIFE_H[k] for k, g in ghosts]) if ghosts else 0.0,
        "false_per_day": false_on / days,
    }


def run_world(out_dir: Path, seed: int, m: float, sybil: float, ai: Path, model: str) -> dict[str, dict]:
    tag = f"s{seed}-m{round(m * 100):02d}" + (f"-sybil{sybil:g}" if sybil else "")
    world, out = out_dir / f"world-{tag}.tsv", out_dir / f"out-{tag}.tsv"
    py = [sys.executable, "-I", "-X", "utf8", str(HERE / "gen_world.py")]
    subprocess.run(
        py
        + [
            "--seed",
            str(seed),
            "--malicious",
            str(m),
            "--sybil-per-day",
            str(sybil),
            "--ai",
            str(ai),
            "--model",
            model,
            "--out",
            str(world),
        ],
        check=True,
        stdout=subprocess.DEVNULL,
    )
    methods = COMPARE + (() if sybil else ABLATIONS)
    subprocess.run(
        ["java", "-cp", str(JAR), str(HERE / "FusionSim.java"), str(world), str(out), ",".join(methods)], check=True
    )
    header, truth = read_world(world)
    toggles, stats = read_out(out)
    # 从没生效过的方法在回放记录里没有行，也要算（召回为 0），不能漏掉
    res = {name: {**metrics(header, truth, toggles[name]), "stats": stats.get(name)} for name in methods}
    for p in (world, out):
        p.unlink()  # 世界和回放记录可以由种子重新生成，不留
    return res


def agg(runs: list[dict], key: str) -> dict:
    vals = [r[key] for r in runs if r[key] is not None]
    if not vals:
        return {"mean": None}
    return {
        "mean": round(float(np.mean(vals)), 4),
        "sd": round(float(np.std(vals, ddof=1)), 4) if len(vals) > 1 else 0.0,
        "min": round(min(vals), 4),
        "max": round(max(vals), 4),
    }


def setup_plot():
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
            "axes.spines.top": False,
            "axes.spines.right": False,
        }
    )
    return plt


def stamp_fig(fig, stamp: str) -> None:
    if stamp:
        fig.text(0.5, -0.04, stamp, ha="center", va="top", fontsize=7.5, color=TEXT2)


def plot_methods(summary: dict, path: Path, stamp: str) -> None:
    plt = setup_plot()
    panels = (
        ("f1", "时间平均 F1", "{:.2f}"),
        ("latency_h", "发现时延中位数（小时）", "{:.1f}"),
        ("ghost_h", "幽灵残留中位数（小时）", "{:.1f}"),
    )
    fig, axes = plt.subplots(1, 3, figsize=(7.2, 2.6))
    for ax, (key, title, fmt) in zip(axes, panels, strict=True):
        means = [summary[n][key]["mean"] or 0 for n in COMPARE]
        lo = [m - (summary[n][key].get("min") or 0) for n, m in zip(COMPARE, means, strict=True)]
        hi = [(summary[n][key].get("max") or 0) - m for n, m in zip(COMPARE, means, strict=True)]
        x = np.arange(len(COMPARE))
        ax.bar(x, means, width=0.62, color=[COLORS[n] for n in COMPARE], edgecolor="white", linewidth=1)
        ax.errorbar(x, means, yerr=[lo, hi], fmt="none", ecolor=TEXT2, elinewidth=0.8, capsize=2)
        for xi, v, h in zip(x, means, hi, strict=True):
            ax.text(xi, v + h + max(means) * 0.02, fmt.format(v), ha="center", va="bottom", fontsize=7, color=TEXT)
        ax.set_xticks(x, [NAMES[n].split(" ")[0] if n != "FULL" else "本文" for n in COMPARE])
        ax.set_title(title)
        ax.set_ylim(0, max(m + h for m, h in zip(means, hi, strict=True)) * 1.18 or 1)
        ax.grid(axis="y", color="#eeeeee", lw=0.6)
        ax.set_axisbelow(True)
    fig.tight_layout()
    stamp_fig(fig, stamp)
    fig.savefig(path, dpi=200, bbox_inches="tight")
    plt.close(fig)


def plot_malicious(by_m: dict, path: Path, stamp: str) -> None:
    plt = setup_plot()
    fig, ax = plt.subplots(figsize=(4.6, 2.9))
    xs = [round(m * 100) for m in MALICIOUS]
    ends = {}
    for n in COMPARE:
        ys = [by_m[m][n]["f1"]["mean"] for m in MALICIOUS]
        lo = [by_m[m][n]["f1"]["min"] for m in MALICIOUS]
        hi = [by_m[m][n]["f1"]["max"] for m in MALICIOUS]
        ax.fill_between(xs, lo, hi, color=COLORS[n], alpha=0.12, lw=0)
        ax.plot(xs, ys, color=COLORS[n], lw=1.8, marker="o", ms=4.5, mec="white", mew=0.8, label=NAMES[n])
        ends[n] = ys[-1]
    # 线尾标注：末端的值挨得太近时（如 B1、B2 在 40% 处只差 0.005）向上下两边对称错开，免得字叠在一起
    order = sorted(ends, key=ends.get)
    pos = [ends[n] for n in order]
    gap = 0.055
    for _ in range(50):
        for i in range(1, len(pos)):
            short = gap - (pos[i] - pos[i - 1])
            if short > 0:
                pos[i - 1] -= short / 2
                pos[i] += short / 2
    for n, y in zip(order, pos, strict=True):
        ax.text(xs[-1] + 1.2, y, NAMES[n], va="center", fontsize=7, color=TEXT)
    ax.set_xlim(-2, xs[-1] + 16)
    ax.set_ylim(0, 1)
    ax.set_xticks(xs, [f"{x}%" for x in xs])
    ax.set_xlabel("恶意用户占比")
    ax.set_ylabel("时间平均 F1")
    ax.grid(color="#eeeeee", lw=0.6)
    ax.set_axisbelow(True)
    ax.legend(loc="lower left", frameon=False, fontsize=7)
    fig.tight_layout()
    stamp_fig(fig, stamp)
    fig.savefig(path, dpi=200, bbox_inches="tight")
    plt.close(fig)


def plot_ablation(summary: dict, path: Path, stamp: str) -> None:
    plt = setup_plot()
    names = ("FULL",) + ABLATIONS
    vals = [summary[n]["f1"]["mean"] for n in names]
    fig, ax = plt.subplots(figsize=(4.6, 2.9))
    y = np.arange(len(names))[::-1]
    ax.barh(y, vals, height=0.6, color=[COLORS["FULL"] if n == "FULL" else NEUTRAL for n in names], edgecolor="white")
    for yi, v in zip(y, vals, strict=True):
        ax.text(
            v + 0.01,
            yi,
            f"{v:.3f}",
            va="center",
            fontsize=7,
            color=TEXT,
            zorder=3,
            bbox={"facecolor": "white", "edgecolor": "none", "pad": 0.6},
        )
    ax.axvline(vals[0], color=COLORS["FULL"], lw=0.8, ls=(0, (3, 2)), zorder=1)
    ax.set_yticks(y, [NAMES[n] for n in names])
    ax.set_xlim(0, 1)
    ax.set_xlabel(f"时间平均 F1（恶意用户 {round(DEFAULT_M * 100)}%，3 个种子平均）")
    ax.grid(axis="x", color="#eeeeee", lw=0.6)
    ax.set_axisbelow(True)
    fig.tight_layout()
    stamp_fig(fig, stamp)
    fig.savefig(path, dpi=200, bbox_inches="tight")
    plt.close(fig)


def fmt(a: dict, pct: bool = False, digits: int = 3) -> str:
    if a.get("mean") is None:
        return "—"
    if pct:
        return f"{a['mean']:.1%}"
    return f"{a['mean']:.{digits}f} ± {a['sd']:.{digits}f}"


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--model", default="qwen3.5-flash", help="AI 概率取实验一里哪个模型的预测")
    ap.add_argument("--ai", default=None, help="默认 ml/reports/exp1/exp1-predictions.csv")
    ap.add_argument("--out", default=None, help="默认 ml/reports/exp2；--dry-run 时 build/exp2-dry-run")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()
    if not JAR.exists():
        raise SystemExit(
            f"没有 {JAR.relative_to(REPO)}：先 cd backend && ./mvnw -q -pl fusion-core package -DskipTests"
        )
    if args.dry_run:
        ai = Path(args.ai or REPO / "build" / "exp1-dry-run" / "exp1-predictions.csv")
        out = Path(args.out or REPO / "build" / "exp2-dry-run")
        stamp = "试运行：AI 概率取自实验一的预标签试运行，不是实验结果"
    else:
        ai = Path(args.ai or REPO / "ml" / "reports" / "exp1" / "exp1-predictions.csv")
        out = Path(args.out or REPO / "ml" / "reports" / "exp2")
        stamp = ""
    work = REPO / "build" / "exp2-work"
    work.mkdir(parents=True, exist_ok=True)
    out.mkdir(parents=True, exist_ok=True)

    runs: dict[float, list[dict]] = {}
    for m in MALICIOUS:
        runs[m] = [run_world(work, s, m, 0.0, ai, args.model) for s in SEEDS]
        print(f"恶意 {m:.0%}：" + "，".join(f"{n} F1={np.mean([r[n]['f1'] for r in runs[m]]):.3f}" for n in COMPARE))
    sybil = [run_world(work, s, 0.0, SYBIL_PER_DAY, ai, args.model) for s in SEEDS]

    keys = (
        "precision",
        "recall",
        "f1",
        "found_rate",
        "found_rate_A01",
        "found_rate_D01",
        "pre_active",
        "latency_h",
        "ghost_share",
        "ghost_h",
        "ghost_half_lives",
        "false_per_day",
    )

    def summarize(rs: list[dict]) -> dict:
        return {n: {k: agg([r[n] for r in rs], k) for k in keys} for n in rs[0]}

    by_m = {m: summarize(rs) for m, rs in runs.items()}
    main_s = by_m[DEFAULT_M]
    sybil_s = summarize(sybil)
    best_base = max(("B1", "B2", "B3"), key=lambda n: main_s[n]["f1"]["mean"])
    gain_pp = (main_s["FULL"]["f1"]["mean"] - main_s[best_base]["f1"]["mean"]) * 100
    ghost_hl = main_s["FULL"]["ghost_half_lives"]["mean"]
    kpi = {
        "f1_gain_pp_vs_best_baseline": round(gain_pp, 1),
        "best_baseline": best_base,
        "f1_gain_pass": gain_pp >= 10,
        "ghost_median_half_lives": ghost_hl,
        "ghost_pass": ghost_hl is not None and ghost_hl <= 3,
    }
    result = {
        "dry_run": args.dry_run,
        "ai_model": args.model,
        "ai_source": os.path.relpath(ai, REPO),
        "seeds": SEEDS,
        "malicious": MALICIOUS,
        "default_malicious": DEFAULT_M,
        "kpi": kpi,
        "by_malicious": {f"{m:.1f}": s for m, s in by_m.items()},
        "sybil": {"per_day": SYBIL_PER_DAY, "results": sybil_s},
        "stats_example": {n: runs[DEFAULT_M][0][n]["stats"] for n in runs[DEFAULT_M][0]},
    }
    with open(out / "exp2-results.json", "w", encoding="utf-8", newline="\n") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
        f.write("\n")

    lines = [
        f"> {stamp}\n" if stamp else "",
        f"AI 概率：实验一 `{args.model}` 测试集预测（{os.path.relpath(ai, REPO)}）；"
        f"3 个随机种子，均值 ± 标准差；只算预热期后的 7 天。\n",
        f"恶意用户 {DEFAULT_M:.0%}：\n",
        "| 方法 | Precision | Recall | F1 | 发现率（A01 / D01） | 发现时延中位（小时） | 有幽灵残留的比例 "
        "| 幽灵残留中位（小时） | 残留（半衰期个数） | 误报生效（次/天） |",
        "|---|---|---|---|---|---|---|---|---|---|",
    ]
    for n in COMPARE + ABLATIONS:
        s = main_s[n]
        found = f"{fmt(s['found_rate_A01'], pct=True)} / {fmt(s['found_rate_D01'], pct=True)}"
        lines.append(
            f"| {NAMES[n]} | {fmt(s['precision'])} | {fmt(s['recall'])} | {fmt(s['f1'])} "
            f"| {found} | {fmt(s['latency_h'], digits=2)} | {fmt(s['ghost_share'], pct=True)} "
            f"| {fmt(s['ghost_h'], digits=2)} | {fmt(s['ghost_half_lives'], digits=2)} "
            f"| {fmt(s['false_per_day'], digits=1)} |"
        )
    lines += [
        "",
        "F1 随恶意用户占比：",
        "",
        "| 方法 | " + " | ".join(f"{m:.0%}" for m in MALICIOUS) + " |",
        "|---|" + "---|" * len(MALICIOUS),
    ]
    for n in COMPARE:
        lines.append(f"| {NAMES[n]} | " + " | ".join(fmt(by_m[m][n]["f1"]) for m in MALICIOUS) + " |")
    lines += [
        "",
        f"女巫攻击（不含恶意用户，每天 {SYBIL_PER_DAY:g} 次，每次 8 个新账号）：",
        "",
        "| 方法 | Precision | F1 | 误报生效（次/天） |",
        "|---|---|---|---|",
    ]
    for n in COMPARE:
        s = sybil_s[n]
        lines.append(f"| {NAMES[n]} | {fmt(s['precision'])} | {fmt(s['f1'])} | {fmt(s['false_per_day'], digits=1)} |")
    lines += [
        "",
        f"KPI：F1 比最佳基线（{NAMES[best_base]}）高 {gain_pp:.1f} 个百分点（目标 ≥ 10）；"
        f"幽灵残留中位 {ghost_hl:.2f} 个半衰期（目标 ≤ 3）。",
    ]
    md = "\n".join(lines) + "\n"
    with open(out / "exp2-summary.md", "w", encoding="utf-8", newline="\n") as f:
        f.write(md)

    plot_methods(main_s, out / "exp2-methods.png", stamp)
    plot_malicious(by_m, out / "exp2-malicious.png", stamp)
    plot_ablation(main_s, out / "exp2-ablation.png", stamp)
    print(md)
    print("输出：", os.path.relpath(out, REPO))


if __name__ == "__main__":
    main()
