"""生成答辩 PPT 初稿：docs/report/defense/inchway-defense-draft.pptx（结构按规划 §13.3）。

数字都取自报告正文和实验结果，每页的讲稿里写了出处；截图和图表直接引用仓库里的文件。
只用 python-pptx（负责人本机的 conda 环境里已有），不需要下载：

    python -I -X utf8 docs/report/tools/make_slides.py

做法：16:9 画布；主题色和字体写进主题（墨色为主、盲道黄强调、青色表示数据和 AI）；
标题都用版式里的标题占位符（读屏和大纲视图能认出标题）；页码和盲道点阵放在版式上；
装饰图形标记为“装饰性”，图片都写了替代文字；分 4 节，方便在 PowerPoint 里整节调整。
"""

from __future__ import annotations

import math
import re
import uuid
from pathlib import Path

from lxml import etree
from PIL import Image
from pptx import Presentation
from pptx.chart.data import XyChartData
from pptx.dml.color import RGBColor
from pptx.enum.chart import XL_CHART_TYPE, XL_LEGEND_POSITION, XL_MARKER_STYLE
from pptx.enum.dml import MSO_LINE_DASH_STYLE, MSO_THEME_COLOR
from pptx.enum.shapes import MSO_CONNECTOR, MSO_SHAPE
from pptx.enum.text import MSO_ANCHOR, MSO_AUTO_SIZE, PP_ALIGN
from pptx.opc.constants import RELATIONSHIP_TYPE as RT
from pptx.oxml.ns import qn
from pptx.shapes.shapetree import SlideShapes
from pptx.util import Inches, Pt

REPO = Path(__file__).resolve().parents[3]
OUT = REPO / "docs" / "report" / "defense" / "inchway-defense-draft.pptx"
SHOT = REPO / "docs" / "report" / "images" / "ch8"
EXP = REPO / "ml" / "reports"

A_NS = "http://schemas.openxmlformats.org/drawingml/2006/main"
P14_NS = "http://schemas.microsoft.com/office/powerpoint/2010/main"
ADEC_NS = "http://schemas.microsoft.com/office/drawing/2017/decorative"

# 主题色：墨色和深石板蓝为主，盲道黄是唯一的强调色，青色表示数据和 AI，红绿只表示失效和生效
THEME = {
    "dk1": "1F2933",  # 正文墨色
    "lt1": "FFFFFF",
    "dk2": "243B53",  # 深石板蓝：封面、结尾、后端方框
    "lt2": "EEF2F6",  # 卡片底色
    "accent1": "F2B705",  # 盲道黄
    "accent2": "127C71",  # 青：数据、AI
    "accent3": "B83A2E",  # 红：问题、失效
    "accent4": "52606D",  # 石板灰：说明文字
    "accent5": "3B7A1E",  # 绿：生效、通过
    "accent6": "9AA5B1",  # 浅灰：辅助线
    "hlink": "127C71",
    "folHlink": "52606D",
}
COLOR = {
    "tx1": MSO_THEME_COLOR.TEXT_1,
    "tx2": MSO_THEME_COLOR.TEXT_2,
    "bg1": MSO_THEME_COLOR.BACKGROUND_1,
    "bg2": MSO_THEME_COLOR.BACKGROUND_2,
    "accent1": MSO_THEME_COLOR.ACCENT_1,
    "accent2": MSO_THEME_COLOR.ACCENT_2,
    "accent3": MSO_THEME_COLOR.ACCENT_3,
    "accent4": MSO_THEME_COLOR.ACCENT_4,
    "accent5": MSO_THEME_COLOR.ACCENT_5,
    "accent6": MSO_THEME_COLOR.ACCENT_6,
}
MATH_FONT = "Cambria Math"


# ---------------------------------------------------------------- 主题、版式


def set_theme(prs: Presentation) -> None:
    part = prs.slide_master.part.part_related_by(RT.THEME)
    root = etree.fromstring(part.blob)
    ns = {"a": A_NS}
    scheme = root.find(".//a:clrScheme", ns)
    scheme.set("name", "InchWay")
    for tag, hexv in THEME.items():
        el = scheme.find(f"a:{tag}", ns)
        for child in list(el):
            el.remove(child)
        etree.SubElement(el, f"{{{A_NS}}}srgbClr").set("val", hexv)
    fonts = root.find(".//a:fontScheme", ns)
    fonts.set("name", "InchWay")
    for which in ("majorFont", "minorFont"):
        f = fonts.find(f"a:{which}", ns)
        f.find("a:latin", ns).set("typeface", "Arial")
        f.find("a:ea", ns).set("typeface", "Microsoft YaHei")
        for font in f.findall("a:font", ns):
            if font.get("script") in ("Hans", "Hant"):
                font.set("typeface", "Microsoft YaHei")
    root.set("name", "InchWay")
    part._blob = etree.tostring(root, xml_declaration=True, encoding="UTF-8", standalone=True)


def set_title_style(prs: Presentation) -> None:
    """母版标题：左对齐、36 磅、加粗、墨色。"""
    tx = prs.slide_master._element.find(qn("p:txStyles"))
    lvl1 = tx.find(qn("p:titleStyle")).find(qn("a:lvl1pPr"))
    lvl1.set("algn", "l")
    d = lvl1.find(qn("a:defRPr"))
    d.set("sz", "3600")
    d.set("b", "1")


def place(shape, x: float, y: float, w: float, h: float) -> None:
    shape.left, shape.top, shape.width, shape.height = Inches(x), Inches(y), Inches(w), Inches(h)


def decorative(shape) -> None:
    """标记为装饰性图形：读屏跳过。"""
    cnv = shape._element.find(".//" + qn("p:cNvPr"))
    ext_lst = cnv.find(qn("a:extLst"))
    if ext_lst is None:
        ext_lst = etree.SubElement(cnv, qn("a:extLst"))
    ext = etree.SubElement(ext_lst, qn("a:ext"))
    ext.set("uri", "{C183D7F6-B498-43B3-948B-1728B52AA6E4}")
    etree.SubElement(ext, f"{{{ADEC_NS}}}decorative", nsmap={"adec": ADEC_NS}).set("val", "1")


def dot_grid(shapes, x: float, y: float, n: int, d: float, gap: float, color: str, name: str):
    """盲道提示砖上的圆点：全片的视觉母题。"""
    grp = shapes.add_group_shape()
    for i in range(n):
        for j in range(n):
            c = grp.shapes.add_shape(
                MSO_SHAPE.OVAL, Inches(x + j * (d + gap)), Inches(y + i * (d + gap)), Inches(d), Inches(d)
            )
            c.fill.solid()
            c.fill.fore_color.theme_color = COLOR[color]
            c.line.fill.background()
            c.shadow.inherit = False
            decorative(c)
    grp.name = name
    decorative(grp)
    return grp


