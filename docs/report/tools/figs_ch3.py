"""第 3 章插图：系统图、用例图、数据流图、状态图。"""

from __future__ import annotations

from pathlib import Path

import figkit as fk

FIGS: dict = {}


def fig(num: str):
    def deco(fn):
        FIGS[num] = fn
        return fn
    return deco


def st(g: fk.Flow, id: str, text: str, col: float, row: float, **kw):
    return g.n(id, text, "state", col, row, **kw)


def tr(g: fk.Flow, a: str, b: str, label: str | None = None, **kw):
    kw.setdefault("end", "open")
    return g.e(a, b, label, **kw)


@fig("3-9")
def f3_9(path: Path):
    g = fk.Flow(colgap=2.0, rowgap=1.0)
    g.n("FR", "", "final", 1, -1)
    g.n("I", "", "init", 0, 0)
    st(g, "RS", "RESOLVED", 1, 0)
    st(g, "P", "PENDING", 0, 1)
    st(g, "A", "ACTIVE", 2, 1)
    st(g, "RJ", "REJECTED", 1, 2)
    g.n("FJ", "", "final", 1, 3)
    st(g, "EX", "EXPIRED", 0, 3)
    g.n("FX", "", "final", 0, 4)
    tr(g, "I", "P", "新建事件（疑似）", lpos="v-left")
    tr(g, "P", "A", "可信度达到 0.75", soff=-0.15, toff=-0.15, lpos="h-above")
    tr(g, "A", "P", "可信度跌破 0.60", soff=0.15, toff=0.15, lpos="h-below")
    tr(g, "P", "EX", "可信度跌破 0.40", s="B", t="T", soff=-0.5, toff=-0.5, lpos="v-left")
    tr(g, "P", "RS", "工单验收通过", s="T", t="L", soff=0.5, lpos="h-above")
    tr(g, "A", "RS", "工单验收通过", s="T", t="R", soff=-0.5, lpos="h-above")
    tr(g, "P", "RJ", "人工驳回", s="B", t="L", soff=0.5, lpos="h-above")
    tr(g, "A", "RJ", "人工驳回", s="B", t="R", soff=-0.5, lpos="h-above")
    tr(g, "RS", "FR")
    tr(g, "EX", "FX")
    tr(g, "RJ", "FJ")
    return g.render(path)


# ---------------------------------------------------------------------------
# 用例图（同模板图 3-1：参与者居中，用例椭圆围在四周，实线关联，虚线箭头标“扩展”，不画系统边界）
# ---------------------------------------------------------------------------

def _uc_shape(kind: str, text: str, x: float, y: float) -> dict:
    if kind == "actor":   # 连线从“小人 + 名字”整块的边上出发，不压名字
        w = max(0.9, fk.tw(fk.clean(text)) + 0.12)
        return dict(kind="ent", x=x, y=y + 0.2, w=w, h=1.55, text=text, ax=x, ay=y)
    t = fk.clean(text)
    lines = t.split("\n") if "\n" in t else fk.wrap_balanced(t, 3.2)
    w = fk.lines_w(lines) * 1.22 + 0.55
    h = max(len(lines) * fk.LH * 1.3 + 0.3, 0.78)
    return dict(kind="attr", x=x, y=y, w=w, h=h, lines=lines)


def usecase(path: Path, items: dict, rels: list) -> tuple[float, float]:
    """items: id -> (类型 actor|uc, 文字, x, y[, 虚线])；rels: (a, b, 类型 assoc|extend|gen)。"""
    sc = fk.Scene()
    S = {}
    for k, v in items.items():
        S[k] = _uc_shape(v[0], v[1], v[2], v[3])
        S[k]["dash"] = v[4] if len(v) > 4 else False
    for a, b, kind in rels:
        A, B = S[a], S[b]
        p = fk._clip(A, B["x"], B["y"])
        q = fk._clip(B, A["x"], A["y"])
        if kind == "assoc":
            sc.line([p, q])
        elif kind == "extend":
            sc.line([p, q], dash=True, end="open")
            sc.text((p[0] + q[0]) / 2, (p[1] + q[1]) / 2, "«扩展»", bg=0.04)
        elif kind == "gen":
            sc.line([p, q], end="hollow")
    for k, v in items.items():
        s = S[k]
        if v[0] == "actor":
            sc.actor(s["ax"], s["ay"], label=fk.clean(v[1]))
        else:
            sc.ellipse(s["x"], s["y"], s["w"], s["h"], dash=s["dash"])
            sc.text(s["x"], s["y"], "\n".join(s["lines"]))
    return sc.render(path)


