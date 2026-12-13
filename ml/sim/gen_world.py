"""实验二（规划 §6.2.9）：生成众包仿真的“世界”——障碍真值、路过的人、恶意上报——交给 FusionSim.java 回放。

所有随机数都在这里抽好写进文件（路过的人回不回应、答得对不对、照片给 AI 看后的概率），
各方法回放同一个文件（共同随机数），结果的差别只来自方法本身。参数在下面集中定义，跑实验前定好，不按结果调。

世界的设定：
    - 400 个路段，路过人数按对数正态分布（白天中位每小时 1 人），夜里按昼夜系数减少；
      14 天，前 7 天是预热期（让信誉从复核里学起来），指标只算后 7 天。
      没有用试点路网的拓扑：融合只关心“同一处有没有障碍、谁路过”。
    - 障碍三类（规划 §6.2.9）：A01 车辆压盲道（白天按泊松过程出现，存续时长指数分布、均值 4 小时）、
      D01 无障碍电梯停用（30 个有电梯的路段，每天约 1 起，存续 1–3 天均匀分布）、
      B01 缘石坡道缺失（开始就有 15 处，永久）。
    - 用户 300 人：恶意型占比按参数，其余按 3:1 分成诚实型（回答正确率 0.9）和粗心型（0.6）。
      路过有障碍、系统里没有事件的地方，非恶意用户以 0.1 的概率上报；路过系统里有事件（待确认或生效）的地方，
      30% 的人回答“还在吗”，按正确率答对；路过什么都没有的地方，诚实型以 0.0005、粗心型以 0.003 的概率误报。
    - 恶意型：每人白天平均每天在没有障碍的地方伪造 1 起，30 分钟内用同一张照片连报 3 次；
      一半用别处真实障碍的照片（AI 概率从正样本里抽），一半用普通路面照片（从负样本里抽）；
      路过真实障碍时否认，路过假的或已经消失的障碍时确认。
    - AI 概率从实验一测试集里该模型的预测抽样（--ai 指定 exp1_report.py 输出的 exp1-predictions.csv）：
      真实障碍的照片从人工标为有效的图里抽，路面照片从人工标为无效的图里抽，校准前（prob_raw）和
      给融合用的校准值（prob_fuse，去掉了校准集的基准率，和后端校准表的 y 一致）成对抽；
      调用失败的不抽（线上识别失败的上报先进复核队列，不参与自动融合）。
    - 女巫攻击（--sybil-per-day）：一个人每次新注册 8 个账号，1 小时内用同一张真实障碍照片在同一处各报一次
      （每次都是新账号，信誉学不到）。

在 test 环境运行（仓库根目录）；一般由 exp2_report.py 调用：
    python -I -X utf8 ml/sim/gen_world.py --seed 1 --malicious 0.2 \\
        --ai ml/reports/exp1/exp1-predictions.csv --model qwen3.5-flash --out build/exp2/world.tsv
"""

from __future__ import annotations

import argparse
import csv
import os

import numpy as np

HOUR = 3600.0
DAY = 24 * HOUR
DAYS = 14
WARMUP_DAYS = 7
SITES = 400
USERS = 300
HONEST_SHARE = 0.75  # 非恶意用户里诚实型的比例
ACCURACY = {"H": 0.9, "C": 0.6}
P_RESPOND = 0.3  # 路过有事件的地方，回答“还在吗”的概率
P_REPORT = 0.1  # 路过有障碍、系统里没有事件的地方，上报的概率
P_FALSE = {"H": 0.0005, "C": 0.003}  # 路过什么都没有的地方，误报的概率
SITE_RATE_MEDIAN = 1.0  # 白天每小时路过人数的中位数
SITE_RATE_SIGMA = 1.0
DIURNAL = ([0, 6, 8, 21, 24], [0.15, 0.15, 1.0, 1.0, 0.15])  # 昼夜系数（按小时插值）
A01_PER_HOUR = 1.2  # 白天每小时新出现的车辆压盲道（全区域）
A01_MEAN_H = 4.0
D01_SITES = 30
D01_PER_DAY = 1.0
D01_DAYS = (1.0, 3.0)
B01_COUNT = 15
FAKE_PER_DAY = 1.0  # 每个恶意用户每天伪造的次数
FAKE_BURST = 3
FAKE_BURST_H = 0.5
FAKE_TYPES = {"A01": 0.7, "D01": 0.2, "B01": 0.1}
REUSED_PHOTO = 0.5
SYBIL_ACCOUNTS = 8
SYBIL_WINDOW_H = 1.0
# 给回放程序的参数（复核只用来回写信誉，不直接改事件状态：评估的是没有人工干预时融合算法本身）
REVIEW_SHARE = 0.3
REVIEW_DELAY_H = (1.0, 12.0)
BASELINE_TTL_H = 12.0
B1_K = 2
B3_THETA = 0.75