def setup_layouts(prs: Presentation):
    lay_title, lay_only = prs.slide_layouts[0], prs.slide_layouts[5]
    for ph in lay_title.placeholders:
        if ph.placeholder_format.idx == 0:
            place(ph, 0.8, 1.75, 7.6, 1.45)
        elif ph.placeholder_format.idx == 1:
            place(ph, 0.8, 3.25, 7.6, 1.0)
        else:
            place(ph, 0.8, 7.0, 2.0, 0.3)
    for ph in lay_only.placeholders:
        if ph.placeholder_format.idx == 0:
            place(ph, 1.1, 0.38, 11.65, 0.9)
            ph.text_frame.vertical_anchor = MSO_ANCHOR.MIDDLE
        else:
            place(ph, 0.6, 7.0, 2.0, 0.3)
    # 版式上的页码和点阵：每页自动带上，改一处全片生效
    shapes = SlideShapes(lay_only.shapes._spTree, lay_only)
    dot_grid(shapes, 0.6, 0.66, 3, 0.085, 0.05, "accent1", "盲道点阵")
    tb = shapes.add_textbox(Inches(11.95), Inches(6.98), Inches(0.8), Inches(0.3))
    tb.name = "页码"
    tf = tb.text_frame
    tf.margin_left = tf.margin_right = tf.margin_top = tf.margin_bottom = 0
    p = tf.paragraphs[0]
    p.alignment = PP_ALIGN.RIGHT
    fld = etree.SubElement(p._p, qn("a:fld"))
    fld.set("id", "{8F6A1B5E-2C3D-4E5F-9A0B-1C2D3E4F5A6B}")
    fld.set("type", "slidenum")
    rpr = etree.SubElement(fld, qn("a:rPr"))
    rpr.set("lang", "zh-CN")
    rpr.set("sz", "1100")
    fill = etree.SubElement(rpr, qn("a:solidFill"))
    etree.SubElement(fill, qn("a:schemeClr")).set("val", "accent4")
    etree.SubElement(fld, qn("a:t")).text = "‹#›"
    return lay_title, lay_only


# ---------------------------------------------------------------- 文字和图形


_NB_AFTER = re.compile(r"(?<=[0-9A-Za-z%.)℃°]) (?=[一-鿿])")
_NB_BEFORE = re.compile(r"(?<=[一-鿿]) (?=[0-9A-Za-z(+−-])")


def nbsp(s: str) -> str:
    """中文和数字、字母之间的空格换成不换行空格：“2472 万”“C 口”不会被拆到两行。"""
    return _NB_BEFORE.sub("\u00a0", _NB_AFTER.sub("\u00a0", s))


def _runs(p, para: dict) -> None:
    """一段里的若干 run；run 可以带 sub / sup（下标、上标），没写的格式沿用段落的。

    每个 run 标成简体中文（lang=zh-CN），PowerPoint 才按中文的避头尾规则断行，标点不会落到行首。
    """
    for r in para.get("runs", [para]):
        run = p.add_run()
        run.text = nbsp(r["text"])
        rpr = run._r.get_or_add_rPr()
        rpr.set("lang", "zh-CN")
        rpr.set("altLang", "en-US")
        f = run.font
        f.size = Pt(r.get("size", para.get("size", 16)))
        f.bold = r.get("bold", para.get("bold", False))
        f.italic = r.get("italic", False)
        if r.get("font", para.get("font")):
            f.name = r.get("font", para.get("font"))
        f.color.theme_color = COLOR[r.get("color", para.get("color", "tx1"))]
        if r.get("sub"):
            run._r.get_or_add_rPr().set("baseline", "-25000")
        elif r.get("sup"):
            run._r.get_or_add_rPr().set("baseline", "30000")


def formula(*parts, size: int = 18, after: int = 4) -> dict:
    """公式段：字符串是正文，("_", x) 是下标，("^", x) 是上标。"""
    runs = []
    for part in parts:
        if isinstance(part, tuple):
            runs.append({"text": part[1], "sub": part[0] == "_", "sup": part[0] == "^"})
        else:
            runs.append({"text": part})
    return {"runs": runs, "size": size, "font": MATH_FONT, "color": "accent2", "after": after}


def _bullet(p, color: str = "accent2") -> None:
    ppr = p._p.get_or_add_pPr()
    ppr.set("marL", str(Inches(0.24)))
    ppr.set("indent", str(-Inches(0.24)))
    buclr = etree.SubElement(ppr, qn("a:buClr"))
    etree.SubElement(buclr, qn("a:schemeClr")).set("val", color)
    etree.SubElement(ppr, qn("a:buFont")).set("typeface", "Arial")
    etree.SubElement(ppr, qn("a:buChar")).set("char", "•")


def fill_text(tf, paras: list[dict], *, anchor=MSO_ANCHOR.TOP, margin: float = 0.0) -> None:
    tf.word_wrap = True
    tf.auto_size = MSO_AUTO_SIZE.NONE
    tf.vertical_anchor = anchor
    tf.margin_left = tf.margin_right = tf.margin_top = tf.margin_bottom = Inches(margin)
    for i, para in enumerate(paras):
        p = tf.paragraphs[0] if i == 0 else tf.add_paragraph()
        p.alignment = para.get("align", PP_ALIGN.LEFT)
        p.line_spacing = para.get("line", 1.1)
        if "after" in para:
            p.space_after = Pt(para["after"])
        if "before" in para:
            p.space_before = Pt(para["before"])
        if para.get("bullet"):
            _bullet(p)
        _runs(p, para)


def text(slide, x, y, w, h, paras, *, name: str, anchor=MSO_ANCHOR.TOP):
    tb = slide.shapes.add_textbox(Inches(x), Inches(y), Inches(w), Inches(h))
    tb.name = name
    fill_text(tb.text_frame, paras, anchor=anchor)
    return tb


def box(slide, x, y, w, h, *, fill="bg2", name: str, shape=MSO_SHAPE.ROUNDED_RECTANGLE, line=None, radius=0.06):
    s = slide.shapes.add_shape(shape, Inches(x), Inches(y), Inches(w), Inches(h))
    s.name = name
    s.fill.solid()
    s.fill.fore_color.theme_color = COLOR[fill]
    if line:
        s.line.color.theme_color = COLOR[line]
        s.line.width = Pt(1)
    else:
        s.line.fill.background()
    s.shadow.inherit = False
    if shape == MSO_SHAPE.ROUNDED_RECTANGLE:
        s.adjustments[0] = radius
    return s


def card(slide, x, y, w, h, paras, *, name: str, fill="bg2", margin=0.2, anchor=MSO_ANCHOR.TOP):
    s = box(slide, x, y, w, h, fill=fill, name=name)
    fill_text(s.text_frame, paras, anchor=anchor, margin=margin)
    return s


def badge(slide, x, y, label: str, *, d=0.5, fill="accent1", color="tx1", size=18, name: str):
    s = box(slide, x, y, d, d, fill=fill, name=name, shape=MSO_SHAPE.OVAL)
    fill_text(
        s.text_frame,
        [{"text": label, "size": size, "bold": True, "color": color, "align": PP_ALIGN.CENTER}],
        anchor=MSO_ANCHOR.MIDDLE,
    )
    return s


def arrow(slide, x1, y1, x2, y2, *, color="accent4", name: str, width=1.5):
    c = slide.shapes.add_connector(MSO_CONNECTOR.STRAIGHT, Inches(x1), Inches(y1), Inches(x2), Inches(y2))
    c.name = name
    c.line.color.theme_color = COLOR[color]
    c.line.width = Pt(width)
    ln = c.line._get_or_add_ln()
    etree.SubElement(ln, qn("a:tailEnd")).set("type", "triangle")
    return c


def picture(slide, path: Path, x, y, w, h, *, alt: str, name: str, border=True, align="center"):
    """按比例放进 (x, y, w, h) 的框里，水平居中（或靠左）、顶端对齐。"""
    iw, ih = Image.open(path).size
    scale = min(w / iw, h / ih)
    pw, ph = iw * scale, ih * scale
    px = x + (w - pw) / 2 if align == "center" else x
    pic = slide.shapes.add_picture(str(path), Inches(px), Inches(y), Inches(pw), Inches(ph))
    pic.name = name
    pic._element.nvPicPr.cNvPr.set("descr", alt)
    if border:
        pic.line.color.theme_color = COLOR["accent6"]
        pic.line.width = Pt(0.75)
    return pic