@fig("3-2")
def f3_2(path: Path):
    L, R = -4.7, 4.7
    items = {"A": ("actor", "管理端用户", 0, 0),
             "W3": ("uc", "复核上报 ★", 0, -3.0), "W3a": ("uc", "申请看原图", 0, -5.4),
             "W1": ("uc", "查看事件地图和可信度时间线", L, -3.3), "W2": ("uc", "核对试点路网", L, -1.1),
             "W7": ("uc", "查看统计看板", L, 1.1), "W10": ("uc", "调演示时钟 ★", L, 3.3),
             "W4": ("uc", "派单", R, -3.3), "W5": ("uc", "处理本单位工单", R, -1.1), "W6": ("uc", "验收工单", R, 1.1),
             "W8": ("uc", "审核志愿者申请", R, 3.3), "W9": ("uc", "管理账号角色", 0, 3.6)}
    rels = [("A", k, "assoc") for k in items if k not in ("A", "W3a")] + [("W3a", "W3", "extend")]
    return usecase(path, items, rels)


@fig("3-3")
def f3_3(path: Path):
    L, R, X = -4.3, 3.4, 6.5
    items = {"A": ("actor", "公众", 0, 0),
             "U1": ("uc", "登录、退出登录", L, -2.2), "U4": ("uc", "查看我的上报", L, 0), "U5": ("uc", "查看附近障碍", L, 2.2),
             "U8": ("uc", "申请成为志愿者", 0, -3.2),
             "U2": ("uc", "随手拍上报 ★", R, -2.2), "U6": ("uc", "反馈“还在吗？”★", R, 0), "U7": ("uc", "规划画像路线", R, 2.2),
             "U3": ("uc", "校正障碍位置", R, -4.4),
             "AI": ("actor", "AI 服务", X, -2.2), "AM": ("actor", "高德开放平台", X, 2.2),
             "V": ("actor", "志愿者", 0, 4.2), "U9": ("uc", "上线、接单与服务", R, 4.5)}
    rels = [("A", k, "assoc") for k in ("U1", "U4", "U5", "U8", "U2", "U6", "U7")]
    rels += [("U3", "U2", "extend"), ("U2", "AI", "assoc"), ("U7", "AM", "assoc"), ("V", "A", "gen"), ("V", "U9", "assoc")]
    return usecase(path, items, rels)


@fig("3-4")
def f3_4(path: Path):
    L, R, X = -4.6, 3.5, 6.9
    items = {"A": ("actor", "受助者", 0, 0),
             "H1": ("uc", "登录与设置", L, -3.3), "H4": ("uc", "重复播报", L, -1.1),
             "H7": ("uc", "调整播报与振动偏好", L, 1.1, True), "H8": ("uc", "盲道偏离提醒", L, 3.3, True),
             "H2": ("uc", "出行中收听障碍预警", 0, -3.2), "H3": ("uc", "锁屏后继续提示", 0, -5.4),
             "H9": ("uc", "红绿灯辅助", 0, 3.6, True),
             "H5": ("uc", "呼叫志愿者", R, -1.1), "H6": ("uc", "跟踪求助进度、取消求助", R, 1.4),
             "H10": ("uc", "拨打紧急联系人", R, -3.4, True), "V": ("actor", "志愿者", X, 0.1)}
    rels = [("A", k, "assoc") for k in ("H1", "H4", "H7", "H8", "H2", "H9", "H5", "H6")]
    rels += [("H3", "H2", "extend"), ("H10", "H5", "extend"), ("H5", "V", "assoc"), ("H6", "V", "assoc")]
    return usecase(path, items, rels)


