"""第 5 章插图：系统架构图、功能结构图、模块依赖图、跨端交互时序图、运行模块组合图。"""

from __future__ import annotations

from pathlib import Path

import figkit as fk
from figs_seq_src import SEQ_SRC

FIGS: dict = {}


def fig(num: str):
    def deco(fn):
        FIGS[num] = fn
        return fn
    return deco


def part(path: Path, k: int) -> Path:
    return path if k == 1 else path.with_name(f"{path.stem}-{k}{path.suffix}")


# ---------------------------------------------------------------------------
# 图 5-1 系统架构图：左栏层名，右侧各层组件；业务层用竖排文字框（同模板图 5-1）
# ---------------------------------------------------------------------------

def _box_row(sc: fk.Scene, texts: list[str], x0: float, x1: float, y: float, gaps: list[float] | None = None,
             arrows: list[int] = ()) -> float:
    """在 [x0, x1] 里等宽排一行框，返回行高。arrows 里的序号 i 表示第 i 个框画箭头指向第 i+1 个框。"""
    n = len(texts)
    gaps = gaps or [0.3] * (n - 1)
    avail = x1 - x0 - sum(gaps)
    nat = [fk.lines_w(t.split("\n")) + 0.4 for t in texts]       # 不折行时的宽度
    if sum(nat) <= avail:                                        # 放得下：多余的宽度平分
        ws = [w + (avail - sum(nat)) / n for w in nat]
    else:                                                        # 放不下：先压最宽的框（注水法求上限），再折行
        lo, hi = 0.0, max(nat)
        for _ in range(40):
            c = (lo + hi) / 2
            lo, hi = (c, hi) if sum(min(w, c) for w in nat) < avail else (lo, c)
        ws = [min(w, lo) for w in nat]
        ws = [w + (avail - sum(ws)) / n for w in ws]
    wrapped = [fk.wrap_balanced(t, w - 0.3) for t, w in zip(texts, ws)]
    h = max(len(w) for w in wrapped) * fk.LH + 0.32
    x = x0
    for i, (lines, bw) in enumerate(zip(wrapped, ws)):
        sc.rect(x + bw / 2, y + h / 2, bw, h)
        sc.text(x + bw / 2, y + h / 2, "\n".join(lines))
        if i in arrows:
            sc.line([(x + bw, y + h / 2), (x + bw + gaps[i], y + h / 2)], end="fill")
        x += bw + (gaps[i] if i < n - 1 else 0)
    return h


@fig("5-1")
def f5_1(path: Path):
    sc = fk.Scene()
    W, LC = 14.3, 2.0          # 总宽、左栏宽
    il, ir = LC + 0.3, W - 0.3  # 每层里组件的左右边界
    rows: list[tuple[str, float, float]] = []
    y = 0.0

    def layer(name: str, draw) -> None:
        nonlocal y
        top = y
        h = draw(top + 0.3) + 0.6
        rows.append((name, top, h))
        y = top + h

    layer("表现层", lambda t: _box_row(sc, ["Web 管理端\nVue 3 + Element Plus + 高德", "UniApp 移动端\nH5 + 微信小程序",
                                          "鸿蒙端\nArkTS"], il, ir, t))
    layer("接入层", lambda t: _box_row(sc, ["REST /api/v1\n统一响应、\n错误码、追踪号", "WebSocket /ws\n求助推送",
                                          "鉴权\n角色 +\n数据范围", "坐标转换\nGCJ-02 与\nWGS-84"], il, ir, t))

    mods = [("M01", "账号权限与系统配置"), ("M02", "随手拍上报"), ("M03", "AI识别与隐私打码"), ("M04", "可信度融合"),
            ("M05", "人工复核"), ("M06", "障碍地图与详情"), ("M07", "画像路线"), ("M08", "整改工单"),
            ("M09", "志愿者与求助"), ("M10", "统计看板"), ("M11", "鸿蒙出行预警")]

    def biz(t: float) -> float:
        head = "Spring Boot 模块化单体"
        hw = fk.tw(head) + 0.8
        hh = fk.LH + 0.32
        cx = (il + ir) / 2
        sc.rect(cx, t + hh / 2, hw, hh)
        sc.text(cx, t + hh / 2, head)
        ft = t + hh + 0.35                      # 模块外框
        fl, fr = il + 0.2, ir - 0.2
        gap = 0.16
        bw = (fr - fl - 0.4 - gap * (len(mods) - 1)) / len(mods)
        bh = max(len(n) for _, n in mods) * fk.LH + fk.LH + 0.45
        sc.rect(cx, ft + (bh + 0.4) / 2, fr - fl, bh + 0.4, fill="none")
        x = fl + 0.2
        for code, name in mods:
            bx = x + bw / 2
            sc.rect(bx, ft + 0.2 + bh / 2, bw, bh)
            sc.text(bx, ft + 0.2 + 0.14 + fk.LH / 2, code)
            sc.vtext(bx, ft + 0.2 + 0.14 + fk.LH + 0.08 + len(name) * fk.LH / 2, name)
            x += bw + gap
        return hh + 0.35 + bh + 0.4

    layer("业务层", biz)
    layer("核心层", lambda t: _box_row(sc, ["fusion-core\n证据融合、衰减、\n迟滞阈值、信誉",
                                          "inchway-common\n统一响应、错误码、\n坐标转换"], il, ir, t, gaps=[1.0]))
    layer("数据与外部\n服务层", lambda t: _box_row(sc, ["PostgreSQL\nPostGIS +\npgRouting", "Redis", "对象存储\nS3 协议",
                                                  "AI 服务\nFastAPI", "大模型\n平台", "高德\nWeb 服务"], il, ir, t,
                                                 gaps=[0.2, 0.2, 0.2, 0.5, 0.2], arrows=[3]))
    sc.rect(W / 2, y / 2, W, y, fill="none")
    sc.line([(LC, 0), (LC, y)])
    for name, top, h in rows:
        if top > 0:
            sc.line([(0, top), (W, top)])
        sc.text(LC / 2, top + h / 2, name)
    return sc.render(path)


