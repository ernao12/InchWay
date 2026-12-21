"""第 1 章插图：系统闭环、技术路线、任务依赖、甘特图、文档评审流程。"""

from __future__ import annotations

import datetime as dt
from pathlib import Path

import figkit as fk

FIGS: dict = {}


def fig(num: str):
    def deco(fn):
        FIGS[num] = fn
        return fn
    return deco


@fig("1-1")
def f1_1(path: Path):
    g = fk.Flow(colgap=1.5, rowgap=0.9)
    g.n("F", "“还在吗？”反馈<br/>人工复核结论", "proc", 1, 0)
    g.n("A", "感知<br/>随手拍上报<br/>AI 识别与隐私打码", "proc", 0, 1)
    g.n("B", "融合<br/>时空关联<br/>可信度融合与衰减", "proc", 1, 1)
    g.n("C", "出行<br/>画像路线避障<br/>前方障碍预警", "proc", 2, 1)
    g.n("D", "治理<br/>整改工单<br/>统计看板", "proc", 2, 2)
    g.e("A", "B")
    g.e("F", "B")
    g.e("B", "C")
    g.e("B", "D", s="B", t="L", soff=0.45, toff=-0.25)
    g.e("D", "B", "整改完成、验收", s="L", t="B", soff=0.25, toff=0.0, lpos="h-below")
    g.e("B", "A", "上报者信誉回写", s="B", t="B", soff=-0.45, dash=True, mid=lambda f: f.Y("D") + 0.85,
        lpos="h-below")
    return g.render(path)


@fig("1-2")
def f1_2(path: Path):
    stages = [
        ("需求获取", ["公开内容分析：43 条证据、8 类痛点"]),
        ("技术预研", ["S1 鸿蒙能力、S2 试点路网、S4 前端工程、S5 大模型接入<br/>每项预研都设退出条件"]),
        ("架构设计", ["单体后端 + 独立 AI 服务 + 三端；PostgreSQL / PostGIS / pgRouting"]),
        ("核心实现", ["上报与识别 → 融合引擎 → 复核 → 画像路由 →<br/>工单 → 鸿蒙预警与求助"]),
        ("实验与测试", ["实验验证：多模型识别评测、融合方法对比、画像路线可行率<br/>"
                    "系统测试：自动化测试、接口系统测试、手工和真机测试"]),
        ("交付", ["报告、源码、数据库导出、视频、PPT"]),
    ]
    g = fk.Flow(rowgap=0.45)
    x0, x1 = 3.0, 14.3
    for i, (name, contents) in enumerate(stages):
        g.n(f"S{i}", name, "proc", 0, i, x=1.15, w=2.3)
        g.n(f"C{i}", contents[0], "proc", 0, i, x=(x0 + x1) / 2, w=x1 - x0, maxw=x1 - x0 - 0.5)
        g.e(f"S{i}", f"C{i}", end=None)
        if i:
            g.e(f"S{i - 1}", f"S{i}")
    return g.render(path)