def stat(slide, x, y, w, h, value: str, label: str, *, name: str, color="accent2", vsize=40, fill="bg2", lsize=14):
    """数字卡：大号数字，下面是说明；说明里的换行符分成几段，自己决定在哪里断行。"""
    return card(
        slide,
        x,
        y,
        w,
        h,
        [
            {"text": value, "size": vsize, "bold": True, "color": color, "line": 1.0, "after": 4},
            *[{"text": line, "size": lsize, "color": "tx1"} for line in label.split("\n")],
        ],
        name=name,
        fill=fill,
        margin=0.2,
    )


def caption(slide, y, s: str, *, name="出处说明", h=0.4):
    return text(slide, 0.6, y, 11.2, h, [{"text": s, "size": 11, "color": "accent4"}], name=name)


def title(slide, s: str) -> None:
    tf = slide.shapes.title.text_frame
    tf.text = ""
    run = tf.paragraphs[0].add_run()
    run.text = nbsp(s)
    rpr = run._r.get_or_add_rPr()
    rpr.set("lang", "zh-CN")
    rpr.set("altLang", "en-US")


def notes(slide, s: str) -> None:
    slide.notes_slide.notes_text_frame.text = s


def dark(slide) -> None:
    bg = slide.background.fill
    bg.solid()
    bg.fore_color.theme_color = MSO_THEME_COLOR.TEXT_2


def paving_tile(slide, name: str) -> None:
    """封面和结尾右侧的“提示砖”：深灰方砖上 5×5 个黄点。"""
    tile = box(slide, 8.95, 1.45, 3.9, 3.9, fill="accent4", name=name + "底", radius=0.05)
    decorative(tile)
    dot_grid(slide.shapes, 9.25, 1.75, 5, 0.5, 0.25, "accent1", name)


# ---------------------------------------------------------------- 可信度曲线（式 2-2、2-3，表 4-5 的算例）


def logit(p: float) -> float:
    return math.log(p / (1 - p))


def sigmoid(x: float) -> float:
    return 1 / (1 + math.exp(-x))


PRIOR, HALF_LIFE_H = 0.3, 2.0  # A01 盲道被车辆占压：先验 0.3，半衰期 2 小时（附录 E）
P_FIRST, P_SECOND, T_SECOND_H = 0.706, 0.894, 1 / 3  # 表 4-5 的前两个算例
X_MAX_H = 6.5  # 横轴画到第 6.5 小时


def decay(p0: float, hours: float) -> float:
    l0, lk = logit(PRIOR), logit(p0)
    return sigmoid(l0 + (lk - l0) * 2 ** (-hours / HALF_LIFE_H))


def crossing(p0: float, theta: float) -> float:
    """式 (4-2)：从 p0 衰减到 theta 要多少小时。"""
    l0, lk = logit(PRIOR), logit(p0)
    return HALF_LIFE_H * math.log2((lk - l0) / (logit(theta) - l0))


def curve() -> list[tuple[float, float]]:
    pts = [(t / 60, decay(P_FIRST, t / 60)) for t in range(0, 20, 5)]
    pts.append((T_SECOND_H, decay(P_FIRST, T_SECOND_H)))
    end = round((X_MAX_H - T_SECOND_H) * 60)
    pts += [(T_SECOND_H + t / 60, decay(P_SECOND, t / 60)) for t in range(0, end + 1, 5)]
    return pts


# ---------------------------------------------------------------- 各页