def diurnal(t: np.ndarray) -> np.ndarray:
    return np.interp((t % DAY) / HOUR, *DIURNAL)


def thinned(rng: np.random.Generator, rate_per_hour: float, n_hours: float) -> np.ndarray:
    """白天强度为 rate 的非齐次泊松过程（按昼夜系数稀疏化）。"""
    t = np.sort(rng.uniform(0, n_hours * HOUR, rng.poisson(rate_per_hour * n_hours)))
    return t[rng.uniform(size=len(t)) < diurnal(t)]


def ai_pools(path: str, model: str) -> dict[str, np.ndarray]:
    pos, neg = [], []
    with open(path, encoding="utf-8") as f:
        for r in csv.DictReader(f):
            if r["model"] != model or r["split"] != "test":
                continue
            if r["prob_raw"]:
                (neg if r["gt_code"] == "INVALID" else pos).append((float(r["prob_raw"]), float(r["prob_fuse"])))
    if not pos or not neg:
        raise SystemExit(f"{path} 里没有 {model} 在测试集上的正负样本")
    return {"pos": np.array(pos), "neg": np.array(neg)}


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--seed", type=int, required=True)
    ap.add_argument("--malicious", type=float, default=0.2, help="恶意用户占比")
    ap.add_argument("--sybil-per-day", type=float, default=0.0, help="每天几次女巫攻击")
    ap.add_argument("--ai", required=True, help="exp1_report.py 输出的 exp1-predictions.csv")
    ap.add_argument("--model", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    rng = np.random.default_rng(args.seed)
    hours = DAYS * 24
    pools = ai_pools(args.ai, args.model)

    # 用户
    n_mal = round(args.malicious * USERS)
    n_honest = round(HONEST_SHARE * (USERS - n_mal))
    kinds = ["M"] * n_mal + ["H"] * n_honest + ["C"] * (USERS - n_mal - n_honest)
    rng.shuffle(kinds)
    activity = rng.lognormal(0, 0.5, USERS)
    activity /= activity.sum()

    # 路段
    site_rate = rng.lognormal(np.log(SITE_RATE_MEDIAN), SITE_RATE_SIGMA, SITES)
    site_p = site_rate / site_rate.sum()
    elevator = rng.choice(SITES, D01_SITES, replace=False)
    plain = np.setdiff1d(np.arange(SITES), elevator)

    # 障碍真值（同一路段同一时间最多一处）
    taken: dict[int, list[tuple[float, float]]] = {}
    obstacles: list[tuple[int, str, float, float]] = []

    def place(site: int, kind: str, start: float, end: float) -> None:
        if any(s < end and start < e for s, e in taken.get(site, [])):
            return
        taken.setdefault(site, []).append((start, end))
        obstacles.append((site, kind, start, end))

    end_of_world = DAYS * DAY
    for site in rng.choice(plain, B01_COUNT, replace=False):
        place(int(site), "B01", 0.0, float("inf"))
    for t in np.sort(rng.uniform(0, end_of_world, rng.poisson(D01_PER_DAY * DAYS))):
        place(int(rng.choice(elevator)), "D01", float(t), float(t + rng.uniform(*D01_DAYS) * DAY))
    plain_p = site_p[plain] / site_p[plain].sum()
    for t in thinned(rng, A01_PER_HOUR, hours):
        place(int(rng.choice(plain, p=plain_p)), "A01", float(t), float(t + rng.exponential(A01_MEAN_H) * HOUR))

    # 路过的人
    events: list[tuple] = []
    for site in range(SITES):
        t = thinned(rng, site_rate[site], hours)
        users = rng.choice(USERS, len(t), p=activity)
        u = rng.uniform(size=(len(t), 2))
        ip, ineg = rng.integers(len(pools["pos"]), size=len(t)), rng.integers(len(pools["neg"]), size=len(t))
        for k in range(len(t)):
            pr, pc = pools["pos"][ip[k]]
            nr, nc = pools["neg"][ineg[k]]
            events.append((float(t[k]), "P", site, int(users[k]), u[k, 0], u[k, 1], pr, pc, nr, nc))

    # 恶意伪造：同一张照片 30 分钟内连报 3 次
    fake_types, fake_p = list(FAKE_TYPES), list(FAKE_TYPES.values())
    for user in (i for i, k in enumerate(kinds) if k == "M"):
        for t in thinned(rng, FAKE_PER_DAY / 24 / np.mean(diurnal(np.arange(0, DAY, 60.0))), hours):
            site = int(rng.choice(SITES, p=site_p))
            kind = str(rng.choice(fake_types, p=fake_p))
            pool = pools["pos"] if rng.uniform() < REUSED_PHOTO else pools["neg"]
            raw, cal = pool[rng.integers(len(pool))]
            offsets = np.concatenate([[0.0], np.sort(rng.uniform(0, FAKE_BURST_H * HOUR, FAKE_BURST - 1))])
            for off in offsets:
                events.append((float(t + off), "F", site, user, kind, raw, cal))
    # 女巫攻击：每次新注册 8 个账号，1 小时内各报一次，同一张真实障碍照片
    sybil_ids: list[int] = []
    for t in thinned(rng, args.sybil_per_day / 24 / np.mean(diurnal(np.arange(0, DAY, 60.0))), hours):
        site = int(rng.choice(SITES, p=site_p))
        raw, cal = pools["pos"][rng.integers(len(pools["pos"]))]
        accounts = list(range(USERS + len(sybil_ids), USERS + len(sybil_ids) + SYBIL_ACCOUNTS))
        sybil_ids += accounts
        for user, off in zip(accounts, np.sort(rng.uniform(0, SYBIL_WINDOW_H * HOUR, SYBIL_ACCOUNTS)), strict=True):
            events.append((float(t + off), "F", site, user, "A01", raw, cal))
    events.sort(key=lambda e: e[0])

    header = {
        "seed": args.seed,
        "malicious": args.malicious,
        "sybil_per_day": args.sybil_per_day,
        "days": DAYS,
        "warmup_days": WARMUP_DAYS,
        "sites": SITES,
        "users": USERS + len(sybil_ids),
        "p_respond": P_RESPOND,
        "p_report": P_REPORT,
        "p_false_h": P_FALSE["H"],
        "p_false_c": P_FALSE["C"],
        "review_share": REVIEW_SHARE,
        "review_delay_min_h": REVIEW_DELAY_H[0],
        "review_delay_max_h": REVIEW_DELAY_H[1],
        "baseline_ttl_h": BASELINE_TTL_H,
        "b1_k": B1_K,
        "b3_theta": B3_THETA,
        "ai_model": args.model,
        "ai_pos": len(pools["pos"]),
        "ai_neg": len(pools["neg"]),
    }
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8", newline="\n") as f:
        f.write("#" + " ".join(f"{k}={v}" for k, v in header.items()) + "\n")
        for i, k in enumerate(kinds):
            f.write(f"U\t{i}\t{k}\t{ACCURACY.get(k, 0)}\n")
        for i in sybil_ids:
            f.write(f"U\t{i}\tS\t0\n")
        for site, kind, start, end in obstacles:
            f.write(f"O\t{site}\t{kind}\t{start:.1f}\t{'inf' if end == float('inf') else f'{end:.1f}'}\n")
        for e in events:
            if e[1] == "P":
                f.write("P\t{:.1f}\t{}\t{}\t{:.6f}\t{:.6f}\t{:.4f}\t{:.4f}\t{:.4f}\t{:.4f}\n".format(e[0], *e[2:]))
            else:
                f.write("F\t{:.1f}\t{}\t{}\t{}\t{:.4f}\t{:.4f}\n".format(e[0], *e[2:]))
    n_p = sum(1 for e in events if e[1] == "P")
    print(f"{args.out}：障碍 {len(obstacles)} 处，路过 {n_p} 次，伪造上报 {len(events) - n_p} 条，恶意用户 {n_mal} 人")


if __name__ == "__main__":
    main()