@fig("1-3")
def f1_3(path: Path):
    X = {0: 1.75, 1: 5.25, 2: 8.75, 3: 12.25}
    lane_far, lane_l, lane_r, lane_x = 0.0, 3.5, 7.0, 10.5
    g = fk.Flow(rowgap=0.42)

    def n(id: str, text: str, c: int, r: int, done: bool = False) -> None:
        g.n(id, text + ("<br/>（已完成）" if done else ""), "proc", 0, r, x=X[c], w=3.1, maxw=2.95)

    n("S1", "S1 鸿蒙能力验证", 0, 0, True)
    n("S5", "S5 大模型接入", 1, 0, True)
    n("HM", "鸿蒙 P0 功能", 0, 1, True)
    n("RP", "上报与 AI 链路", 1, 1, True)
    n("S2", "S2 试点路网", 3, 1, True)
    n("HELP", "求助全链路联调", 0, 2, True)
    n("FU", "融合引擎", 1, 2, True)
    n("HP", "鸿蒙补强<br/>P1 功能", 0, 3, True)
    n("RV", "复核工作台", 1, 3, True)
    n("RT", "画像路由", 2, 3, True)
    n("WO", "工单闭环与统计", 1, 4, True)
    n("EX3", "实验三 画像<br/>路线可行率", 2, 4, True)
    n("FRZ", "M5 功能冻结", 1, 5, True)
    n("SIM", "众包仿真程序", 2, 5, True)
    n("LB", "评测集标注", 3, 5, True)
    n("HO", "交接手册与演示环境", 0, 6, True)
    n("TEST", "系统测试", 1, 6, True)
    n("EX2", "实验二 融合<br/>方法对比", 2, 6, True)
    n("EX1", "实验一 多模型<br/>识别评测", 3, 6, True)
    n("DEMO", "现场演示与答辩", 0, 7, True)
    n("RPT", "报告与演示视频<br/>（进行中）", 1, 7)
    n("M6", "M6 全部交付", 1, 8)
    for a, b in (("S5", "RP"), ("RP", "FU"), ("FU", "RV"), ("RV", "WO"), ("WO", "FRZ"), ("FRZ", "TEST"),
                 ("TEST", "RPT"), ("RPT", "M6"), ("S1", "HM"), ("HM", "HELP"), ("RT", "EX3"), ("SIM", "EX2"),
                 ("LB", "EX1"), ("HO", "DEMO")):
        g.e(a, b)
    g.e("HM", "HP", s="L", t="L", mid=lane_far)
    g.e("HELP", "FRZ", s="R", t="L", toff=-0.2, mid=lane_l)
    g.e("HP", "FRZ", s="B", t="L", toff=0.2)
    g.e("FU", "RT", s="R", t="T", soff=-0.15, toff=-0.4)
    g.e("S2", "RT", s="B", t="R")
    g.e("FU", "SIM", s="R", t="L", soff=0.15, mid=lane_r)
    g.e("EX3", "RPT", s="R", t="R", mid=lane_x)
    g.e("EX2", "RPT", s="B", t="R")
    g.e("EX1", "RPT", s="B", t="R")
    g.e("DEMO", "M6", s="B", t="L")
    return g.render(path)


# 实际进度（日期取自提交记录、规划修订记录和 AI 日志）：(名称, 开始日期, 天数)，天数为 0 的是里程碑
GANTT = [
    ("启动与预研", [
        ("仓库、环境与模拟器验证", "2026-11-25", 1), ("需求调研与公开内容分析", "2026-11-25", 2),
        ("试点路网预研与入库", "2026-12-02", 7), ("大模型接入预研", "2026-12-06", 1),
        ("M1 需求基线", "2026-12-06", 0)]),
    ("功能开发", [
        ("后端骨架与上报 AI 链路", "2026-11-26", 1), ("融合引擎、复核与时间线", "2026-11-26", 3),
        ("Web 端与 UniApp 前端", "2026-11-27", 1), ("工单、统计与画像路由", "2026-11-28", 2),
        ("鸿蒙主体、求助与志愿者", "2026-11-29", 2), ("高德迁移、路线与反馈", "2026-12-07", 2),
        ("鸿蒙补强、盲道与红绿灯", "2026-12-10", 2), ("M2 主链路打通", "2026-12-12", 0),
        ("M4 三端联调", "2026-12-12", 0), ("敏感信息同意与加密", "2026-12-14", 1)]),
    ("文档、测试与实验", [
        ("需求、设计与测试文档", "2026-12-07", 4), ("系统测试与缺陷修复", "2026-12-10", 5),
        ("实验一 多模型识别评测", "2026-12-11", 4), ("实验二 融合方法对比", "2026-12-11", 3),
        ("实验三 画像路线可行率", "2026-12-12", 1), ("M3 亮点完成", "2026-12-13", 0),
        ("M5 功能冻结", "2026-12-14", 0)]),
    ("报告与交付", [
        ("报告撰写与修订", "2026-12-10", 7), ("部署手册、演示库与 PPT", "2026-12-13", 2),
        ("插图重绘与报告定稿", "2026-12-17", 6), ("演示视频", "2026-12-17", 6),
        ("M6 全部交付", "2026-12-22", 0)]),
]