# ---------------------------------------------------------------------------
# 图 5-2 系统功能结构图：从左到右的树，根结点竖排，结点之间用总线连接（同模板图 5-2）
# ---------------------------------------------------------------------------

TREE = [
    ("M01 账号、权限与系统配置", ["登录与会话", "角色与数据范围", "账号角色管理", "演示时钟", "分类字典与审计", "*参数配置",
                         "敏感信息的单独同意"]),
    ("M02 随手拍上报", ["拍照建草稿", "确认与修正 AI 结论", "位置校正", "我的上报与上报进度", "*手机测坡"]),
    ("M03 AI 识别与隐私打码", ["多平台识别", "结构化输出校验", "人脸打码与去 EXIF", "感知哈希", "降级与熔断"]),
    ("M04 可信度融合", ["时空关联与去重", "证据融合", "衰减与状态跃迁", "上报者信誉", "“还在吗？”反馈", "*主动求证"]),
    ("M05 人工复核", ["复核队列与优先级", "复核详情与相似图片", "通过、驳回、合并", "申请看原图与审计"]),
    ("M06 障碍地图与详情", ["管理端事件地图", "可信度时间线", "公众附近障碍", "*大屏"]),
    ("M07 画像路线", ["画像路由与最短路对比", "地铁出入口推荐", "地点搜索", "试点路网生成与核对", "帮助绕行记录"]),
    ("M08 整改工单", ["自动建单与派单", "接单、退回、整改", "验收与超时标记", "*督办与责任区管理"]),
    ("M09 志愿者与求助", ["志愿者申请与审核", "上线与心跳", "求助广播与接单", "位置共享与到达", "结束与取消"]),
    ("M10 统计看板", ["KPI 与趋势", "类型分布与蜂窝聚合", "反复点位与合规统计", "*报表导出"]),
    ("M11 鸿蒙出行预警", ["语音优先首页", "前方障碍预警", "锁屏持续提示", "轨迹回放", "播报与振动偏好", "盲道偏离提醒",
                     "红绿灯辅助", "紧急联系人"]),
]


def _tree(path: Path, mods) -> tuple[float, float]:
    sc = fk.Scene()
    LEAF_H, LEAF_GAP, MOD_GAP = fk.LH + 0.24, 0.12, 0.3
    leaf_w = max(fk.tw(t.lstrip("*")) for _, ls in TREE for t in ls) + 0.4
    mod_w = max(fk.tw(m) for m, _ in TREE) + 0.4
    root_w = fk.tw("国") + 0.44
    x_root, x_mod = 0.0, root_w + 1.0
    x_leaf = x_mod + mod_w + 0.9
    y = 0.0
    mod_ys = []
    for mname, leaves in mods:
        ys = []
        for t in leaves:
            cy = y + LEAF_H / 2
            dashed = t.startswith("*")
            sc.rect(x_leaf + leaf_w / 2, cy, leaf_w, LEAF_H, dash=dashed)
            sc.text(x_leaf + leaf_w / 2, cy, t.lstrip("*"))
            ys.append(cy)
            y += LEAF_H + LEAF_GAP
        my = (ys[0] + ys[-1]) / 2
        mod_ys.append(my)
        sc.rect(x_mod + mod_w / 2, my, mod_w, LEAF_H)
        sc.text(x_mod + mod_w / 2, my, mname)
        bx = x_mod + mod_w + 0.45            # 模块到功能的总线
        sc.line([(x_mod + mod_w, my), (bx, my)])
        sc.line([(bx, ys[0]), (bx, ys[-1])])
        for cy in ys:
            sc.line([(bx, cy), (x_leaf, cy)])
        y += MOD_GAP - LEAF_GAP
    total = y - MOD_GAP
    root_h = min(total, max(fk.LH * 6 + 0.4, total * 0.7))
    ry = total / 2
    sc.rect(x_root + root_w / 2, ry, root_w, root_h)
    sc.vtext(x_root + root_w / 2, ry, "寸步无碍平台")
    bx = root_w + 0.5                         # 根到模块的总线
    sc.line([(root_w, ry), (bx, ry)])
    sc.line([(bx, min(mod_ys + [ry])), (bx, max(mod_ys + [ry]))])
    for my in mod_ys:
        sc.line([(bx, my), (x_mod, my)])
    return sc.render(path)