# ---------------------------------------------------------------------------
# 数据流图：0 层（图 3-5）和两张 1 层（图 3-6、图 3-7）。数据流名称和表 3-19 数据字典一致
# ---------------------------------------------------------------------------

def _E(text, x, y, **kw):
    return dict(kind="ext", text=text, x=x, y=y, **kw)


def _P(text, x, y, **kw):
    return dict(kind="proc", text=text, x=x, y=y, **kw)


def _S(tag, text, x, y, **kw):
    return dict(kind="store", tag=tag, text=text, x=x, y=y, **kw)


def _pair(fl: list, a: str, b: str, ab: str, ba: str, oa: dict | None = None, ob: dict | None = None,
          aim_a: tuple = (0.0, 0.0), aim_b: tuple = (0.0, 0.0)) -> None:
    """一对来回的数据流：两条平行箭头，标签各在外侧。aim_a/aim_b 是两端瞄准点相对中心的偏移。"""
    fl.append((a, b, ab, dict(off=0.15, ax=aim_a[0], ay=aim_a[1], bx=aim_b[0], by=aim_b[1], **(oa or {}))))
    fl.append((b, a, ba, dict(off=0.15, ax=aim_b[0], ay=aim_b[1], bx=aim_a[0], by=aim_a[1], **(ob or {}))))


@fig("3-5")
def f3_5(path: Path):
    cy = 5.0
    yu, yd = 3.45, 6.55
    nodes = {
        "S0": _P("0 寸步无碍系统", 7.2, cy, d=4.4),
        "MG": _E("管理端用户", 7.2, 0.4),
        "AS": _E("受助者", 7.2, 9.6),
        "PU": _E("公众用户", 1.0, yu),
        "VL": _E("志愿者", 1.0, yd),
        "LLM": _E("大模型平台", 12.8, yu),
        "AM": _E("高德开放平台", 12.8, yd),
    }
    fl: list = []
    _pair(fl, "PU", "S0", "上报、反馈、\n路线请求、位置", "识别结果、\n可信度变化、\n路线、附近障碍", ob=dict(lab=(3.5, 4.35)), aim_b=(0, yu - cy))
    _pair(fl, "VL", "S0", "上线、心跳、\n接单、到达", "求助推送", aim_b=(0, yd - cy))
    _pair(fl, "S0", "LLM", "照片、分类表", "识别结果", aim_a=(0, yu - cy))
    _pair(fl, "S0", "AM", "地点关键词", "地点候选", dict(lab=(10.35, 6.1)), aim_a=(0, yd - cy))
    _pair(fl, "MG", "S0", "复核结论、派单、\n整改、验收", "复核队列、工单、\n统计报表", dict(t=0.4), dict(t=0.6))
    _pair(fl, "AS", "S0", "位置、\n求助、取消", "附近障碍、\n求助进度")
    return fk.dfd(path, nodes, fl)