@fig("1-4")
def f1_4(path: Path):
    sc = fk.Scene()
    d0, d1 = dt.date(2026, 11, 23), dt.date(2026, 12, 24)
    LX, RX = 4.85, 14.3
    k = (RX - LX) / (d1 - d0).days

    def X(d: dt.date) -> float:
        return LX + (d - d0).days * k

    rh = 0.5
    rows = []
    for sec, items in GANTT:
        rows.append(("sec", sec))
        rows += [("item",) + it for it in items]
    top = 0.62
    bottom = top + len(rows) * rh
    # 时间轴：每天一个短刻度，每周一一条虚线并标日期
    d = d0
    while d <= d1:
        x = X(d)
        sc.line([(x, top), (x, top + 0.09)], lw=0.4, z=1.6)
        if d.weekday() == 0 and d < d1:
            sc.text(x, top - 0.3, d.strftime("%m/%d"), ha="center")
            if d > d0:
                sc.line([(x, top), (x, bottom)], lw=0.4, dash=True, z=1)
        d += dt.timedelta(days=1)
    sc.poly([(LX, top), (RX, top), (RX, bottom), (LX, bottom)], fill="none", lw=fk.LW, z=1.5)
    # 12-10 得知答辩提前，之后一周内全量交付；12-17 期末答辩
    xr = X(dt.date(2026, 12, 10))
    sc.line([(xr, top), (xr, bottom + 0.12)], lw=0.9, z=1.7)
    sc.text(xr + 0.05, bottom + 0.14, "12-10 得知答辩提前", ha="right", va="top")
    xd = X(dt.date(2026, 12, 17))
    sc.line([(xd, top), (xd, bottom + 0.12)], lw=0.9, z=1.7)
    sc.text(xd, bottom + 0.14, "12-17 期末答辩", va="top")
    y = top
    for row in rows:
        cy = y + rh / 2
        if row[0] == "sec":
            sc.text(0.05, cy, row[1], ha="left")
            if y > top:
                sc.line([(0.0, y), (RX, y)], lw=0.4, z=1)
        else:
            _, name, start, days = row
            s = dt.date.fromisoformat(start)
            sc.text(0.45, cy, name, ha="left")
            if days:
                e = s + dt.timedelta(days=days)
                sc.poly([(X(s), cy - 0.14), (X(e), cy - 0.14), (X(e), cy + 0.14), (X(s), cy + 0.14)], fill="0.72",
                        lw=0.6, z=2)
            else:
                x, r = X(s) + k / 2, 0.16
                sc.poly([(x, cy - r), (x + r, cy), (x, cy + r), (x - r, cy)], fill="black", z=2.5)
        y += rh
    sc.ext(0.0, 0.0, RX, bottom)
    return sc.render(path)


@fig("1-5")
def f1_5(path: Path):
    g = fk.Flow(colgap=0.8, rowgap=0.5)
    g.n("A", "起草（按代码核对）", "proc", 0.5, 0)
    g.n("B", "组长通读", "proc", 0.5, 1)
    g.n("C", "导入飞书文档，发评审通知", "proc", 0.5, 2)
    g.n("D", "组员逐节评论", "proc", 0, 3)
    g.n("E", "大模型辅助排查<br/>歧义、遗漏、矛盾", "proc", 1, 3)
    g.n("F", "评审会，逐条给结论", "proc", 0.5, 4)
    g.n("G", "评审纪要", "proc", 0.5, 5)
    g.n("H", "修改并升版本", "proc", 0.5, 6)
    g.n("I", "纪要和截图存档", "proc", 0.5, 7)
    for a, b in (("A", "B"), ("B", "C"), ("C", "D"), ("C", "E"), ("D", "F"), ("E", "F"), ("F", "G"), ("G", "H"),
                 ("H", "I")):
        g.e(a, b)
    return g.render(path)