@fig("5-2")
def f5_2(path: Path):
    return [_tree(part(path, 1), TREE[:4]), _tree(part(path, 2), TREE[4:8]), _tree(part(path, 3), TREE[8:])]


# ---------------------------------------------------------------------------
# 图 5-3 业务模块之间的依赖
# ---------------------------------------------------------------------------

@fig("5-3")
def f5_3(path: Path):
    g = fk.Flow(colgap=2.6, rowgap=0.9)
    for i, (nid, t, c, r) in enumerate([("M01", "M01<br/>账号、权限与系统配置", 0, 0), ("M02", "M02<br/>随手拍上报", 0, 1),
                                         ("M03", "M03<br/>AI 识别与隐私打码", 0, 2), ("M09", "M09<br/>志愿者与求助", 0, 3),
                                         ("M05", "M05<br/>人工复核", 1, 0), ("M04", "M04<br/>可信度融合", 1, 1),
                                         ("M08", "M08<br/>整改工单", 1, 2), ("M06", "M06<br/>障碍地图与详情", 2, 0),
                                         ("M07", "M07<br/>画像路线", 2, 1), ("M11", "M11<br/>鸿蒙出行预警", 2, 2),
                                         ("M10", "M10<br/>统计看板", 2, 3)]):
        g.n(nid, t, "proc", c, r, maxw=2.6)
    g.e("M01", "M02", "鉴权、时钟", dash=True, lpos="v-right")
    g.e("M02", "M03", "识别", lpos="v-right")
    g.e("M02", "M04", "提交、关联", lpos="h-above")
    g.e("M04", "M05", "命中复核条件", s="T", t="B", soff=-0.35, toff=-0.35, lpos="v-left")
    g.e("M05", "M04", "复核证据", s="B", t="T", soff=0.35, toff=0.35, lpos="v-right")
    g.e("M04", "M08", "生效且严重度 ≥ 3", s="B", t="T", soff=-0.35, toff=-0.35, lpos="v-left")
    g.e("M08", "M04", "验收证据", s="T", t="B", soff=0.35, toff=0.35, lpos="v-right")
    bus = lambda f: f.right(["M04"]) + 1.0  # noqa: E731
    for tgt, lab in (("M06", "活事件、<br/>可信度"), ("M07", "活事件、<br/>可信度"), ("M11", "活事件"), ("M10", None)):
        toff = -0.15 if tgt == "M10" else 0.0
        g.e("M04", tgt, lab, s="R", t="L", toff=toff, mid=bus,
            lpos=(lambda tg, k: (lambda f: ((bus(f) + f.left([tg])) / 2, f.Y(tg) - 0.06 - k * fk.LH / 2)))(tgt, 2 if lab and "<br/>" in lab else 1))
    g.e("M08", "M10", s="B", t="L", toff=0.15)
    return g.render(path)


@fig("5-4")
def f5_4(path: Path):
    return fk.sequence(SEQ_SRC["5-4"], path)


# ---------------------------------------------------------------------------
# 图 5-5 运行模块组合
# ---------------------------------------------------------------------------

@fig("5-5")
def f5_5(path: Path):
    g = fk.Flow(colgap=0.45, rowgap=0.9)
    g.n("WEB", "Web 管理端<br/>:15173", "proc", 0, 0)
    g.n("H5", "UniApp H5<br/>:15174", "proc", 1, 0)
    g.n("WX", "微信开发者工具", "proc", 2, 0, maxw=2.4)
    g.n("EMU", "鸿蒙模拟器<br/>端口转发到 18080", "proc", 3, 0)
    g.n("BE", "后端（Spring Boot）<br/>:18080", "proc", 1.5, 1)
    g.n("PG", "PostgreSQL<br/>:15432", "db", 0, 2)
    g.n("RD", "Redis<br/>:16379", "db", 1, 2)
    g.n("S3", "RustFS<br/>:19000", "db", 2, 2)
    g.n("AIS", "AI 服务<br/>:18000", "proc", 3, 2)
    g.n("CLOUD", "大模型平台、高德", "proc", 3, 3)
    for c in ("WEB", "H5", "WX", "EMU"):
        g.e(c, "BE", s="B", t="T")
    for d in ("PG", "RD", "S3", "AIS"):
        g.e("BE", d, s="B", t="T")
    g.e("AIS", "S3", s="L", t="R")
    g.e("AIS", "CLOUD", s="B", t="T")
    g.e("BE", "CLOUD", s="R", t="R", mid=lambda f: f.right(["AIS", "EMU"]) + 0.75)
    g.group(["WEB", "H5", "WX", "EMU", "BE", "PG", "RD", "S3", "AIS"], "开发电脑", pad=0.3, extra=(0, 0, 0, 0.15))
    g.group(["PG", "RD", "S3", "AIS"], "Docker Compose", pad=0.18, title_pos="bottom-left")
    return g.render(path)