@fig("3-6")
def f3_6(path: Path):
    # P2、P3、P4 围成三角形，D4 在三角形里；D5、D6 在三角形外侧；公众用户在左、管理端用户在右。
    # D2 画了两次（右下角是重复的那个），避免统计（加工 5）的连线穿过中间
    xb, xc = 5.0, 10.0
    y1, y2, y3, y4, y5 = 2.8, 5.8, 8.8, 12.0, 15.2
    pu_y, mg_y = (y1 + y3) / 2, (y2 + y5) / 2
    nodes = {
        "LLM": _E("大模型平台", xb, 0.4),
        "PU": _E("公众用户", 1.0, pu_y, h=y3 - y1 + 1.0),
        "P1": _P("1 上报与\n识别", xb, y1),
        "D1": _S("D1", "照片", xc, y1),
        "D2": _S("D2", "上报", xb, y2),
        "D5": _S("D5", "复核\n任务", 7.0, y2 - 1.2),
        "P3": _P("3 人工\n复核", xc, y2),
        "P2": _P("2 关联与\n融合", xb, y3),
        "D4": _S("D4", "信誉", 7.5, y3),
        "D3": _S("D3", "事件与\n证据", xb - 0.8, y4 + 0.6),
        "D6": _S("D6", "工单", 6.6, y4 + 0.6),
        "P4": _P("4 工单\n处置", xc, y4),
        "D2b": _S("D2", "上报", 7.2, y5, dup=True),
        "P5": _P("5 统计", xc, y5),
        "MG": _E("管理端\n用户", 13.4, mg_y, h=y5 - y2 + 1.0),
    }
    fl: list = []
    _pair(fl, "P1", "LLM", "照片、分类表", "识别结果")
    _pair(fl, "PU", "P1", "上报草稿", "识别结果", aim_a=(0, y1 - pu_y))
    _pair(fl, "PU", "P2", "上报提交、\n反馈", "可信度变化", aim_a=(0, y3 - pu_y))
    fl.append(("P1", "D1", "原图、打码图", {}))
    fl.append(("P1", "D2", "草稿、\n识别结果", {}))
    fl.append(("D2", "P2", "待融合\n的上报", {}))
    fl.append(("D1", "P3", "打码图、\n原图链接", {}))
    fl.append(("P2", "D5", None, {}))
    fl.append(("D5", "P3", None, {}))
    fl.append(("P3", "P2", "复核证据", {}))
    fl.append(("P3", "D4", "信誉回写", {}))
    fl.append(("D4", "P2", None, {}))
    fl.append(("P4", "D4", "信誉回写", {}))
    fl.append(("P4", "P2", "验收证据", {}))
    fl.append(("P2", "D6", "新工单", {}))
    fl.append(("P4", "D6", "工单状态", dict(both=True)))
    fl.append(("P2", "D3", None, dict(both=True, bx=0.8)))
    _pair(fl, "MG", "P3", "复核结论", "复核队列", aim_a=(0, y2 - mg_y))
    _pair(fl, "MG", "P4", "派单、\n整改、\n验收", "工单", aim_a=(0, y4 - mg_y))
    fl.append(("P5", "MG", "统计报表", dict(by=y5 - mg_y)))
    fl.append(("D3", "P5", None, {}))
    fl.append(("D6", "P5", None, {}))
    fl.append(("D2b", "P5", None, {}))
    return fk.dfd(path, nodes, fl)


@fig("3-7")
def f3_7(path: Path):
    y6, y7, y8 = 2.6, 7.4, 9.9
    pu_y, as_y = (y6 + y7) / 2, (y7 + y8) / 2
    nodes = {
        "D7": _S("D7", "路网与绕行记录", 6.4, 0.35),
        "PU": _E("公众用户", 1.0, pu_y, h=y7 - y6 + 1.0),
        "P6": _P("6 路线\n规划", 6.4, y6),
        "AM": _E("高德开放平台", 11.8, y6),
        "D3": _S("D3", "事件与证据", 6.4, (y6 + y7) / 2),
        "P7": _P("7 附近\n查询", 6.4, y7),
        "AS": _E("受助者", 11.8, as_y, h=y8 - y7 + 1.0),
        "P8": _P("8 求助\n匹配", 6.4, y8),
        "VL": _E("志愿者", 1.0, y8),
        "D8": _S("D8", "在线状态与\n共享位置", 3.0, 12.6),
        "D9": _S("D9", "求助", 9.8, 12.6),
    }
    fl: list = []
    _pair(fl, "PU", "P6", "路线请求", "路线", aim_a=(0, y6 - pu_y))
    _pair(fl, "P6", "AM", "地点关键词", "地点候选")
    _pair(fl, "D7", "P6", "路网", "绕行记录")
    fl.append(("D3", "P6", "活事件", {}))
    fl.append(("D3", "P7", "附近的活事件", {}))
    _pair(fl, "PU", "P7", "位置", "附近障碍", aim_a=(0, y7 - pu_y))
    _pair(fl, "AS", "P7", "位置", "附近障碍", aim_a=(0, y7 - as_y))
    _pair(fl, "AS", "P8", "求助、取消", "求助进度", aim_a=(0, y8 - as_y))
    _pair(fl, "VL", "P8", "上线、心跳、接单、到达", "求助推送")
    fl.append(("P8", "D8", "在线状态、\n共享位置", dict(both=True)))
    fl.append(("P8", "D9", "求助", dict(both=True)))
    return fk.dfd(path, nodes, fl)


