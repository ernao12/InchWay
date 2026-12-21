"""第 4 章插图：大模型应用架构（按 GB/T 1526 流程图画）。"""

from __future__ import annotations

from pathlib import Path

import figkit as fk

FIGS: dict = {}


def fig(num: str):
    def deco(fn):
        FIGS[num] = fn
        return fn
    return deco


@fig("4-1")
def f4_1(path: Path):
    g = fk.Flow(cols=[3.85, 10.75], rowgap=0.5)
    W = 7.4
    main = [
        ("A", "UniApp 随手拍：上传原图", "io"),
        ("B", "后端：建草稿，原图进私有桶", "proc"),
        ("C", "后台线程：ReportAiProcessor", "proc"),
        ("D", "AI 网关的模式", "dec"),
        ("E", "Python AI 服务 /v1/recognize", "dpro"),
        ("E1", "按 EXIF 转正、长边缩到 1280", "proc"),
        ("E2", "YuNet 人脸打码、去掉位置信息、算 pHash", "proc"),
        ("E3", "提示词注入分类字典，调用默认模型<br/>（关掉深度思考，temperature 0.1）", "proc"),
        ("E4", "宽松解析成结构化结果", "proc"),
        ("G", "自报概率：有障碍时 p = confidence，<br/>无障碍时 p = 1 − confidence", "proc"),
        ("H", "置信度校准：按模型查保序回归表，得到 a", "proc"),
        ("I", "用户确认提交：时空关联，<br/>归入已有事件或新建", "proc"),
        ("J", "融合引擎：按信誉、多样性、时效合成可信度", "proc"),
    ]
    for r, (i, t, sh) in enumerate(main):
        kw = {} if sh in ("dec", "io") else dict(w=W, maxw=W - 0.4)
        g.n(i, t, sh, 0, r, **kw)
    g.n("F", "后端直连大模型", "proc", 1, 6, w=3.0)
    g.n("K", "标为识别失败：<br/>用户照样能提交，<br/>提交后先进人工复核", "proc", 1, 11, w=3.9)
    for a, b in (("A", "B"), ("B", "C"), ("C", "D"), ("E", "E1"), ("E1", "E2"), ("E2", "E3"), ("E3", "E4"),
                 ("E4", "G"), ("G", "H"), ("H", "I"), ("I", "J")):
        g.e(a, b)
    g.e("D", "E", "python / auto", lpos=lambda f: (f.X("D") + 0.15 + fk.tw("python / auto") / 2,
                                                   (f.Y("D") + f.nodes["D"].h / 2 + f.Y("E") - f.nodes["E"].h / 2) / 2))
    g.e("D", "F", "direct", s="R", t="T", toff=0.45, lpos="h-above")
    g.e("E", "F", "失败或熔断，<br/>且模式为 auto", s="R", t="T", toff=-0.45, lpos="h-above")
    g.e("F", "G", s="B", t="R")
    g.e("C", "K", "都失败", s="R", t="R", mid=13.05, lpos="h-above")
    g.e("K", "I", s="L", t="R")
    return g.render(path)
