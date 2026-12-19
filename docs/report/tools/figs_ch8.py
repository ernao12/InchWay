"""第 8 章插图：部署图（UML 结点画成立体方框）。"""

from __future__ import annotations

from pathlib import Path

import figkit as fk

FIGS: dict = {}


def fig(num: str):
    def deco(fn):
        FIGS[num] = fn
        return fn
    return deco


@fig("8-1")
def f8_1(path: Path):
    g = fk.Flow()
    yc, yb, yd = 0.6, 3.3, 6.4
    xe = 12.75
    # 客户端设备
    g.n("W", "浏览器<br/>Web 管理端", "box3d", x=1.7, y=yc, w=3.0, h=0.95)
    g.n("U", "UniApp<br/>微信小程序 / H5", "box3d", x=5.3, y=yc, w=3.1, h=0.95)
    g.n("H", "鸿蒙手机或模拟器<br/>鸿蒙端 HAP", "box3d", x=9.0, y=yc, w=3.1, h=0.95)
    g.n("M", "高德开放平台", "proc", x=xe, y=yc, w=2.6, h=0.95)
    # 服务端结点：后端 jar 直接运行，其余服务由 Docker Compose 启动
    g.n("SRV", "", "box3d", x=5.3, y=5.125, w=10.2, h=5.65)
    g.label(0.35, 2.4, "服务端", ha="left", va="top")
    g.n("B", "后端（Spring Boot jar）<br/>REST + WebSocket", "proc", x=5.3, y=yb, w=4.6, h=0.95)
    g.n("DC", "", "proc", x=5.3, y=6.15, w=9.7, h=3.1, dash=True)
    g.label(10.05, 7.62, "Docker Compose", ha="right", va="bottom")
    g.n("P", "PostgreSQL<br/>PostGIS<br/>pgRouting", "db", x=1.6, y=yd, w=2.4, h=2.0)
    g.n("R", "Redis", "db", x=3.75, y=yd, w=1.5, h=2.0)
    g.n("S", "RustFS<br/>S3 协议", "db", x=5.65, y=yd, w=1.8, h=2.0)
    g.n("A", "Python AI 服务<br/>FastAPI", "proc", x=8.4, y=yd, w=3.0, h=0.95)
    g.n("L", "大模型平台<br/>百炼、方舟、智谱", "proc", x=xe, y=yd, w=3.3, h=0.95)
    # 客户端经同一条干线连到后端
    ybus = 1.8
    g.e("W", "B", s="B", t="T", via=[(1.7, ybus), (5.3, ybus)])
    g.e("U", "B", s="B", t="T")
    g.e("H", "B", s="B", t="T", via=[(9.0, ybus), (5.3, ybus)])
    g.label(7.15, 1.43, "HTTPS / WebSocket")
    # 后端到存储
    ys = 4.25
    for i, x in (("P", 1.6), ("R", 3.75), ("S", 5.65)):
        g.e("B", i, s="B", t="T", soff=4.3 - 5.3, via=[(4.3, ys), (x, ys)])
    g.e("B", "A", "识别", s="B", t="T", soff=1.6, mid=4.35, lpos="h-above")
    g.e("A", "L", s="R", t="L")
    g.e("B", "L", "自动模式下<br/>直连兜底", s="R", t="T", soff=0.25, toff=11.7 - xe, dash=True,
        lpos=(11.8 + fk.tw("自动模式下") / 2, 4.74))
    g.e("B", "M", "地点搜索", s="R", t="B", soff=-0.25, lpos=(12.65 - fk.tw("地点搜索") / 2, 2.06))
    g.e("W", "M", s="T", t="T", mid=-0.5)
    g.e("U", "M", "地图瓦片", s="T", t="T", mid=-0.5, lpos=(10.8, -0.75))
    return g.render(path)
