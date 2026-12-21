"""第 4 章的实验结果图：按报告版面尺寸从实验结果文件重画（黑白，五号宋体 / Times New Roman）。

数据来源（都是实验脚本的输出，这里只读不算）：
    ml/reports/exp1/exp1-results.json、exp1-predictions.csv   图 4-2 混淆矩阵、图 4-3 可靠性曲线
    ml/reports/exp2/exp2-results.json                         图 4-4 至图 4-6
    build/runs/tactile-seg-320/results.csv                    图 4-7 训练曲线（训练输出，不入库；
                                                              没有这个文件时保留已生成的图）
实验脚本自己出的彩色图（ml/reports/*/*.png）不动，供实验报告使用。
"""

from __future__ import annotations

import csv
import json
from pathlib import Path

import figkit as fk
import matplotlib.pyplot as plt
import numpy as np
from matplotlib.colors import LinearSegmentedColormap
from PIL import Image

REPO = Path(__file__).resolve().parents[3]
EXP1 = REPO / "ml" / "reports" / "exp1"
EXP2 = REPO / "ml" / "reports" / "exp2"
SEG = REPO / "build" / "runs" / "tactile-seg-320" / "results.csv"

FIGS: dict = {}
CM = 1 / 2.54
GRID = "0.85"

plt.rcParams.update({
    "font.family": fk.FAMILY,
    "font.size": fk.FS,
    "axes.titlesize": fk.FS,
    "axes.labelsize": fk.FS,
    "xtick.labelsize": fk.FS,
    "ytick.labelsize": fk.FS,
    "legend.fontsize": fk.FS,
    "axes.unicode_minus": False,
    "axes.linewidth": 0.6,
    "xtick.major.width": 0.6,
    "ytick.major.width": 0.6,
    "lines.linewidth": 1.0,
    "axes.edgecolor": "black",
    "text.color": "black",
    "axes.labelcolor": "black",
    "xtick.color": "black",
    "ytick.color": "black",
    "mathtext.fontset": "custom",
})


def fig(num: str):
    def deco(fn):
        FIGS[num] = fn
        return fn
    return deco


def save(f, path: Path) -> tuple[float, float]:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp.png")
    f.savefig(tmp, dpi=fk.DPI, bbox_inches="tight", pad_inches=0.03, facecolor="white")
    plt.close(f)
    with Image.open(tmp) as im:
        w, h = im.size
        im.convert("L").save(path, dpi=(fk.DPI, fk.DPI), optimize=True)
    tmp.unlink()
    W, H = w / fk.DPI * 2.54, h / fk.DPI * 2.54
    if W > fk.MAX_W + 1e-6:
        raise ValueError(f"{path.name}: 图宽 {W:.2f} cm 超过 {fk.MAX_W} cm")
    return W, H


def short(model: str) -> str:
    """图里的模型名去掉豆包的日期后缀，正文和表格里仍用完整的模型 ID。"""
    return model.removesuffix("-260428")


def exp1():
    res = json.loads((EXP1 / "exp1-results.json").read_text(encoding="utf-8"))["models"]
    with open(EXP1 / "exp1-predictions.csv", encoding="utf-8") as f:
        preds = list(csv.DictReader(f))
    return res, preds