@fig("3-1")
def f3_1(path: Path):
    """系统组成与外部接口：客户端在上，后端（内含融合引擎）居中，AI 服务和存储在下，外部服务靠右。"""
    g = fk.Flow()
    yc, ys, ya, yd = 0.55, 3.125, 5.1, 7.3
    xe = 12.64
    g.n("U", "UniApp 移动端<br/>H5 + 微信小程序", "proc", x=1.85, y=yc, w=3.3, h=0.95)
    g.n("H", "鸿蒙端", "proc", x=5.0, y=yc, w=1.8, h=0.95)
    g.n("W", "Web 管理端", "proc", x=7.6, y=yc, w=2.6, h=0.95)
    g.n("AM", "高德开放平台", "proc", x=xe, y=yc, w=2.9, h=0.95)
    g.n("S", "", "proc", x=4.65, y=ys, w=8.9, h=1.85)
    g.label(4.65, ys - 0.62, "后端服务（Spring Boot）")
    g.n("F", "融合引擎（fusion-core）", "proc", x=4.65, y=ys + 0.3, w=4.6, h=0.7)
    g.n("A", "AI 服务<br/>识别、打码、去重", "proc", x=7.2, y=ya, w=3.54, h=0.95)
    g.n("LLM", "大模型平台<br/>千问、豆包、智谱", "proc", x=xe, y=ya, w=3.54, h=0.95)
    g.n("R", "Redis", "db", x=1.2, y=yd, w=1.5, h=2.0)
    g.n("O", "对象存储<br/>S3 协议", "db", x=3.9, y=yd, w=2.0, h=2.0)
    g.n("PG", "PostgreSQL<br/>PostGIS<br/>pgRouting", "db", x=7.2, y=yd, w=2.4, h=2.0)
    g.n("OSM", "OpenStreetMap", "proc", x=xe, y=yd, w=2.98, h=0.95)
    sx = 4.65
    g.e("U", "S", "REST +<br/>WebSocket", s="B", t="T", toff=1.85 - sx, lpos=(2.85, 1.61))
    g.e("H", "S", "REST +<br/>WebSocket", s="B", t="T", toff=5.0 - sx, lpos=(6.0, 1.61))
    g.e("W", "S", "REST", s="B", t="T", toff=7.6 - sx, lpos=(8.05, 1.61))
    g.e("S", "A", "HTTP", s="B", t="T", soff=7.2 - sx, lpos=(7.75, 4.36))
    g.e("A", "LLM", "OpenAI<br/>兼容接口", s="R", t="L", lpos=(9.92, 4.55))
    g.e("S", "LLM", "直连（降级）", s="R", t="T", soff=0.55, toff=11.6 - xe, dash=True, lpos=(10.35, 3.36))
    g.e("S", "AM", "地点搜索", s="R", t="B", soff=-0.55, lpos=(10.35, 2.27))
    g.e("W", "AM", "底图", s="R", t="L", dash=True, lpos=(10.05, 0.3))
    g.e("U", "AM", "H5 底图", s="T", t="T", dash=True, mid=-0.45, lpos=(7.0, -0.7))
    ybus = 5.95
    g.e("S", "R", s="B", t="T", soff=1.2 - sx)
    g.e("S", "O", s="B", t="T", soff=1.2 - sx, via=[(1.2, ybus), (3.9, ybus)])
    g.e("S", "PG", s="B", t="T", soff=1.2 - sx, via=[(1.2, ybus), (7.2, ybus)])
    g.e("OSM", "PG", "离线导入<br/>路网", s="L", t="R", dash=True)
    return g.render(path)