def build() -> Presentation:
    prs = Presentation()
    prs.slide_width, prs.slide_height = Inches(13.333), Inches(7.5)
    prs.core_properties.title = "寸步无碍（InchWay）答辩"
    prs.core_properties.author = "寸步无碍项目组"
    set_theme(prs)
    set_title_style(prs)
    lay_title, lay_only = setup_layouts(prs)
    sections: list[tuple[str, list]] = []

    def new(section: str, layout=None):
        s = prs.slides.add_slide(layout or lay_only)
        if not sections or sections[-1][0] != section:
            sections.append((section, []))
        sections[-1][1].append(s)
        return s

    # 1 封面
    s = new("开场", lay_title)
    dark(s)
    tf = s.shapes.title.text_frame
    tf.text = ""
    p = tf.paragraphs[0]
    p.alignment = PP_ALIGN.LEFT
    _runs(
        p,
        {
            "runs": [
                {"text": "寸步无碍", "size": 54, "bold": True, "color": "bg1"},
                {"text": "  InchWay", "size": 30, "bold": True, "color": "accent1"},
            ]
        },
    )
    sub = s.placeholders[1].text_frame
    sub.text = ""
    sub.paragraphs[0].alignment = PP_ALIGN.LEFT
    _runs(sub.paragraphs[0], {"text": "城市“微尺度”无障碍路网众包感知与协同出行平台", "size": 22, "color": "bg2"})
    text(
        s,
        0.8,
        4.45,
        7.6,
        0.6,
        [{"text": "让每一个寸步难行的人，寸步无碍", "size": 20, "color": "accent1"}],
        name="口号",
    )
    text(
        s,
        0.8,
        6.15,
        8.6,
        0.85,
        [
            {
                "text": "24 级软件工程期末大作业答辩 · 指导教师 邵秀凤 · 2026 年 12 月",
                "size": 13,
                "color": "accent6",
            },
            {
                "text": "组长 张千硕 · 组员 解宇翔、张智颖、郑学富、杨翼翔",
                "size": 13,
                "color": "accent6",
            },
        ],
        name="答辩信息",
    )
    paving_tile(s, "提示砖点阵")
    notes(
        s,
        "开场 20 秒：项目名、口号。“寸步无碍”把城市“最后一米”的动态障碍变成可感知、可信、可绕行、可治理的数据。",
    )

    # 2 典型场景
    s = new("开场")
    title(s, "一个典型场景：出站后的最后一百米")
    steps = [
        (
            "1",
            "出入口只有楼梯",
            "花庄站 A 口的直梯暂停使用；导航只把人带到最近的出入口，不管那里有没有电梯，轮椅用户到了才知道要折返。",
            "痛点 P3：出站后的“最后一段”",
        ),
        (
            "2",
            "盲道被车占着",
            "电动车、私家车压在盲道上，地铁口尤其集中；视障者只能离开盲道摸索着走。",
            "痛点 P1：盲道被占、断开、铺错",
        ),
        (
            "3",
            "想找人带一段",
            "过马路是视障者出行的第一难；地铁的人工协助要等，附近愿意帮忙的人又不知道。",
            "痛点 P7、P8：过街，依赖陪同和求助",
        ),
    ]
    for i, (n, head, body, tag) in enumerate(steps):
        x = 0.6 + i * 4.15
        c = card(
            s,
            x,
            1.6,
            3.85,
            3.25,
            [
                {"text": head, "size": 20, "bold": True, "after": 8},
                {"text": body, "size": 16, "after": 10, "line": 1.2},
                {"text": tag, "size": 12, "color": "accent4"},
            ],
            name=f"场景{n}",
            margin=0.25,
        )
        c.text_frame.margin_top = Inches(0.85)
        badge(s, x + 0.25, 1.85, n, name=f"场景{n}编号")
    text(
        s,
        0.6,
        5.2,
        12.1,
        0.9,
        [
            {
                "runs": [
                    {"text": "地图回答“走哪条路”，", "size": 28, "bold": True},
                    {"text": "不回答“这一米能不能过”。", "size": 28, "bold": True, "color": "accent2"},
                ]
            }
        ],
        name="核心矛盾",
    )
    caption(
        s, 6.5, "场景由第 1 章表 1-1 的痛点组合而成（43 条公开证据归纳出 8 类痛点）；花庄站 A 口直梯暂停来自公开信息。"
    )
    notes(
        s,
        "用一个人一天里会碰到的三件事引出问题：出站、上盲道、过路口。三件事分别对应表 1-1 的 P3、P1、P7 和 P8。"
        "最后一句是整个项目要回答的问题。",
    )

    # 3 需求
    s = new("开场")
    title(s, "需求：人多、障碍变得快、数据不可信")
    stats = [
        ("8500 万", "残疾人（按第二次全国残疾人抽样调查推算）\n视力残疾 1263 万，肢体残疾 2472 万"),
        ("23.0%", "60 岁及以上人口占比\n3.23 亿人（2025 年末）"),
        ("8 类", "出行痛点，从 43 条公开证据中归纳"),
    ]
    for i, (v, lab) in enumerate(stats):
        stat(s, 0.6, 1.55 + i * 1.65, 4.3, 1.5, v, lab, name=f"需求数字{i + 1}", vsize=36)
    gaps = [
        ("地图不回答“能不能过”", "主流地图回答走哪条路，不提供盲道、坡道、电梯此刻的状况。"),
        ("障碍变得快", "单车压盲道是小时级，电梯检修是天级，坡道超标是长期的；一次性的投诉很快过时。"),
        ("三拨人互不知道", "发现者、受害者、处置者是三拨人：路人看得见，残障者绕不开，市政不知道。"),
        ("众包数据不可信", "有误报、过时和恶意上报；已有的随手拍只管报、不管用，数据也不回流到出行服务。"),
    ]
    for i, (head, body) in enumerate(gaps):
        x, y = 5.2 + (i % 2) * 3.9, 1.55 + (i // 2) * 2.5
        card(
            s,
            x,
            y,
            3.65,
            2.3,
            [
                {"text": head, "size": 18, "bold": True, "after": 8},
                {"text": body, "size": 14, "line": 1.2},
            ],
            name=f"矛盾{i + 1}",
            margin=0.22,
        )
    caption(
        s,
        6.55,
        "数据：国家统计局 2025 年末人口数据；中国残联第二次全国残疾人抽样调查；"
        "项目组检索 2024–2026 年的公开资料（第 1.1 节）。",
    )
    notes(
        s,
        "左边三个数字说明人多：残疾人约 8500 万，60 岁及以上占 23%，还有推婴儿车、拉行李箱的人。"
        "右边四个矛盾是本项目要解决的：地图不回答、障碍变得快、三拨人互不知道、众包数据不可信。出处见第 1.1 节。",
    )

    # 4 定位与三端
    s = new("开场")
    title(s, "定位：可感知、可信、可绕行、可治理")
    cols = [
        (
            "UniApp 小程序 / H5",
            "公众、志愿者、轮椅和婴儿车用户",
            SHOT / "fig-h5-report.png",
            "随手拍上报页面截图",
            ["随手拍上报，大模型初筛", "按出行画像规划避障路线", "志愿者接单、共享位置"],
        ),
        (
            "鸿蒙原生端",
            "视障和行动障碍者",
            SHOT / "fig-hm-home.png",
            "鸿蒙端首页截图",
            [
                "按读屏使用设计，大按钮、高对比",
                "前方障碍两级语音和振动预警",
                "桌面服务卡片一键求助",
                "端侧盲道引导、红绿灯辅助",
            ],
        ),
        (
            "Web 管理端",
            "市政、物业、公益运营",
            SHOT / "fig-web-map.png",
            "障碍事件地图截图",
            ["AI 初筛加人工复核", "工单派发、整改验收", "风险蜂窝图和统计看板"],
        ),
    ]
    for i, (head, who, img, alt, feats) in enumerate(cols):
        x = 0.6 + i * 4.15
        box(s, x, 1.55, 3.85, 5.0, fill="bg2", name=f"三端{i + 1}底")
        picture(s, img, x + 0.2, 1.75, 3.45, 2.2, alt=alt, name=f"三端{i + 1}截图")
        text(
            s,
            x + 0.25,
            4.1,
            3.4,
            2.4,
            [
                {"text": head, "size": 18, "bold": True, "after": 2},
                {"text": who, "size": 13, "color": "accent4", "after": 6},
                *[{"text": f, "size": 14, "bullet": True, "after": 2} for f in feats],
            ],
            name=f"三端{i + 1}说明",
        )
    notes(
        s,
        "三端分工：UniApp 面向公众和志愿者，负责发现和绕行；鸿蒙端面向视障和行动障碍者，负责预警和求助；"
        "Web 端面向市政和运营，负责复核和整改。数据在三端之间闭环。",
    )

    # 5 架构
    s = new("系统与算法")
    title(s, "架构：三端、后端、AI 服务和空间数据库")
    clients = [("UniApp", "微信小程序 / H5"), ("鸿蒙原生端", "ArkTS，Stage 模型"), ("Web 管理端", "Vue 3 + 高德地图")]
    for i, (a, b) in enumerate(clients):
        card(
            s,
            0.6 + i * 3.15,
            1.55,
            2.9,
            0.9,
            [
                {"text": a, "size": 16, "bold": True, "align": PP_ALIGN.CENTER},
                {"text": b, "size": 12, "color": "accent4", "align": PP_ALIGN.CENTER},
            ],
            name=f"客户端{i + 1}",
            anchor=MSO_ANCHOR.MIDDLE,
            margin=0.08,
        )
        arrow(s, 2.05 + i * 3.15, 2.5, 2.05 + i * 3.15, 2.95, name=f"客户端{i + 1}到后端")
    card(
        s,
        0.6,
        3.0,
        9.2,
        2.05,
        [
            {"text": "Spring Boot 后端（Java 17）", "size": 16, "bold": True, "color": "bg1"},
        ],
        name="后端",
        fill="tx2",
        margin=0.2,
    )
    mods = [
        "上报与识别网关",
        "融合引擎 fusion-core",
        "画像路由 pgRouting",
        "复核与工单",
        "求助与推送 WebSocket",
        "演示时钟（注入 Clock）",
    ]
    for i, m in enumerate(mods):
        x, y = 0.85 + (i % 3) * 2.95, 3.62 + (i // 3) * 0.7
        card(
            s,
            x,
            y,
            2.75,
            0.55,
            [{"text": m, "size": 13, "align": PP_ALIGN.CENTER}],
            name=f"后端模块{i + 1}",
            fill="bg1",
            anchor=MSO_ANCHOR.MIDDLE,
            margin=0.05,
        )
    data = [
        ("PostgreSQL + PostGIS + pgRouting", "事件、证据、路网"),
        ("Redis", "在线志愿者 GEO、实时位置"),
        ("RustFS（S3 协议）", "原图私有桶、打码图"),
    ]
    for i, (a, b) in enumerate(data):
        arrow(s, 2.05 + i * 3.15, 5.1, 2.05 + i * 3.15, 5.5, name=f"后端到存储{i + 1}")
        card(
            s,
            0.6 + i * 3.15,
            5.55,
            2.9,
            0.9,
            [
                {"text": a, "size": 13, "bold": True, "align": PP_ALIGN.CENTER},
                {"text": b, "size": 12, "color": "accent4", "align": PP_ALIGN.CENTER},
            ],
            name=f"存储{i + 1}",
            anchor=MSO_ANCHOR.MIDDLE,
            margin=0.08,
        )
    card(
        s,
        10.15,
        1.55,
        2.6,
        0.9,
        [
            {"text": "千问 · 智谱 · 豆包", "size": 15, "bold": True, "align": PP_ALIGN.CENTER},
            {"text": "OpenAI 兼容接口", "size": 12, "color": "accent4", "align": PP_ALIGN.CENTER},
        ],
        name="大模型平台",
        anchor=MSO_ANCHOR.MIDDLE,
        margin=0.08,
    )
    card(
        s,
        10.15,
        3.0,
        2.6,
        1.1,
        [
            {"text": "Python AI 服务", "size": 15, "bold": True, "color": "bg1", "align": PP_ALIGN.CENTER},
            {"text": "打码 · 去重 · 识别", "size": 12, "color": "bg1", "align": PP_ALIGN.CENTER},
        ],
        name="AI服务",
        fill="accent2",
        anchor=MSO_ANCHOR.MIDDLE,
        margin=0.08,
    )
    arrow(s, 9.85, 3.55, 10.1, 3.55, name="后端到AI服务")
    arrow(s, 11.45, 2.95, 11.45, 2.5, name="AI服务到大模型")
    card(
        s,
        10.15,
        4.35,
        2.6,
        2.1,
        [
            {"text": "约定（铁律）", "size": 14, "bold": True, "after": 4},
            *[
                {"text": t, "size": 12, "bullet": True, "after": 2}
                for t in [
                    "库里坐标一律 WGS-84",
                    "取时间只用注入的 Clock",
                    "fusion-core 不依赖 Spring",
                    "对象存储只走 S3 协议",
                ]
            ],
        ],
        name="约定",
        margin=0.15,
    )
    caption(s, 6.6, "AI_MODE=auto：Python 服务失败时后端直连备用平台；两条路都失败时上报照样提交，先进人工复核。")
    notes(
        s,
        "从上到下：三端经同一套接口访问后端；后端里融合引擎是纯 Java，不依赖 Spring，便于测试和仿真复用；"
        "大模型经 Python 服务调用（先打码），失败时后端直连备用平台。数据层是 PostgreSQL 加空间扩展、"
        "Redis 和 S3 对象存储。",
    )

    # 6 感知
    s = new("系统与算法")
    title(s, "感知：大模型初筛，校准以后才进融合")
    flow = [
        ("隐私打码", "人脸打码、去掉照片里的位置，模型只看打码图；原图放私有桶，复核人员查看要记审计（车牌还没打码）"),
        ("三家平台识别", "千问默认、豆包备用、智谱对照；统一输出有无障碍、类型、严重度和把握"),
        ("按模型校准", "保序回归把自报的把握换成有障碍的概率，并去掉校准集的基准率"),
        ("作为一条证据", "进融合时 AI 项打 0.6 折，和上报者的信誉一起算"),
    ]
    for i, (head, body) in enumerate(flow):
        y = 1.6 + i * 1.2
        badge(s, 0.6, y + 0.05, str(i + 1), name=f"感知步骤{i + 1}编号")
        text(
            s,
            1.3,
            y,
            4.8,
            1.1,
            [
                {"text": head, "size": 18, "bold": True, "after": 2},
                {"text": body, "size": 14, "line": 1.15},
            ],
            name=f"感知步骤{i + 1}",
        )
    tiles = [
        ("42.6%", "最好的 Top-1\n目标 80%", "accent3"),
        ("0.080", "千问校准后的 ECE\n校准前 0.403", "accent2"),
        ("6 次", "补充实验\n都没有采用", "accent4"),
    ]
    for i, (v, lab, c) in enumerate(tiles):
        stat(s, 6.4 + i * 2.15, 1.55, 2.05, 1.7, v, lab, name=f"实验一数字{i + 1}", color=c, vsize=30, lsize=13)
    picture(
        s,
        EXP / "exp1" / "exp1-reliability.png",
        6.4,
        3.45,
        6.35,
        2.75,
        alt="图 4-3：三家模型校准前后的可靠性曲线，校准后的点更靠近对角线",
        name="可靠性曲线",
    )
    caption(
        s, 6.5, "实验一：WOTR 公开图片 243 张，负责人按标注规则逐张确认（校准集 95 张、测试集 148 张）；第 4.3.1 节。"
    )
    notes(
        s,
        "大模型的准确率没有达到目标，这一点如实讲：主要错在把不构成障碍的照片也判成有障碍。"
        "所以系统不让 AI 单独定案：校准以后作为一条打了折的证据进入融合。"
        "提示词 v2、豆包 2.1-lite、三家组合、深度思考、更大的模型、多次采样投票六次补充实验，都按事先定的标准判定，"
        "都没有采用。",
    )

    # 7 融合公式
    s = new("系统与算法")
    title(s, "融合：对数几率相加，按类型衰减，迟滞判定")
    cards = [
        (
            "证据相加",
            [
                formula("ℓ = ln [P / (1 − P)]"),
                formula("δ = w", ("_", "u"), " max(0, logit r)"),
                formula("　+ w", ("_", "a"), " logit p"),
            ],
            "独立的证据在对数几率空间直接相加：r 是上报者信誉，p 是校准后的 AI 概率。用户和 AI 看的是同一张照片，"
            "AI 项打 0.6 折；信誉不高于 0.5 的人，上报这一项为 0。",
        ),
        (
            "按类型衰减",
            [
                formula("ℓ(t) = ℓ", ("_", "0"), " + (ℓ", ("_", "k"), " − ℓ", ("_", "0"), ") · 2", ("^", "−Δt / T½")),
            ],
            "没有新证据，可信度就按类型的半衰期回到先验：车辆压盲道 2 小时，电梯停用 24 小时，"
            "永久类型（如盲道中断）不衰减。过时的障碍会自己从地图上消失。",
        ),
        (
            "迟滞判定",
            [
                formula("生效 ≥ 0.75，保持 ≥ 0.60"),
                formula("失效 < 0.40"),
            ],
            "进入和退出生效用不同的阈值，可信度在阈值附近波动时不会来回翻转。跌破阈值的时刻直接解出，"
            "定时任务只结算到期的事件。",
        ),
    ]
    for i, (head, formulas, body) in enumerate(cards):
        x = 0.6 + i * 4.15
        card(
            s,
            x,
            1.55,
            3.85,
            3.65,
            [
                {"text": head, "size": 20, "bold": True, "after": 10},
                *formulas,
                {"text": body, "size": 14, "line": 1.2, "before": 10},
            ],
            name=f"融合{i + 1}",
            margin=0.25,
        )
    card(
        s,
        0.6,
        5.4,
        12.15,
        1.0,
        [
            {
                "runs": [
                    {"text": "上报者信誉：", "size": 16, "bold": True},
                    {
                        "text": "复核证实 α + 1，驳回 β + 2，每周向先验收缩 2%。低信誉账号用相似照片连报 5 次，"
                        "可信度只到 0.69，仍是疑似。",
                        "size": 16,
                    },
                ]
            }
        ],
        name="信誉",
        anchor=MSO_ANCHOR.MIDDLE,
        margin=0.25,
    )
    caption(
        s,
        6.55,
        "参数用 5 个算例自检，写成单元测试（FusionEngineSelfCheckTest）；fusion-core 行覆盖率 94.6%。式 (2-1)–(2-3)、"
        "(4-2)。",
    )
    notes(
        s,
        "融合是本项目的核心。三点：证据在对数几率空间相加，AI 打折；按类型的半衰期衰减到先验，旧障碍自然消失；"
        "迟滞阈值防止状态来回翻转，跃迁时刻解析求出，不用每分钟重算全部事件。信誉让刷单无效。",
    )

    # 8 可信度曲线
    s = new("系统与算法")
    title(s, "一个事件的可信度怎样变化")
    pts = curve()
    cd = XyChartData()
    series = cd.add_series("可信度 P")
    for x, y in pts:
        series.add_data_point(round(x, 4), round(y, 4))
    for nm, th in (("进入生效 0.75", 0.75), ("保持生效 0.60", 0.60), ("失效 0.40", 0.40)):
        sr = cd.add_series(nm)
        sr.add_data_point(0, th)
        sr.add_data_point(X_MAX_H, th)
    gf = s.shapes.add_chart(
        XL_CHART_TYPE.XY_SCATTER_LINES_NO_MARKERS, Inches(0.6), Inches(1.5), Inches(8.3), Inches(4.9), cd
    )
    gf.name = "可信度曲线"
    ch = gf.chart
    ch.font.size = Pt(12)
    ch.has_legend = True
    ch.legend.position = XL_LEGEND_POSITION.BOTTOM
    ch.legend.include_in_layout = False
    ch.legend.font.size = Pt(12)
    styles = [
        ("accent2", 2.75, None),
        ("accent5", 1.5, MSO_LINE_DASH_STYLE.DASH),
        ("accent6", 1.5, MSO_LINE_DASH_STYLE.DASH),
        ("accent3", 1.5, MSO_LINE_DASH_STYLE.DASH),
    ]
    for sr, (c, wdt, dash) in zip(ch.plots[0].series, styles, strict=True):
        sr.smooth = False
        sr.marker.style = XL_MARKER_STYLE.NONE
        sr.format.line.color.theme_color = COLOR[c]
        sr.format.line.width = Pt(wdt)
        if dash:
            sr.format.line.dash_style = dash
    va, xa = ch.value_axis, ch.category_axis
    va.minimum_scale, va.maximum_scale, va.major_unit = 0.0, 1.0, 0.2
    va.has_major_gridlines = True
    va.major_gridlines.format.line.color.rgb = RGBColor(0xE4, 0xE7, 0xEB)
    va.tick_labels.number_format, va.tick_labels.number_format_is_linked = "0.0", False
    xa.minimum_scale, xa.maximum_scale, xa.major_unit = 0.0, X_MAX_H, 1.0
    xa.tick_labels.number_format, xa.tick_labels.number_format_is_linked = "0", False
    for ax, t in ((xa, "时间（小时）"), (va, "可信度 P")):
        ax.has_title = True
        ax.axis_title.text_frame.text = t
        ax.axis_title.text_frame.paragraphs[0].runs[0].font.size = Pt(12)
        ax.axis_title.text_frame.paragraphs[0].runs[0].font.bold = False
        ax.tick_labels.font.size = Pt(12)
        ax.format.line.color.theme_color = COLOR["accent6"]
    t_suspect = T_SECOND_H + crossing(P_SECOND, 0.60)
    t_expire = T_SECOND_H + crossing(P_SECOND, 0.40)
    events = [
        ("1", "第 0 分钟", f"新用户（信誉 0.6）上报，AI 概率 0.9 → {P_FIRST}，疑似"),
        ("2", "第 20 分钟", f"另一名新用户同类上报，AI 概率 0.85 → {P_SECOND}，生效"),
        (
            "3",
            "之后没人再确认",
            f"按 2 小时半衰期衰减：约第 {t_suspect:.1f} 小时低于 0.60，回到疑似；"
            f"约第 {t_expire:.1f} 小时低于 0.40，失效",
        ),
    ]
    for i, (n, when, what) in enumerate(events):
        y = 1.65 + i * 1.5
        badge(s, 9.2, y, n, name=f"曲线说明{n}编号")
        text(
            s,
            9.85,
            y - 0.03,
            2.9,
            1.4,
            [
                {"text": when, "size": 16, "bold": True, "after": 2},
                {"text": what, "size": 14, "line": 1.15},
            ],
            name=f"曲线说明{n}",
        )
    caption(
        s,
        6.55,
        "按式 (2-2)、(2-3) 计算，参数同表 4-5 的算例（A01 盲道被车辆占压：先验 0.3，半衰期 2 小时）；"
        "现场用演示时钟加速演示。",
    )
    notes(
        s,
        "这是融合模型对表 4-5 前两个算例的计算结果，不是实测数据。一人上报只到疑似，第二人上报才生效；"
        "没有人再确认，可信度按半衰期回落，先回到疑似，再失效。现场演示时可以把演示时钟调快，看事件自己失效。"
        "注意：算例里的 AI 概率 0.9 是表 4-5 的设定；按实验一，线上千问校准后最高只有 0.62，新用户单独上报只到 0.46，"
        "两个新用户也只到 0.63，都停在疑似。现场演示的第二次上报要用高信誉账号或由审核员复核通过（规划 §13.2、"
        "部署运维手册 6.4–6.6 节）。",
    )

    # 9 实验二
    s = new("实验与实现")
    title(s, "实验二：有人捣乱时，融合比常见做法稳")
    for i, (v, lab) in enumerate(
        [
            ("0.815", "F1，恶意用户占 20%\n最佳基线 B2 只有 0.309"),
            ("+50.5", "比最佳基线高的百分点"),
            ("0.45", "个半衰期\n障碍消失后“幽灵残留”时长的中位数"),
        ]
    ):
        stat(s, 0.6 + i * 4.15, 1.5, 3.85, 1.45, v, lab, name=f"实验二数字{i + 1}", vsize=32)
    picture(
        s,
        EXP / "exp2" / "exp2-malicious.png",
        0.6,
        3.15,
        5.95,
        3.25,
        alt="图 4-5：F1 随恶意用户占比的变化，恶意用户从 0% 增加到 40%，本文方法从 0.846 降到 0.755，"
        "B2 多数投票从 0.640 降到 0.123",
        name="恶意比例图",
    )
    picture(
        s,
        EXP / "exp2" / "exp2-ablation.png",
        6.8,
        3.15,
        5.95,
        3.25,
        alt="图 4-6：消融与半衰期敏感性，去掉上报者信誉时 F1 降得最多",
        name="消融图",
    )
    caption(
        s,
        6.6,
        "众包仿真：300 名用户，恶意 0%–40%，障碍会出现和消失；对比 B1 计数阈值、B2 多数投票、B3 只看 AI，"
        "各 3 个种子（第 4.3.2 节）。",
    )
    notes(
        s,
        "真实的众包数据量不够，所以用仿真：同一份融合引擎在虚拟时间里回放。左图：恶意用户越多，"
        "三个基线越被伪造的上报拖垮，"
        "本文方法一直稳定。右图：消融，去掉上报者信誉 F1 降得最多（8.5 个百分点）；去掉时效衰减，"
        "幽灵残留从 0.45 个半衰期增加到 2.30 个；"
        "去掉多样性折扣、迟滞阈值的差别比种子之间的波动还小，在这个设定下看不出作用。"
        "可能被问：去掉 AI 校准 F1 反而高 4.8 个百分点，但每天误报生效从 0 升到 8.2 次；"
        "假的“生效”会让轮椅路线判为走不通，"
        "所以线上保留校准，偏向少报错（第 4.3.2 节第 4 点）。方法对比的完整结果见表 4-12 和图 4-4。",
    )

    # 10 画像路由
    s = new("实验与实现")
    title(s, "画像路由：同一段路，对不同的人代价不同")
    picture(
        s,
        SHOT / "fig-h5-route.png",
        0.6,
        1.5,
        5.0,
        5.0,
        alt="路线页截图：轮椅画像的路线和普通最短路对比",
        name="路线截图",
    )
    for i, pf in enumerate(["手动轮椅", "电动轮椅", "婴儿车", "拉杆箱", "视障", "老年"]):
        card(
            s,
            6.0 + (i % 3) * 2.3,
            1.55 + (i // 3) * 0.65,
            2.15,
            0.5,
            [{"text": pf, "size": 14, "align": PP_ALIGN.CENTER}],
            name=f"画像{i + 1}",
            anchor=MSO_ANCHOR.MIDDLE,
            margin=0.03,
        )
    rows = [
        (
            "360 / 360",
            "次请求全部判对（20 组起终点 × 6 种画像 × 3 档障碍）：340 条路线都不经过不可通行的边，20 次确实走不通",
        ),
        ("51.5 ms", "单客户端规划时延 P95"),
        ("C 口", "花庄站 A 口直梯暂停，轮椅推荐 C 口；两部直梯都不能用时，逐个出入口说明走不通的原因"),
    ]
    for i, (v, lab) in enumerate(rows):
        y = 3.05 + i * 1.15
        text(
            s,
            6.0,
            y,
            2.4,
            1.0,
            [{"text": v, "size": 30, "bold": True, "color": "accent2"}],
            name=f"路由数字{i + 1}",
            anchor=MSO_ANCHOR.MIDDLE,
        )
        text(
            s,
            8.45,
            y,
            4.3,
            1.0,
            [{"text": lab, "size": 15, "line": 1.15}],
            name=f"路由说明{i + 1}",
            anchor=MSO_ANCHOR.MIDDLE,
        )
    caption(
        s,
        6.6,
        "路网 376 条边，从 OSM 自动生成（两个试点片区）；疑似障碍只做软惩罚，"
        "生效的阻断类障碍对该画像不可通行（第 4.3.3 节）。",
    )
    notes(
        s,
        "画像路由在 PostgreSQL 里用 pgRouting 现算代价：同一条边对轮椅、婴儿车、视障者的代价不同，"
        "活事件按当前可信度加惩罚。"
        "实验三 360 次请求全部判对：给出的 340 条路线没有一条经过对该画像不可通行的边，"
        "另 20 次都是轮椅去花庄站，独立搜索确认确实到不了，接口逐个出入口说明原因。",
    )

    # 11 鸿蒙
    s = new("实验与实现")
    title(s, "鸿蒙端：为读屏和振动设计")
    picture(
        s,
        SHOT / "fig-hm-travel.png",
        0.6,
        1.5,
        2.7,
        4.85,
        alt="鸿蒙端出行模式截图：前方障碍预警和振动波形条",
        name="出行模式截图",
    )
    picture(
        s,
        SHOT / "fig-hm-help.png",
        3.5,
        1.5,
        2.65,
        2.35,
        alt="鸿蒙端求助页截图：选择求助类型、志愿者已接单",
        name="求助页截图",
        align="left",
    )
    picture(
        s,
        SHOT / "fig-hm-vision.png",
        3.5,
        3.98,
        2.65,
        2.37,
        alt="鸿蒙端盲道引导和红绿灯辅助截图",
        name="端侧视觉截图",
        align="left",
    )
    feats = [
        ("两级预警", "只提醒前方 45° 以内的障碍，远近两级用语音和振动；严重度 5 的危险障碍先让人停下"),
        ("按读屏设计", "大按钮、高对比，语音优先；锁屏或切到后台时用实况窗或常驻通知继续提醒"),
        ("一键求助", "应用内按钮或桌面服务卡片发起求助；接单后双方共享位置，相距 15 米以内自动判定到达"),
        ("端侧视觉", "盲道偏离：分割模型 mAP50 0.794，模拟器单帧中位 143 毫秒；红绿灯只报灯色，不给通行建议"),
    ]
    for i, (head, body) in enumerate(feats):
        y = 1.55 + i * 1.22
        dot_grid(s.shapes, 6.6, y + 0.1, 2, 0.12, 0.07, "accent1", f"鸿蒙要点{i + 1}点阵")
        text(
            s,
            7.15,
            y,
            5.6,
            1.15,
            [
                {"text": head, "size": 18, "bold": True, "after": 2},
                {"text": body, "size": 14, "line": 1.15},
            ],
            name=f"鸿蒙要点{i + 1}",
        )
    caption(s, 6.6, "截图来自鸿蒙模拟器；模拟器不支持振动，界面上用波形条表示振动的节奏（第 8 章）。")
    notes(
        s,
        "鸿蒙端面向视障和行动障碍者，按读屏使用设计。预警只说前方的、按远近两级；危险障碍先让人停下。"
        "盲道偏离和红绿灯在端侧运行，不依赖网络；红绿灯只报灯色，不替人做过街的决定。",
    )

    # 12 Web 闭环
    s = new("实验与实现")
    title(s, "Web 管理端：从疑似到整改的闭环")
    chain = ["随手拍上报", "AI 初筛", "人工复核", "事件生效", "自动建单派单", "整改验收", "事件失效"]
    for i, c in enumerate(chain):
        x = 0.6 + i * 1.78
        card(
            s,
            x,
            1.55,
            1.45,
            0.7,
            [{"text": c, "size": 13, "bold": True, "align": PP_ALIGN.CENTER}],
            name=f"闭环{i + 1}",
            fill="accent1" if i in (3, 6) else "bg2",
            anchor=MSO_ANCHOR.MIDDLE,
            margin=0.03,
        )
        if i < len(chain) - 1:
            arrow(s, x + 1.47, 1.9, x + 1.76, 1.9, name=f"闭环箭头{i + 1}")
    picture(s, SHOT / "fig-web-review.png", 0.6, 2.6, 5.95, 3.6, alt="复核工作台截图", name="复核截图")
    picture(s, SHOT / "fig-web-event.png", 6.8, 2.6, 5.95, 3.6, alt="事件详情截图：可信度时间线和证据", name="事件截图")
    text(
        s,
        0.6,
        6.3,
        5.95,
        0.35,
        [
            {
                "text": "复核工作台：AI 结论和相似照片，看原图要权限并记审计",
                "size": 12,
                "color": "accent4",
                "align": PP_ALIGN.CENTER,
            }
        ],
        name="复核截图说明",
    )
    text(
        s,
        6.8,
        6.3,
        5.95,
        0.35,
        [{"text": "事件详情：可信度时间线和每条证据", "size": 12, "color": "accent4", "align": PP_ALIGN.CENTER}],
        name="事件截图说明",
    )
    notes(
        s,
        "管理端把众包上报变成可追踪的治理数据：AI 初筛后进复核，生效的事件自动建单派给处置单位，整改验收后事件失效。"
        "现场演示走一遍这个闭环。",
    )

    # 13 AI 协作
    s = new("工程与总结")
    title(s, "工程化：人定方向，AI 写代码，人把关")
    roles = [
        ("组长", "需求取舍和排期；AI 写的代码合并前必须读懂；批准下载、推送和密钥相关的操作"),
        ("Claude Code", "主力开发：设计、编码、测试和过程文档；评审 Antigravity 的改动"),
        ("Antigravity", "按任务卡做边界清楚的任务：只改白名单里的文件，写执行记录，评审通过后合并"),
    ]
    for i, (head, body) in enumerate(roles):
        x = 0.6 + i * 4.15
        card(
            s,
            x,
            1.55,
            3.85,
            1.75,
            [
                {"text": head, "size": 20, "bold": True, "after": 6},
                {"text": body, "size": 14, "line": 1.2},
            ],
            name=f"角色{i + 1}",
            margin=0.25,
        )
        if i < 2:
            arrow(s, x + 3.88, 2.42, x + 4.12, 2.42, name=f"角色箭头{i + 1}")
    for i, (v, lab) in enumerate(
        [
            ("175", "个提交（截至 12-18）\n都带 AI 参与的尾注"),
            ("7 / 7", "张任务卡评审通过"),
            ("106", "条 AI 典型错误\n4 周 AI 日志逐条记录"),
            ("9", "条铁律（AGENTS.md）\n加一份完成定义"),
        ]
    ):
        stat(s, 0.6 + i * 3.08, 3.55, 2.9, 1.65, v, lab, name=f"协作数字{i + 1}", vsize=34)
    card(
        s,
        0.6,
        5.45,
        12.15,
        1.0,
        [
            {
                "runs": [
                    {"text": "最多的一类错误：", "size": 16, "bold": True, "color": "accent3"},
                    {"text": "按印象写文档、记错数字或日期（32 条）。", "size": 16, "bold": True},
                    {
                        "text": "对策：写完逐条对照代码和原文；表格和截图由脚本从真实接口和文档生成；改完必跑测试。",
                        "size": 16,
                    },
                ]
            }
        ],
        name="典型错误",
        anchor=MSO_ANCHOR.MIDDLE,
        margin=0.25,
    )
    notes(
        s,
        "AI 协作是本课程的重点。分工：人定方向和把关，Claude Code 主写，Antigravity 按任务卡做边界清楚的任务。"
        "全程留痕：提交尾注、任务卡、每周 AI 日志。典型错误如实记录，最多的是按印象写文档。提交数截至 12-18"
        "（报告 v1.27 修订时），典型错误数截至 12-19（报告 v1.30）。",
    )

    # 14 测试
    s = new("工程与总结")
    title(s, "测试：182 个用例，286 个自动化测试")
    tiles = [
        ("168 / 182", "个用例通过\n部分通过 1 个，未执行 13 个", "accent5"),
        ("286", "个自动化测试全部通过", "accent5"),
        ("94.6%", "融合引擎 fusion-core 行覆盖率\n门槛 90%", "accent2"),
        ("15", "个缺陷全部修复\n开发中 8 个，两轮测试 7 个", "accent2"),
        ("41", "项接口黑盒检查（系统测试脚本）", "accent2"),
        ("7 项", "量化目标达标\nKPI-04、05、06、07、10、12、15", "accent2"),
    ]
    for i, (v, lab, c) in enumerate(tiles):
        stat(
            s,
            0.6 + (i % 3) * 4.15,
            1.55 + (i // 3) * 1.95,
            3.85,
            1.75,
            v,
            lab,
            name=f"测试数字{i + 1}",
            color=c,
            vsize=36,
        )
    card(
        s,
        0.6,
        5.55,
        12.15,
        0.9,
        [
            {
                "runs": [
                    {"text": "还没做：", "size": 16, "bold": True, "color": "accent3"},
                    {
                        "text": "性能、无障碍、安全和 5–8 人可用性测试（KPI-08、11、13、14），留到第 3 轮；"
                        "鸿蒙端还没在真机上测。",
                        "size": 16,
                    },
                ]
            }
        ],
        name="未做的测试",
        anchor=MSO_ANCHOR.MIDDLE,
        margin=0.25,
    )
    notes(
        s,
        "测试按单元、集成、系统三级做了两轮及 T-007/BL-11 补测，用例 182 个，通过 168 个。自动化测试 286 个全部通过。"
        "专项测试还没做，如实说明。",
    )

    # 15 不足与下一步
    s = new("工程与总结")
    title(s, "不足与下一步")
    card(
        s,
        0.6,
        1.55,
        5.95,
        4.95,
        [
            {"text": "不足", "size": 20, "bold": True, "color": "accent3", "after": 8},
            *[
                {"text": t, "size": 15, "bullet": True, "after": 8, "line": 1.15}
                for t in [
                    "大模型识别没达到目标：Top-1 最好 42.6%（目标 80%），会把不构成障碍的照片也判成有障碍；"
                    "六次补充实验都没过事先定的标准",
                    "融合偏重精确率：短时的车辆压盲道在仿真里发现率只有 2.9%；"
                    "女巫攻击每天 3 次里约 2 次能让伪造的障碍生效",
                    "性能、无障碍、安全、可用性专项没做；标注一致性的 50 张盲重标（κ）没做",
                    "鸿蒙端只在模拟器上测过；没有真实用户的试点",
                    "车牌打码、接口限流、原图定时清理尚未实现（正式上线前补齐）",
                ]
            ],
        ],
        name="不足",
        margin=0.3,
    )
    card(
        s,
        6.8,
        1.55,
        5.95,
        4.95,
        [
            {"text": "下一步", "size": 20, "bold": True, "color": "accent2", "after": 8},
            *[
                {"text": t, "size": 15, "bullet": True, "after": 8, "line": 1.15}
                for t in [
                    "识别：在提示词里放例图，用盲道分割模型判断“压没压”；扩大校准集",
                    "融合：用真实试点数据调 AI 项权重和生效阈值；注册加手机号或设备门槛，限制新账号的分量",
                    "测试：第 3 轮集中做路线接口压测、读屏自查、Lighthouse 和 ZAP 扫描、5–8 人可用性测试；"
                    "补做盲重标算 κ",
                    "落地：借真机验证；在一个片区小范围试用，结合正式域名和 HTTPS 上云部署",
                ]
            ],
        ],
        name="下一步",
        margin=0.3,
    )
    notes(
        s,
        "不足如实讲，和第 10 章表 10-4 一致。T-007（SEC-05/06）与 BL-11（Compose 局域网演示）均已完成并同步。",
    )

    # 16 致谢
    s = new("工程与总结", lay_title)
    dark(s)
    tf = s.shapes.title.text_frame
    tf.text = ""
    tf.paragraphs[0].alignment = PP_ALIGN.LEFT
    _runs(tf.paragraphs[0], {"text": "谢谢，请各位老师批评指正", "size": 40, "bold": True, "color": "bg1"})
    sub = s.placeholders[1].text_frame
    sub.text = ""
    sub.paragraphs[0].alignment = PP_ALIGN.LEFT
    _runs(sub.paragraphs[0], {"text": "让每一个寸步难行的人，寸步无碍", "size": 20, "color": "accent1"})
    text(
        s,
        0.8,
        4.5,
        7.8,
        1.6,
        [
            {"text": "指导教师：邵秀凤", "size": 16, "color": "bg2", "after": 6},
            {"text": "公开数据：WOTR、TP-Dataset、PTL、OpenStreetMap", "size": 16, "color": "bg2", "after": 6},
            {"text": "协作工具：Claude Code、Antigravity", "size": 16, "color": "bg2"},
        ],
        name="致谢",
    )
    paving_tile(s, "结尾点阵")
    notes(s, "致谢：指导教师邵秀凤、公开数据集的作者、协作工具。然后进入提问环节，高频问题预案见规划 §13.4。")

    add_sections(prs, sections)
    return prs


def add_sections(prs: Presentation, sections) -> None:
    pres = prs.part._element
    ext_lst = pres.find(qn("p:extLst"))
    if ext_lst is None:
        ext_lst = etree.SubElement(pres, qn("p:extLst"))
    ext = etree.SubElement(ext_lst, qn("p:ext"))
    ext.set("uri", "{521415D9-36F7-43E2-AB2F-B90AF26B5E84}")
    lst = etree.SubElement(ext, f"{{{P14_NS}}}sectionLst", nsmap={"p14": P14_NS})
    for name, slides in sections:
        sec = etree.SubElement(lst, f"{{{P14_NS}}}section")
        sec.set("name", name)
        sec.set("id", "{" + str(uuid.uuid5(uuid.NAMESPACE_URL, "inchway-" + name)).upper() + "}")
        ids = etree.SubElement(sec, f"{{{P14_NS}}}sldIdLst")
        for sl in slides:
            etree.SubElement(ids, f"{{{P14_NS}}}sldId").set("id", str(sl.slide_id))


def main() -> None:
    OUT.parent.mkdir(parents=True, exist_ok=True)
    build().save(OUT)
    print(f"已写入 {OUT.relative_to(REPO)}")


if __name__ == "__main__":
    main()