@fig("4-2")
def f4_2(path: Path):
    res, preds = exp1()
    types = json.loads((REPO / "data" / "taxonomy" / "obstacle-types.json").read_text(encoding="utf-8"))["types"]
    order = {t["code"]: i for i, t in enumerate(types)}
    order["INVALID"] = len(order)
    test = [p for p in preds if p["split"] == "test"]
    classes = sorted({p["gt_code"] for p in test}, key=lambda c: order.get(c, 99))
    extra = ["OTHER"] if any(p["pred_code"] not in classes and p["pred_code"] != "FAIL" for p in test) else []
    extra += ["FAIL"] if any(p["pred_code"] == "FAIL" for p in test) else []
    cols = classes + extra
    show = {"INVALID": "无效", "FAIL": "失败", "OTHER": "其他类"}
    cmap = LinearSegmentedColormap.from_list("grey", ["white", "0.25"])
    f, axes = plt.subplots(2, 2, figsize=(14.4 * CM, 14.6 * CM))
    for k, r in enumerate(res):
        ax = axes[k // 2][k % 2]
        m = np.zeros((len(classes), len(cols)), int)
        for p in test:
            if p["model"] != r["model"]:
                continue
            c = p["pred_code"] if p["pred_code"] in cols else "OTHER"
            m[classes.index(p["gt_code"]), cols.index(c)] += 1
        share = m / np.maximum(m.sum(axis=1, keepdims=True), 1)
        im = ax.imshow(share, cmap=cmap, vmin=0, vmax=1, aspect="auto")
        for i in range(m.shape[0]):
            for j in range(m.shape[1]):
                if m[i, j]:
                    ax.text(j, i, str(m[i, j]), ha="center", va="center",
                            color="white" if share[i, j] > 0.55 else "black")
        ax.set_xticks(range(len(cols)), [show.get(c, c) for c in cols], rotation=90)
        ax.set_yticks(range(len(classes)), [show.get(c, c) for c in classes])
        ax.set_xticks(np.arange(len(cols) + 1) - 0.5, minor=True)
        ax.set_yticks(np.arange(len(classes) + 1) - 0.5, minor=True)
        ax.grid(which="minor", color="0.7", lw=0.4)
        ax.tick_params(which="minor", length=0)
        ax.tick_params(length=0, pad=2)
        ax.set_title(f"{short(r['model'])}（Top-1 {r['test']['top1']['value']:.1%}）", pad=4)
        ax.set_xlabel("模型预测", labelpad=2)
        if k % 2 == 0:
            ax.set_ylabel("人工标签")
    # 第四格放色标
    cax = axes[1][1]
    cax.axis("off")
    bar = f.colorbar(im, ax=cax, orientation="horizontal", fraction=0.12, aspect=14, location="top", anchor=(0.5, 0.2))
    bar.set_label("颜色深浅：占该行（人工标签）的比例")
    bar.outline.set_linewidth(0.6)
    f.tight_layout(h_pad=0.8, w_pad=1.0)
    return save(f, path)


@fig("4-3")
def f4_3(path: Path):
    res, _ = exp1()
    f, axes = plt.subplots(1, 3, figsize=(14.5 * CM, 6.4 * CM), sharey=True)
    for ax, r in zip(axes, res, strict=True):
        cal = r["test"]["calibration"]
        ax.plot([0, 1], [0, 1], color="0.55", lw=0.6, ls=(0, (4, 3)))
        for key, ls, mk, mfc, label in (("bins_raw", "-", "o", "black", "校准前"), ("bins_cal", "--", "s", "white", "校准后")):
            b = cal[key]
            ax.plot([x["mean_prob"] for x in b], [x["frac_pos"] for x in b], color="black", lw=1.0, ls=ls, marker=mk,
                    ms=4, mfc=mfc, mec="black", mew=0.8, label=label)
        ax.text(0.04, 0.97, f"ECE {cal['ece_raw']['value']:.3f} → {cal['ece_cal']['value']:.3f}",
                transform=ax.transAxes, va="top", ha="left")
        ax.set_title(short(r["model"]), pad=4)
        ax.set_xlim(0, 1)
        ax.set_ylim(0, 1.02)
        ax.set_xticks([0, 0.5, 1], ["0", "0.5", "1"])
        ax.set_yticks([0, 0.5, 1], ["0", "0.5", "1"])
        ax.set_aspect("equal")
        ax.grid(color=GRID, lw=0.4)
        ax.set_axisbelow(True)
        ax.set_xlabel("模型给的有障碍概率")
    axes[0].set_ylabel("人工判为有障碍的比例")
    h, lb = axes[0].get_legend_handles_labels()
    f.legend(h, lb, loc="upper center", ncol=2, frameon=False, bbox_to_anchor=(0.5, 1.06), handlelength=2.6)
    f.tight_layout(w_pad=0.6)
    return save(f, path)


def exp2():
    d = json.loads((EXP2 / "exp2-results.json").read_text(encoding="utf-8"))
    return d, d["by_malicious"][f"{d['default_malicious']:.1f}"]


COMPARE = ("FULL", "B1", "B2", "B3")
NAMES = {"FULL": "本文方法", "B1": "B1 计数阈值", "B2": "B2 多数投票", "B3": "B3 只看 AI", "NO_DECAY": "去掉时效衰减",
         "NO_REP": "去掉上报者信誉", "NO_CAL": "去掉 AI 校准", "NO_DIV": "去掉多样性折扣", "NO_HYST": "去掉迟滞阈值",
         "HL_X0.5": "半衰期设成一半", "HL_X2": "半衰期设成两倍"}
ABLATIONS = ("NO_DECAY", "NO_REP", "NO_CAL", "NO_DIV", "NO_HYST", "HL_X0.5", "HL_X2")
FILL = {"FULL": "0.3", "B1": "0.78", "B2": "0.78", "B3": "0.78"}


@fig("4-4")
def f4_4(path: Path):
    _, s = exp2()
    panels = (("f1", "时间平均 F1", "{:.2f}"), ("latency_h", "发现时延中位数（小时）", "{:.1f}"),
              ("ghost_h", "幽灵残留中位数（小时）", "{:.1f}"))
    f, axes = plt.subplots(1, 3, figsize=(14.5 * CM, 5.8 * CM))
    for ax, (key, title, fmt) in zip(axes, panels, strict=True):
        means = [s[n][key]["mean"] or 0 for n in COMPARE]
        lo = [m - (s[n][key].get("min") or 0) for n, m in zip(COMPARE, means, strict=True)]
        hi = [(s[n][key].get("max") or 0) - m for n, m in zip(COMPARE, means, strict=True)]
        x = np.arange(len(COMPARE))
        ax.bar(x, means, width=0.6, color=[FILL[n] for n in COMPARE], edgecolor="black", linewidth=0.6)
        ax.errorbar(x, means, yerr=[lo, hi], fmt="none", ecolor="black", elinewidth=0.6, capsize=2, capthick=0.6)
        top = max(m + h for m, h in zip(means, hi, strict=True))
        for xi, v, h in zip(x, means, hi, strict=True):
            ax.text(xi, v + h + top * 0.03, fmt.format(v), ha="center", va="bottom")
        ax.set_xticks(x, ["本文", "B1", "B2", "B3"])
        ax.set_title(title, pad=4)
        ax.set_ylim(0, top * 1.22)
        ax.grid(axis="y", color=GRID, lw=0.4)
        ax.set_axisbelow(True)
    f.tight_layout(w_pad=0.8)
    return save(f, path)


@fig("4-5")
def f4_5(path: Path):
    d, _ = exp2()
    ms = [float(m) for m in d["malicious"]]
    by = d["by_malicious"]
    xs = [round(m * 100) for m in ms]
    style = {"FULL": ("-", "o", "black"), "B1": ("--", "s", "white"), "B2": (":", "^", "black"),
             "B3": ("-.", "D", "white")}
    f, ax = plt.subplots(figsize=(11.5 * CM, 8.0 * CM))
    for n in COMPARE:
        ys = [by[f"{m:.1f}"][n]["f1"]["mean"] for m in ms]
        lo = [by[f"{m:.1f}"][n]["f1"]["min"] for m in ms]
        hi = [by[f"{m:.1f}"][n]["f1"]["max"] for m in ms]
        ax.fill_between(xs, lo, hi, color="0.88", lw=0)
        ls, mk, mfc = style[n]
        ax.plot(xs, ys, color="black", lw=1.0, ls=ls, marker=mk, ms=4.5, mfc=mfc, mec="black", mew=0.8, label=NAMES[n])
    ax.set_xlim(-2, xs[-1] + 2)
    ax.set_ylim(0, 1)
    ax.set_xticks(xs, [f"{x}%" for x in xs])
    ax.set_xlabel("恶意用户占比")
    ax.set_ylabel("时间平均 F1")
    ax.grid(color=GRID, lw=0.4)
    ax.set_axisbelow(True)
    ax.legend(loc="lower center", bbox_to_anchor=(0.5, 1.0), ncol=2, frameon=False, handlelength=2.8,
              columnspacing=1.6)
    f.tight_layout()
    return save(f, path)


@fig("4-6")
def f4_6(path: Path):
    d, s = exp2()
    names = ("FULL",) + ABLATIONS
    vals = [s[n]["f1"]["mean"] for n in names]
    f, ax = plt.subplots(figsize=(11.5 * CM, 7.4 * CM))
    y = np.arange(len(names))[::-1]
    ax.barh(y, vals, height=0.58, color=["0.3" if n == "FULL" else "0.78" for n in names], edgecolor="black",
            linewidth=0.6)
    for yi, v in zip(y, vals, strict=True):
        ax.text(v + 0.012, yi, f"{v:.3f}", va="center", ha="left",
                bbox={"facecolor": "white", "edgecolor": "none", "pad": 0.5})
    ax.axvline(vals[0], color="black", lw=0.6, ls=(0, (3, 2)), zorder=1)
    ax.set_yticks(y, [NAMES[n] for n in names])
    ax.tick_params(axis="y", length=0)
    ax.set_xlim(0, 1)
    ax.set_xlabel(f"时间平均 F1（恶意用户 {round(d['default_malicious'] * 100)}%，3 个种子平均）")
    ax.grid(axis="x", color=GRID, lw=0.4)
    ax.set_axisbelow(True)
    f.tight_layout()
    return save(f, path)


@fig("4-7")
def f4_7(path: Path):
    if not SEG.exists():
        print(f"  ! 没有 {SEG.relative_to(REPO)}，保留已生成的图 4-7")
        return None
    with open(SEG, encoding="utf-8") as fh:
        rows = [{k.strip(): float(v) for k, v in r.items()} for r in csv.DictReader(fh)]
    ep = [r["epoch"] for r in rows]
    f, (a1, a2) = plt.subplots(1, 2, figsize=(14.5 * CM, 7.0 * CM))
    for key, label, ls in (("metrics/mAP50(M)", "掩膜 mAP50", "-"), ("metrics/mAP50-95(M)", "掩膜 mAP50-95", "--"),
                           ("metrics/mAP50(B)", "框 mAP50", ":")):
        a1.plot(ep, [r[key] for r in rows], color="black", lw=0.9, ls=ls, label=label)
    a1.axhline(0.6, color="0.45", lw=0.8, ls="-.", label="闸门 0.6")
    a1.set_ylim(0, 1)
    a1.set_title("验证集指标", pad=4)
    a1.legend(loc="lower right", frameon=False, handlelength=2.2, labelspacing=0.15, borderaxespad=0.15)
    for key, label, ls in (("train/seg_loss", "训练集", "-"), ("val/seg_loss", "验证集", "--")):
        a2.plot(ep, [r[key] for r in rows], color="black", lw=0.9, ls=ls, label=label)
    a2.set_title("分割损失", pad=4)
    a2.legend(loc="upper right", frameon=False, handlelength=2.4)
    for a in (a1, a2):
        a.set_xlabel("训练轮次")
        a.grid(color=GRID, lw=0.4)
        a.set_axisbelow(True)
    f.tight_layout(w_pad=1.0)
    return save(f, path)
