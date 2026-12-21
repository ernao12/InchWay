"""生成答辩 PPT：docs/report/defense/inchway-defense.pptx（“极简加手绘线稿”风格，16 页，结构按规划 §13.3）。

和初稿（make_slides.py 生成的 inchway-defense-draft.pptx）内容相同、数字相同，换了版式：
- 每页一句结论做标题，配一张图或一个数，再加两三行；细节在备注里。
- 暖白底、等线；黄色只用在进度点、“本文方法”和荧光笔上。
- 手绘素材（封面插画、场景小图、圈、箭头、下划线、荧光笔、线框图）由 deck_sketch.py 按实际尺寸画；
  线框图里的文字是 PPT 文本框，可以直接改。
- 页眉一条手绘细线，黄点随页码前进；页间用“平滑”切换，同名（!! 开头）的形状会滑到新位置，
  旧版软件里退成淡入淡出。
- 标题用版式里的标题占位符（读屏和大纲视图能认出标题）；图片写了替代文字，装饰图形标为“装饰性”；分 4 节。

截图在 docs/report/defense/shots/（deck_shots.py 从演示视频录屏里取）；数字取自报告正文和实验结果。用法（仓库根目录）：

    D:\\Miniconda3\\envs\\test\\python.exe -I -X utf8 docs/report/tools/make_deck.py

生成后用 PowerPoint 打开另存一次（嵌入用到的字），并另存一份 PDF。
"""

from __future__ import annotations

import math
import re
import sys
import uuid
import zlib
from pathlib import Path

from lxml import etree
from PIL import Image, ImageFont
from pptx import Presentation
from pptx.chart.data import CategoryChartData, XyChartData
from pptx.dml.color import RGBColor
from pptx.enum.chart import XL_CHART_TYPE, XL_LABEL_POSITION, XL_MARKER_STYLE, XL_TICK_MARK
from pptx.enum.dml import MSO_LINE_DASH_STYLE
from pptx.enum.shapes import MSO_SHAPE
from pptx.enum.text import MSO_ANCHOR, MSO_AUTO_SIZE, PP_ALIGN
from pptx.opc.constants import RELATIONSHIP_TYPE as RT
from pptx.oxml.ns import qn
from pptx.util import Inches, Pt

sys.path.insert(0, str(Path(__file__).resolve().parent))
import deck_sketch as sk  # noqa: E402

REPO = Path(__file__).resolve().parents[3]
OUT = REPO / "docs" / "report" / "defense" / "inchway-defense.pptx"
SHOTS = REPO / "docs" / "report" / "defense" / "shots"
SKETCH = REPO / "build" / "deck" / "sketch"  # 手绘素材每次重画，不入库
FONTS = Path("C:/Windows/Fonts")

W, H = 13.333, 7.5
L, R = 0.75, 13.333 - 0.75
CW = R - L
TOTAL = 16

A_NS = "http://schemas.openxmlformats.org/drawingml/2006/main"
C_NS = "http://schemas.openxmlformats.org/drawingml/2006/chart"
P14_NS = "http://schemas.microsoft.com/office/powerpoint/2010/main"
ADEC_NS = "http://schemas.microsoft.com/office/drawing/2017/decorative"

C = dict(bg="FAF8F3", ink="1E1E1E", sub="66666A", faint="9D9A92", rule="D3CEC2", hair="E3DFD6",
         accent="F2B705", base="BDB8AC", grid="E6E2D9", paper="FFFFFF")
# 角色：(西文字体, 中文字体, 加粗, 字体文件——量字宽用)
ROLE = dict(
    title=("DengXian", "DengXian", True, "Dengb.ttf"),
    display=("DengXian", "DengXian", True, "Dengb.ttf"),
    body=("DengXian", "DengXian", False, "Deng.ttf"),
    light=("DengXian Light", "DengXian Light", False, "Dengl.ttf"),
    num=("Segoe UI Light", "DengXian Light", False, "segoeuil.ttf"),
    label=("DengXian", "DengXian", True, "Dengb.ttf"),
    kicker=("Segoe UI Semibold", "DengXian", False, "seguisb.ttf"),
    math=("Cambria Math", "DengXian", False, "cambria.ttc"),
)


# ---------------------------------------------------------------- 基础


def rgb(h: str) -> RGBColor:
    return RGBColor.from_string(C.get(h, h))


_NB_AFTER = re.compile(r"(?<=[0-9A-Za-z%.)℃°]) (?=[一-鿿])")
_NB_BEFORE = re.compile(r"(?<=[一-鿿]) (?=[0-9A-Za-z(+−-])")


def nbsp(s: str) -> str:
    """中文和数字、字母之间的空格换成不换行空格：“2472 万”“C 口”不会被拆到两行。"""
    return _NB_BEFORE.sub("\u00a0", _NB_AFTER.sub("\u00a0", s))


_font_cache: dict[str, ImageFont.FreeTypeFont] = {}


def adv(s: str, role: str = "title", pt: float = 34) -> float:
    """一段文字在 PPT 里的宽度（英寸）：用同一个字体文件量。"""
    f = ROLE[role][3]
    if f not in _font_cache:
        _font_cache[f] = ImageFont.truetype(str(FONTS / f), 1000)
    return _font_cache[f].getlength(nbsp(s)) / 1000 * pt / 72


def set_font(run, role: str, size: float, color: str, bold=None, track=None, italic=None, baseline=None) -> None:
    latin, ea, b, _ = ROLE[role]
    run.font.size = Pt(size)
    run.font.bold = b if bold is None else bold
    if italic is not None:
        run.font.italic = italic
    run.font.color.rgb = rgb(color)
    rpr = run._r.get_or_add_rPr()
    for tag, face in (("a:latin", latin), ("a:ea", ea), ("a:cs", latin)):
        el = rpr.find(qn(tag))
        if el is None:
            el = etree.SubElement(rpr, qn(tag))
        el.set("typeface", face)
    rpr.set("lang", "zh-CN")  # PowerPoint 按中文的避头尾规则断行，标点不会落到行首
    rpr.set("altLang", "en-US")
    if track:
        rpr.set("spc", str(int(track * 100)))
    if baseline:
        rpr.set("baseline", str(baseline))


def fill(tf, paras: list[dict], anchor: str = "t") -> None:
    """paras：[{text 或 runs, role, size, color, bold, align, ls, after, before, track, hang}]；run 可以带 sub / sup。

    文字里的 \\n 是段内换行（在语义处断行，避免一两个字落到下一行）；hang 是悬挂缩进（英寸），编号后面用 \\t。
    """
    tf.word_wrap = True
    tf.auto_size = MSO_AUTO_SIZE.NONE
    tf.margin_left = tf.margin_right = tf.margin_top = tf.margin_bottom = 0
    tf.vertical_anchor = {"t": MSO_ANCHOR.TOP, "m": MSO_ANCHOR.MIDDLE, "b": MSO_ANCHOR.BOTTOM}[anchor]
    for p in list(tf.paragraphs)[1:]:
        p._p.getparent().remove(p._p)
    for r in list(tf.paragraphs[0].runs):
        r._r.getparent().remove(r._r)
    for i, p in enumerate(paras):
        para = tf.paragraphs[0] if i == 0 else tf.add_paragraph()
        para.alignment = {"l": PP_ALIGN.LEFT, "c": PP_ALIGN.CENTER, "r": PP_ALIGN.RIGHT}[p.get("align", "l")]
        para.line_spacing = p.get("ls", 1.15)
        para.space_after = Pt(p.get("after", 0))
        para.space_before = Pt(p.get("before", 0))
        if p.get("hang"):
            ppr = para._p.get_or_add_pPr()
            ppr.set("marL", str(Inches(p["hang"])))
            ppr.set("indent", str(-Inches(p["hang"])))
        for rd in p.get("runs", [p]):
            g = lambda k, d=None: rd.get(k, p.get(k, d))  # noqa: E731
            base = -25000 if rd.get("sub") else 30000 if rd.get("sup") else None
            for j, piece in enumerate(rd["text"].split("\n")):
                if j:
                    para.add_line_break()
                    br = para._p.findall(qn("a:br"))[-1]  # 换行符带上字号，否则按默认 18 磅撑高这一行
                    brpr = etree.SubElement(br, qn("a:rPr"))
                    brpr.set("lang", "zh-CN")
                    brpr.set("sz", str(int(g("size", 12) * 100)))
                r = para.add_run()
                r.text = nbsp(piece)
                set_font(r, g("role", "body"), g("size", 12), g("color", "ink"), g("bold"), g("track"), g("italic"), base)


def text(s, x, y, w, h, paras, *, name, anchor="t"):
    box = s.shapes.add_textbox(Inches(x), Inches(y), Inches(w), Inches(h))
    box.name = name
    fill(box.text_frame, paras, anchor)
    return box


def decorative(shape) -> None:
    """标为装饰性：读屏跳过。"""
    cnv = shape._element.find(".//" + qn("p:cNvPr"))
    ext_lst = cnv.find(qn("a:extLst"))
    if ext_lst is None:
        ext_lst = etree.SubElement(cnv, qn("a:extLst"))
    ext = etree.SubElement(ext_lst, qn("a:ext"))
    ext.set("uri", "{C183D7F6-B498-43B3-948B-1728B52AA6E4}")
    etree.SubElement(ext, f"{{{ADEC_NS}}}decorative", nsmap={"adec": ADEC_NS}).set("val", "1")


def picture(s, path: Path, x, y, w=None, h=None, *, name, descr=""):
    pic = s.shapes.add_picture(str(path), Inches(x), Inches(y), Inches(w) if w else None, Inches(h) if h else None)
    pic.name = name
    cnv = pic._element.find(".//" + qn("p:cNvPr"))
    if descr:
        cnv.set("descr", descr)
    else:  # python-pptx 默认把文件名写进替代文字；装饰图去掉它
        cnv.attrib.pop("descr", None)
        decorative(pic)
    return pic


def dot(s, cx, cy, d, *, name, color="accent"):
    o = s.shapes.add_shape(MSO_SHAPE.OVAL, Inches(cx - d / 2), Inches(cy - d / 2), Inches(d), Inches(d))
    o.name = name
    o.fill.solid()
    o.fill.fore_color.rgb = rgb(color)
    o.line.fill.background()
    o.shadow.inherit = False
    style = o._element.find(qn("p:style"))  # 主题样式会加阴影
    if style is not None:
        o._element.remove(style)
    decorative(o)
    return o


def behind(shape, ref) -> None:
    """把 shape 移到 ref 下面一层（荧光笔垫在字下面）。"""
    el = shape._element
    el.getparent().remove(el)
    ref._element.addprevious(el)


_marks: set[str] = set()


def mark(s, name: str, fn, x, y, w, h, *args, under=None):
    """按实际尺寸画一个手绘素材并放到页面上。name 全片唯一：文件名和笔触的随机种子都由它决定。"""
    assert name not in _marks, f"手绘素材重名：{name}"
    _marks.add(name)
    path = SKETCH / f"m{zlib.crc32(name.encode('utf-8')):08x}.png"  # 文件名只用英文和数字
    pic = picture(s, fn(path, w, h, *args), x, y, w, h, name=name)
    if under is not None:
        behind(pic, under)
    return pic


def ring(s, name: str, cx, cy, rx, ry, start=0.9):
    """以 (cx, cy) 为中心、半轴 rx、ry 的手绘圈（circle 素材里椭圆的半轴是画布宽高的 0.42 和 0.38）。"""
    w, h = rx / 0.42, ry / 0.38
    return mark(s, name, sk.circle, cx - w / 2, cy - h / 2, w, h, start)


def morph(s, ms: int = 900) -> None:
    """页间“平滑”切换；旧版 PowerPoint 和其他软件退成淡入淡出。"""
    xml = (
        '<mc:AlternateContent xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">'
        '<mc:Choice xmlns:p159="http://schemas.microsoft.com/office/powerpoint/2015/09/main" Requires="p159">'
        '<p:transition xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" '
        f'xmlns:p14="http://schemas.microsoft.com/office/powerpoint/2010/main" spd="slow" p14:dur="{ms}">'
        '<p159:morph option="byObject"/></p:transition></mc:Choice>'
        '<mc:Fallback><p:transition xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" spd="slow">'
        "<p:fade/></p:transition></mc:Fallback></mc:AlternateContent>"
    )
    el = etree.fromstring(xml)
    sld = s._element
    anchor = sld.find(qn("p:clrMapOvr"))
    (anchor if anchor is not None else sld.find(qn("p:cSld"))).addnext(el)


def notes(s, txt: str) -> None:
    s.notes_slide.notes_text_frame.text = txt


def progress_x(page: int) -> float:
    return L + (page - 1) / (TOTAL - 1) * CW


def shot(s, file: str, x, y, w=None, h=None, *, name, descr, radius=None, border="rule"):
    """截图：圆角（裁成圆角矩形）、细边框。radius 是圆角半径（英寸）。"""
    im = Image.open(SHOTS / file)
    if w is None:
        w = h * im.width / im.height
    if h is None:
        h = w * im.height / im.width
    pic = picture(s, SHOTS / file, x, y, w, h, name=name, descr=descr)
    geom = pic._element.spPr.find(qn("a:prstGeom"))
    geom.set("prst", "roundRect")
    av = geom.find(qn("a:avLst"))
    if av is None:
        av = etree.SubElement(geom, qn("a:avLst"))
    r = radius if radius is not None else 0.06
    etree.SubElement(av, qn("a:gd"), name="adj", fmla=f"val {round(r / min(w, h) * 100000)}")
    pic.line.color.rgb = rgb(border)
    pic.line.width = Pt(0.75)
    return pic, (x, y, w, h)


PHONE_R = 66 / 716  # 手机截图的圆角半径 / 宽度（盖住模拟器录屏四角的黑边）


def phone(s, file, x, y, w, *, name, descr):
    return shot(s, file, x, y, w, None, name=name, descr=descr, radius=w * PHONE_R)


# ---------------------------------------------------------------- 页面骨架


def header(s, page: int, kicker: str) -> None:
    text(s, L, 0.5, 8, 0.3, [{"text": kicker, "size": 11, "color": "sub", "role": "kicker", "track": 1}], name="!!kicker")
    text(s, R - 1.5, 0.5, 1.5, 0.3,
         [{"text": f"{page:02d} / {TOTAL}", "size": 10, "color": "faint", "align": "r", "role": "kicker", "track": 1}],
         name="!!pageno")
    picture(s, RULE_PNG, L - 0.05, 0.88, CW + 0.1, 0.14, name="!!line")
    dot(s, progress_x(page), 0.95, 0.13, name="!!dot")


LH = 1.24  # 等线的行高：1 倍行距时约为字号的 1.24 倍（样片里实测）


def line_h(size: float, ls: float) -> float:
    return size / 72 * ls * LH


def title(s, lines, *, size=34, x=L, y=1.3, w=CW, h=None, name="!!title", role="title", ls=1.15):
    """标题放在版式的标题占位符里。lines 可以是一行或几行（几段）。"""
    ph = s.shapes.title
    ph.name = name
    lines = [lines] if isinstance(lines, str) else list(lines)
    h = h or (line_h(size, ls) * len(lines) + 0.05)
    ph.left, ph.top, ph.width, ph.height = Inches(x), Inches(y), Inches(w), Inches(h)
    paras = [ln if isinstance(ln, dict) else {"text": ln} for ln in lines]
    for p in paras:
        p.setdefault("size", size)
        p.setdefault("role", role)
        p.setdefault("ls", ls)
    fill(ph.text_frame, paras)
    return ph


def foot(s, txt: str, y=6.85) -> None:
    text(s, L, y, CW, 0.35, [{"text": txt, "size": 9, "color": "faint"}], name="!!foot")


def highlight_title(s, ph, before: str, word: str, *, name, size=34, line=0, y0=1.3, ls=1.15):
    """标题里某几个字下面一道荧光笔：用字体文件量出位置（比例取自样片：34 磅标题下移 0.32、高 0.3 英寸）。"""
    x = L + adv(before, "title", size)
    w = adv(word, "title", size)
    y = y0 + line * line_h(size, ls) + size / 72 * 0.678
    return mark(s, name, sk.highlight, x - 0.1, y, w + 0.22, size / 72 * 0.635, under=ph)


def stat(s, x, y, w, value, unit, label, *, vsize=34, name, lsize=11, note=None):
    paras = [{"runs": [{"text": value, "size": vsize, "role": "num"},
                       {"text": ("  " + unit) if unit else "", "size": 12, "color": "sub"}], "after": 2, "ls": 1.0},
             {"text": label, "size": lsize, "color": "sub", "ls": 1.25}]
    if note:
        paras.append({"text": note, "size": lsize - 1, "color": "faint", "ls": 1.25})
    return text(s, x, y, w, vsize / 72 * 1.3 + 0.6, paras, name=name)


# ---------------------------------------------------------------- 主题、节


def set_theme(prs: Presentation) -> None:
    part = prs.slide_master.part.part_related_by(RT.THEME)
    root = etree.fromstring(part.blob)
    ns = {"a": A_NS}
    scheme = root.find(".//a:clrScheme", ns)
    scheme.set("name", "InchWay Sketch")
    colors = dict(dk1="1E1E1E", lt1="FFFFFF", dk2="1E1E1E", lt2="FAF8F3", accent1="F2B705", accent2="66666A",
                  accent3="9D9A92", accent4="D3CEC2", accent5="B83A2E", accent6="3B7A1E", hlink="1E1E1E",
                  folHlink="66666A")
    for tag, hexv in colors.items():
        el = scheme.find(f"a:{tag}", ns)
        for child in list(el):
            el.remove(child)
        etree.SubElement(el, f"{{{A_NS}}}srgbClr").set("val", hexv)
    fonts = root.find(".//a:fontScheme", ns)
    fonts.set("name", "InchWay Sketch")
    for which in ("majorFont", "minorFont"):
        f = fonts.find(f"a:{which}", ns)
        f.find("a:latin", ns).set("typeface", "DengXian")
        f.find("a:ea", ns).set("typeface", "DengXian")
        for font in f.findall("a:font", ns):
            if font.get("script") in ("Hans", "Hant"):
                font.set("typeface", "DengXian")
    root.set("name", "InchWay Sketch")
    part._blob = etree.tostring(root, xml_declaration=True, encoding="UTF-8", standalone=True)
    bg = prs.slide_master.background.fill
    bg.solid()
    bg.fore_color.rgb = rgb("bg")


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
        sec.set("id", "{" + str(uuid.uuid5(uuid.NAMESPACE_URL, "inchway-deck-" + name)).upper() + "}")
        ids = etree.SubElement(sec, f"{{{P14_NS}}}sldIdLst")
        for sl in slides:
            etree.SubElement(ids, f"{{{P14_NS}}}sldId").set("id", str(sl.slide_id))


# ---------------------------------------------------------------- 图表


def chart_frame(gf, layout) -> None:
    """图表：等线、无底色无边框、绘图区手动布局。"""
    cs = gf.chart._chartSpace
    for defrpr in cs.iter(f"{{{A_NS}}}defRPr"):
        for tag in ("latin", "ea"):
            el = defrpr.find(f"{{{A_NS}}}{tag}")
            if el is None:
                el = etree.SubElement(defrpr, f"{{{A_NS}}}{tag}")
            el.set("typeface", "DengXian")
    nofill = f'<c:spPr xmlns:c="{C_NS}" xmlns:a="{A_NS}"><a:noFill/><a:ln><a:noFill/></a:ln></c:spPr>'
    chart_el = cs.find(f"{{{C_NS}}}chart")
    plot_area = chart_el.find(f"{{{C_NS}}}plotArea")
    for parent in (cs, plot_area):
        old = parent.find(f"{{{C_NS}}}spPr")
        if old is not None:
            parent.remove(old)
    chart_el.addnext(etree.fromstring(nofill))  # chartSpace 里 spPr 在 chart 之后，plotArea 里在各坐标轴之后
    plot_area.append(etree.fromstring(nofill))
    rc = cs.find(f"{{{C_NS}}}roundedCorners")
    if rc is None:
        rc = etree.Element(f"{{{C_NS}}}roundedCorners")
        cs.insert(0, rc)
    rc.set("val", "0")
    lay = plot_area.find(f"{{{C_NS}}}layout")
    if lay is None:
        lay = etree.Element(f"{{{C_NS}}}layout")
        plot_area.insert(0, lay)
    for c in list(lay):
        lay.remove(c)
    lx, ly, lw, lh = layout
    lay.append(etree.fromstring(
        f'<c:manualLayout xmlns:c="{C_NS}"><c:layoutTarget val="inner"/><c:xMode val="edge"/><c:yMode val="edge"/>'
        f'<c:x val="{lx}"/><c:y val="{ly}"/><c:w val="{lw}"/><c:h val="{lh}"/></c:manualLayout>'
    ))


def axis_style(ax, *, line=True) -> None:
    ax.major_tick_mark = XL_TICK_MARK.NONE
    if line:
        ax.format.line.color.rgb = rgb("rule")
        ax.format.line.width = Pt(0.75)
    else:
        ax.format.line.fill.background()


def data_label(series, idx, label, pos, *, role="body", color="sub", size=10):
    dl = series.points[idx].data_label
    dl.has_text_frame = True
    dl.position = pos
    r = dl.text_frame.paragraphs[0].add_run()
    r.text = label
    set_font(r, role, size, color)


EXP2 = [  # F1 随恶意用户占比（ml/reports/exp2/exp2-summary.md，3 个种子的均值）
    ("计数阈值", [0.429, 0.304, 0.211, 0.157, 0.128]),
    ("只看 AI", [0.468, 0.359, 0.288, 0.238, 0.196]),
    ("多数投票", [0.640, 0.472, 0.309, 0.199, 0.123]),
    ("本文方法", [0.846, 0.840, 0.815, 0.825, 0.755]),
]
EXP2_LAYOUT = (0.075, 0.05, 0.74, 0.83)


def chart_exp2(s, x, y, w, h):
    cd = CategoryChartData()
    cd.categories = ["0%", "10%", "20%", "30%", "40%"]
    for n, v in EXP2:
        cd.add_series(n, v)
    gf = s.shapes.add_chart(XL_CHART_TYPE.LINE_MARKERS, Inches(x), Inches(y), Inches(w), Inches(h), cd)
    gf.name = "F1折线图"
    gf._element.find(".//" + qn("p:cNvPr")).set(
        "descr", "折线图：F1 随恶意用户占比的变化。恶意用户从 0% 增加到 40%，本文方法从 0.846 降到 0.755；"
                 "多数投票从 0.640 降到 0.123，只看 AI 从 0.468 降到 0.196，计数阈值从 0.429 降到 0.128。")
    ch = gf.chart
    ch.has_legend = False
    ch.has_title = False
    ch.font.size = Pt(9)
    ch.font.color.rgb = rgb("sub")
    ch.font.name = "DengXian"
    va = ch.value_axis
    va.minimum_scale, va.maximum_scale, va.major_unit = 0, 1.0, 0.2
    va.has_major_gridlines = True
    va.major_gridlines.format.line.color.rgb = rgb("grid")
    va.major_gridlines.format.line.width = Pt(0.5)
    axis_style(va, line=False)
    va.tick_labels.number_format = "0.0"
    va.tick_labels.number_format_is_linked = False
    axis_style(ch.category_axis)
    for sr in ch.plots[0].series:
        ours = sr.name == "本文方法"
        sr.smooth = False
        sr.format.line.color.rgb = rgb("ink" if ours else "base")
        sr.format.line.width = Pt(2.75 if ours else 1.25)
        sr.marker.style = XL_MARKER_STYLE.NONE
        # 直接在线旁标名字，不用图例；多数投票和计数阈值末端几乎重合，多数投票标在起点上方
        idx, pos = {"本文方法": (4, XL_LABEL_POSITION.ABOVE), "只看 AI": (4, XL_LABEL_POSITION.ABOVE),
                    "计数阈值": (4, XL_LABEL_POSITION.BELOW), "多数投票": (0, XL_LABEL_POSITION.ABOVE)}[sr.name]
        data_label(sr, idx, sr.name, pos, role="label" if ours else "body", color="ink" if ours else "sub")
        if ours:
            m = sr.points[2].marker
            m.style = XL_MARKER_STYLE.CIRCLE
            m.size = 9
            m.format.fill.solid()
            m.format.fill.fore_color.rgb = rgb("accent")
            m.format.line.color.rgb = rgb("ink")
            m.format.line.width = Pt(1.25)
    chart_frame(gf, EXP2_LAYOUT)
    return gf


def cat_point(x, y, w, h, i, v, layout=EXP2_LAYOUT, n=5):
    """类别图里第 i 个类别、取值 v 的点在页面上的位置（英寸）。"""
    lx, ly, lw, lh = layout
    return x + (lx + (i + 0.5) / n * lw) * w, y + (ly + (1 - v) * lh) * h


# 可信度曲线：式 (2-2)、(2-3)，表 4-5 的算例
PRIOR, HALF_LIFE_H = 0.3, 2.0  # A01 盲道被车辆占压：先验 0.3，半衰期 2 小时（附录 E）
P_FIRST, P_SECOND, T_SECOND_H = 0.706, 0.894, 1 / 3  # 表 4-5 的前两个算例
X_MAX_H = 6.5
CRED_LAYOUT = (0.085, 0.04, 0.72, 0.8)


def logit(p: float) -> float:
    return math.log(p / (1 - p))


def sigmoid(z: float) -> float:
    return 1 / (1 + math.exp(-z))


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


def chart_cred(s, x, y, w, h):
    cd = XyChartData()
    sr = cd.add_series("可信度")
    for tx, py in curve():
        sr.add_data_point(round(tx, 4), round(py, 4))
    for nm, th in (("生效 0.75", 0.75), ("保持 0.60", 0.60), ("失效 0.40", 0.40)):
        t = cd.add_series(nm)
        t.add_data_point(0, th)
        t.add_data_point(X_MAX_H, th)
    gf = s.shapes.add_chart(XL_CHART_TYPE.XY_SCATTER_LINES_NO_MARKERS, Inches(x), Inches(y), Inches(w), Inches(h), cd)
    gf.name = "可信度曲线"
    gf._element.find(".//" + qn("p:cNvPr")).set(
        "descr", "折线图：一个“盲道被车辆占压”事件的可信度随时间的变化。第 0 分钟一人上报，可信度 0.706，疑似；"
                 "第 20 分钟第二人上报，升到 0.894，生效；之后没人确认，按 2 小时半衰期回落，"
                 "约第 2.8 小时低于 0.60 回到疑似，约第 5.8 小时低于 0.40 失效。")
    ch = gf.chart
    ch.has_legend = False
    ch.font.size = Pt(9)
    ch.font.color.rgb = rgb("sub")
    ch.font.name = "DengXian"
    va, xa = ch.value_axis, ch.category_axis
    va.minimum_scale, va.maximum_scale, va.major_unit = 0.0, 1.0, 0.2
    va.has_major_gridlines = True
    va.major_gridlines.format.line.color.rgb = rgb("grid")
    va.major_gridlines.format.line.width = Pt(0.5)
    va.tick_labels.number_format, va.tick_labels.number_format_is_linked = "0.0", False
    axis_style(va, line=False)
    xa.minimum_scale, xa.maximum_scale, xa.major_unit = 0.0, X_MAX_H, 1.0
    xa.tick_labels.number_format, xa.tick_labels.number_format_is_linked = '0"h"', False
    xa.has_major_gridlines = False
    axis_style(xa)
    styles = [("ink", 2.75, None), ("ink", 1.0, MSO_LINE_DASH_STYLE.DASH), ("base", 1.0, MSO_LINE_DASH_STYLE.DASH),
              ("base", 1.0, MSO_LINE_DASH_STYLE.DASH)]
    for i, (series, (c, wdt, dash)) in enumerate(zip(ch.plots[0].series, styles, strict=True)):
        series.smooth = False
        series.marker.style = XL_MARKER_STYLE.NONE
        series.format.line.color.rgb = rgb(c)
        series.format.line.width = Pt(wdt)
        if dash:
            series.format.line.dash_style = dash
            data_label(series, 1, series.name, XL_LABEL_POSITION.RIGHT, color="ink" if i == 1 else "sub", size=9.5)
    chart_frame(gf, CRED_LAYOUT)
    return gf


def xy_point(x, y, w, h, t, p, layout=CRED_LAYOUT):
    lx, ly, lw, lh = layout
    return x + (lx + t / X_MAX_H * lw) * w, y + (ly + (1 - p) * lh) * h


# ---------------------------------------------------------------- 共用内容

COVER = dict(
    title="寸步无碍",
    en="InchWay",
    sub="城市“微尺度”无障碍路网众包感知与协同出行平台",
    slogan="让每一个寸步难行的人，寸步无碍",
    course="24 级软件工程期末大作业 · 2026 年 12 月",
    teacher="指导教师　邵秀凤",
    team="组长　张千硕　　组员　解宇翔　张智颖　郑学富　杨翼翔",
)
ART_K = 0.9  # 封面插画缩放：画布 5.4×5.6 英寸，近处砖边在 5.27 英寸处，最右的内容在 4.83 英寸处
Y_GROUND = 5.05  # 封面和结尾横线的高度；插画的近处砖边落在线上


def cover_art(s) -> None:
    picture(s, COVER_PNG, R - 4.83 * ART_K, Y_GROUND - 5.27 * ART_K, 5.4 * ART_K, None, name="!!art")
    picture(s, RULE_WIDE_PNG, -0.05, Y_GROUND - 0.07, W + 0.1, 0.14, name="!!line")


# ---------------------------------------------------------------- 各页


def build() -> Presentation:
    prs = Presentation()
    prs.slide_width, prs.slide_height = Inches(W), Inches(H)
    prs.core_properties.title = "寸步无碍（InchWay）答辩"
    prs.core_properties.author = "寸步无碍项目组"
    set_theme(prs)
    layout = prs.slide_layouts[5]  # 只有标题
    sections: list[tuple[str, list]] = []

    def new(section: str, *, transition=True):
        s = prs.slides.add_slide(layout)
        if not sections or sections[-1][0] != section:
            sections.append((section, []))
        sections[-1][1].append(s)
        if transition:
            morph(s)
        return s

    # 1 封面 ----------------------------------------------------------------
    s = new("开场", transition=False)
    text(s, L, 1.55, 6.6, 0.4, [{"text": COVER["en"], "size": 14, "color": "sub", "role": "kicker", "track": 1.2}],
         name="英文名")
    title(s, COVER["title"], size=80, x=L - 0.04, y=1.95, w=6.6, h=1.55, name="封面标题", role="display", ls=1.0)
    text(s, L, 3.55, 6.6, 0.9, [{"text": COVER["sub"], "size": 20, "color": "sub", "role": "light", "ls": 1.3}],
         name="副标题")
    cover_art(s)
    dot(s, L + 0.065, Y_GROUND, 0.16, name="!!dot")
    text(s, L, 5.38, 5.5, 0.4, [{"text": COVER["slogan"], "size": 16}], name="口号")
    text(s, 6.2, 5.38, R - 6.2, 1.2, [
        {"text": COVER["course"], "size": 11, "color": "sub", "align": "r", "after": 4},
        {"text": COVER["teacher"], "size": 11, "color": "sub", "align": "r", "after": 4},
        {"text": COVER["team"], "size": 11, "color": "sub", "align": "r"},
    ], name="答辩信息")
    notes(s, "开场 20 秒：项目名、口号。“寸步无碍”把城市“最后一米”的动态障碍变成可感知、可信、可绕行、可治理的数据。")

    # 2 场景 ----------------------------------------------------------------
    s = new("开场")
    header(s, 2, "场景　出站后的最后一百米")
    head = "地图回答“走哪条路”，不回答“这一米能不能过”"
    ph = title(s, head)
    highlight_title(s, ph, "地图回答“走哪条路”，不回答“", "这一米能不能过", name="场景标题荧光笔")
    scenes = [
        (sk.scene_stairs, "出入口只有楼梯",
         "花庄站 A 口的直梯暂停使用；\n导航只把人带到最近的出入口，\n轮椅用户到了才知道要折返。", "痛点 P3：出站后的“最后一段”"),
        (sk.scene_car, "盲道被车占着",
         "电动车、私家车压在盲道上，\n地铁口尤其集中；\n视障者只能离开盲道摸索着走。", "痛点 P1：盲道被占、断开、铺错"),
        (sk.scene_crossing, "想找人带一段",
         "过马路是视障者出行的第一难；\n地铁的人工协助要等，\n附近愿意帮忙的人又不知道。", "痛点 P7、P8：过街，依赖陪同和求助"),
    ]
    colw, gap = 3.55, (CW - 3 * 3.55) / 2
    for i, (fn, head_i, body, tag) in enumerate(scenes):
        x = L + i * (colw + gap)
        mark(s, f"场景{i + 1}插图", fn, x, 2.35, 2.4, 1.6)
        text(s, x, 4.25, colw, 2.3, [
            {"runs": [{"text": f"0{i + 1}", "size": 12, "role": "kicker", "color": "faint", "track": 1},
                      {"text": "　" + head_i, "size": 16, "role": "label"}], "after": 6},
            {"text": body, "size": 12, "color": "sub", "ls": 1.35, "after": 6},
            {"text": tag, "size": 10, "color": "faint"},
        ], name=f"场景{i + 1}")
    foot(s, "场景由第 1 章表 1-1 的痛点组合而成（43 条公开证据归纳出 8 类痛点）；花庄站 A 口直梯暂停来自公开信息。")
    notes(s, "用一个人一天里会碰到的三件事引出问题：出站、上盲道、过路口。三件事分别对应表 1-1 的 P3、P1、P7 和 P8。"
             "标题是整个项目要回答的问题：地图回答“走哪条路”，不回答“这一米能不能过”。")

    # 3 需求 ----------------------------------------------------------------
    s = new("开场")
    header(s, 3, "需求")
    title(s, "需要的人多，障碍变得快，众包数据又不可信")
    text(s, L - 0.05, 2.25, 5.2, 1.3, [{"runs": [{"text": "8500", "size": 84, "role": "num"},
                                                   {"text": " 万", "size": 28, "role": "light", "color": "sub"}],
                                         "ls": 1.0}], name="大数字")
    text(s, L, 3.6, 5.0, 0.8, [
        {"text": "残疾人（按第二次全国残疾人抽样调查推算）", "size": 14, "after": 3},
        {"text": "视力残疾 1263 万，肢体残疾 2472 万", "size": 11.5, "color": "sub"},
    ], name="大数字说明")
    stat(s, L, 4.75, 2.4, "23.0%", "", "60 岁及以上人口占比", vsize=30, name="小数字1", note="3.23 亿人（2025 年末）")
    stat(s, L + 2.55, 4.75, 2.6, "8", "类", "出行痛点", vsize=30, name="小数字2", note="从 43 条公开证据中归纳")
    gaps = [
        ("地图不回答“能不能过”", "主流地图只回答走哪条路，不提供盲道、坡道、电梯此刻的状况"),
        ("障碍变得快", "单车压盲道是小时级，电梯检修是天级；一次性的投诉很快过时"),
        ("三拨人互不知道", "路人看得见，残障者绕不开，市政不知道"),
        ("众包数据不可信", "有误报、过时和恶意上报；随手拍只管报、不管用，数据不回流到出行服务"),
    ]
    for i, (hd, body) in enumerate(gaps):
        y = 2.35 + i * 1.02
        text(s, 6.35, y + 0.02, 0.5, 0.3, [{"text": f"0{i + 1}", "size": 12, "color": "faint", "role": "kicker",
                                            "track": 1}], name=f"矛盾{i + 1}编号")
        text(s, 6.9, y, R - 6.9, 0.95, [
            {"text": hd, "size": 15, "role": "label", "after": 3},
            {"text": body, "size": 11.5, "color": "sub", "ls": 1.3},
        ], name=f"矛盾{i + 1}")
    foot(s, "数据：国家统计局 2025 年末人口数据；中国残联第二次全国残疾人抽样调查；项目组检索 2024–2026 年的公开资料（第 1.1 节）。")
    notes(s, "左边的数字说明人多：残疾人约 8500 万，60 岁及以上占 23.0%，还有推婴儿车、拉行李箱的人。"
             "右边四个矛盾是本项目要解决的：地图不回答、障碍变得快、三拨人互不知道、众包数据不可信。出处见第 1.1 节。")

    # 4 三端 ----------------------------------------------------------------
    s = new("开场")
    header(s, 4, "定位　可感知、可信、可绕行、可治理")
    title(s, "三端分工：公众发现，市政整改，受助者绕行和求助")
    colw, gap = 3.6, (CW - 3 * 3.6) / 2
    ph_h, base_y = 3.05, 5.3
    pw = ph_h * 780 / 1688
    cols = [
        ("h5-home.jpg", "UniApp 小程序 / H5", "公众、志愿者、轮椅和婴儿车用户", "随手拍上报 · 画像路线 · 志愿者接单",
         "UniApp 首页：随手拍入口和附近障碍地图"),
        ("web-map.jpg", "Web 管理端", "市政、物业、公益运营", "AI 初筛加人工复核 · 派单整改 · 风险看板",
         "Web 管理端障碍事件地图：一个盲道被车辆占压事件，生效，可信度 92%，独立上报 3 人"),
        ("hm-home.jpg", "鸿蒙原生端", "视障和行动障碍者", "两级预警 · 一键求助 · 端侧盲道引导",
         "鸿蒙端首页：开始出行、盲道引导、红绿灯辅助、呼叫志愿者"),
    ]
    for i, (f, name, who, what, descr) in enumerate(cols):
        x = L + i * (colw + gap)
        if f.startswith("web"):
            pic, box = shot(s, f, x, 0, colw, None, name=f"三端{i + 1}截图", descr=descr, radius=0.08)
            pic.top = Inches(base_y - box[3])
        else:
            phone(s, f, x + (colw - pw) / 2, base_y - ph_h, pw, name=f"三端{i + 1}截图", descr=descr)
        text(s, x, base_y + 0.22, colw, 1.2, [
            {"text": name, "size": 14, "role": "label", "align": "c", "after": 3},
            {"text": who, "size": 11.5, "color": "sub", "align": "c", "after": 2},
            {"text": what, "size": 11.5, "color": "sub", "align": "c"},
        ], name=f"三端{i + 1}说明")
    # 两段手绘箭头：公众上报 → 管理端；管理端 → 受助者（可信的路况），高度在网页截图的中部
    ay = base_y - 2.025 / 2 - 0.2
    for i, lab in enumerate(("上报", "可信的路况")):
        x1 = L + (colw + pw) / 2 + 0.12 if i == 0 else L + colw * 2 + gap + 0.12
        x2 = L + (colw + gap) - 0.12 if i == 0 else L + 2 * (colw + gap) + (colw - pw) / 2 - 0.12
        mark(s, f"三端箭头{i + 1}", sk.arrow, x1, ay, x2 - x1, 0.32, (0.02, 0.62), (0.5, 0.15), (0.98, 0.62))
        text(s, x1, ay - 0.3, x2 - x1, 0.28, [{"text": lab, "size": 10, "color": "sub", "align": "c"}],
             name=f"三端箭头{i + 1}说明")
    notes(s, "三端分工：UniApp 面向公众和志愿者，负责发现、上报和绕行；Web 端面向市政和运营，负责复核和整改；"
             "鸿蒙端面向视障和行动障碍者，用可信的路况做预警，并一键求助，求助由 UniApp 上的志愿者接单。数据在三端之间闭环。")

    # 5 架构 ----------------------------------------------------------------
    s = new("系统与算法")
    header(s, 5, "架构")
    title(s, "三端共用一个后端，融合引擎能单独拿出来仿真")
    ox, oy = L, 2.15  # 线框图原点
    main_w, gap_b = 9.4, 0.25
    bw = (main_w - 2 * gap_b) / 3
    rx, rw = L + main_w + 0.4, CW - main_w - 0.4
    clients = [("UniApp", "微信小程序 · H5"), ("鸿蒙原生端", "ArkTS · Stage 模型"), ("Web 管理端", "Vue 3 · 高德地图")]
    stores = [("PostgreSQL + PostGIS + pgRouting", "事件、证据、路网"), ("Redis", "在线志愿者、实时位置"),
              ("RustFS（S3 协议）", "原图私有桶、打码图")]
    y_cli, h_row, y_be, h_be, y_st = 2.15, 0.72, 3.35, 1.62, 5.42
    items = []
    for i in range(3):
        x = L + i * (bw + gap_b)
        items.append({"box": (x - ox, y_cli - oy, bw, h_row)})
        items.append({"box": (x - ox, y_st - oy, bw, h_row)})
        cx = x + bw / 2 - ox
        items.append({"arrow": [(cx, y_cli + h_row + 0.06 - oy), (cx, y_be - 0.06 - oy)]})
        items.append({"arrow": [(cx, y_be + h_be + 0.06 - oy), (cx, y_st - 0.06 - oy)]})
    items.append({"box": (0, y_be - oy, main_w, h_be)})
    y_ai, h_ai = 3.78, 0.78
    items.append({"box": (rx - ox, y_cli - oy, rw, h_row)})
    items.append({"box": (rx - ox, y_ai - oy, rw, h_ai)})
    items.append({"arrow": [(main_w + 0.06, y_ai + h_ai / 2 - oy), (rx - ox - 0.06, y_ai + h_ai / 2 - oy)]})
    items.append({"arrow": [(rx + rw / 2 - ox, y_ai - 0.06 - oy), (rx + rw / 2 - ox, y_cli + h_row + 0.06 - oy)]})
    mods = [("上报与识别网关", ""), ("融合引擎", "fusion-core"), ("画像路由", "pgRouting"),
            ("复核与工单", ""), ("求助与推送", "WebSocket"), ("演示时钟", "注入 Clock")]
    mx0, mcol = L + 0.3, (main_w - 0.6) / 3
    wash_w = adv("融合引擎", "body", 12.5) + adv("　fusion-core", "body", 10.5) + 0.24
    items.append({"wash": (mx0 + mcol - 0.12 - ox, 4.0 - 0.07 - oy, wash_w, 0.42), "alpha": 0.55})
    mark(s, "架构线框", sk.frame, ox, oy, CW, 4.5, items)
    for i, (a, b) in enumerate(clients):
        x = L + i * (bw + gap_b)
        text(s, x, y_cli, bw, h_row, [{"text": a, "size": 13, "role": "label", "align": "c", "after": 1},
                                      {"text": b, "size": 10.5, "color": "sub", "align": "c"}],
             name=f"客户端{i + 1}", anchor="m")
    for i, (a, b) in enumerate(stores):
        x = L + i * (bw + gap_b)
        text(s, x, y_st, bw, h_row, [{"text": a, "size": 12.5, "role": "label", "align": "c", "after": 1},
                                     {"text": b, "size": 10.5, "color": "sub", "align": "c"}],
             name=f"存储{i + 1}", anchor="m")
    text(s, L + 0.3, y_be + 0.16, 6, 0.4, [{"runs": [{"text": "Spring Boot 后端", "size": 14, "role": "label"},
                                                      {"text": "　Java 17", "size": 11, "color": "sub"}]}],
         name="后端")
    for i, (a, b) in enumerate(mods):
        x, y = mx0 + (i % 3) * mcol, 4.0 + (i // 3) * 0.5
        text(s, x, y, mcol, 0.35, [{"runs": [{"text": a, "size": 12.5},
                                             {"text": ("　" + b) if b else "", "size": 10.5, "color": "sub"}]}],
             name=f"后端模块{i + 1}")
    text(s, rx, y_cli, rw, h_row, [{"text": "千问 · 智谱 · 豆包", "size": 12.5, "role": "label", "align": "c", "after": 1},
                                   {"text": "OpenAI 兼容接口", "size": 10.5, "color": "sub", "align": "c"}],
         name="大模型平台", anchor="m")
    text(s, rx, y_ai, rw, h_ai, [{"text": "Python AI 服务", "size": 12.5, "role": "label", "align": "c", "after": 1},
                                 {"text": "打码 · 去重 · 识别", "size": 10.5, "color": "sub", "align": "c"}],
         name="AI服务", anchor="m")
    text(s, rx, y_st - 0.02, rw, 1.2, [
        {"text": "约定", "size": 11, "role": "label", "after": 3},
        {"text": "库里坐标一律 WGS-84", "size": 10, "color": "sub", "ls": 1.3},
        {"text": "取时间只用注入的 Clock", "size": 10, "color": "sub", "ls": 1.3},
        {"text": "fusion-core 不依赖 Spring", "size": 10, "color": "sub", "ls": 1.3},
        {"text": "对象存储只走 S3 协议", "size": 10, "color": "sub", "ls": 1.3},
    ], name="约定")
    foot(s, "AI_MODE=auto：Python 服务失败时后端直连备用平台；两条路都失败时上报照样提交，先进人工复核。")
    notes(s, "从上到下：三端经同一套接口访问后端；后端里融合引擎是纯 Java，不依赖 Spring，便于测试和仿真复用；"
             "大模型经 Python 服务调用（先打码），失败时后端直连备用平台。数据层是 PostgreSQL 加空间扩展、Redis 和 S3 对象存储。")

    # 6 感知 ----------------------------------------------------------------
    s = new("系统与算法")
    header(s, 6, "感知　实验一")
    title(s, "大模型只做初筛：校准以后，作为一条打折的证据")
    steps = [
        ("隐私打码", "人脸打码、去掉照片里的位置；\n模型只看打码图，原图放私有桶"),
        ("三家识别", "千问默认、豆包备用、智谱对照；\n统一输出类型、严重度和把握"),
        ("按模型校准", "保序回归把自报的把握\n换成“有障碍”的概率"),
        ("一条证据", "进融合时 AI 项打 0.6 折，\n和上报者的信誉一起算"),
    ]
    colw = 2.62
    gap = (CW - 4 * colw) / 3
    for i, (hd, body) in enumerate(steps):
        x = L + i * (colw + gap)
        text(s, x, 2.3, colw, 1.9, [
            {"text": str(i + 1), "size": 30, "role": "num", "color": "faint", "ls": 1.0, "after": 4},
            {"text": hd, "size": 15, "role": "label", "after": 4},
            {"text": body, "size": 11.5, "color": "sub", "ls": 1.35},
        ], name=f"感知步骤{i + 1}")
        if i < 3:
            mark(s, f"感知箭头{i + 1}", sk.arrow, x + 0.5, 2.45, colw + gap - 0.75, 0.3,
                 (0.02, 0.6), (0.5, 0.2), (0.97, 0.55))
    sep_y = 4.55
    text(s, L - 0.04, sep_y, 3.6, 1.2, [{"text": "42.6%", "size": 60, "role": "num", "ls": 1.0}], name="实验一数字1")
    text(s, L, sep_y + 1.12, 3.6, 0.8, [
        {"text": "三家模型里最好的 Top-1", "size": 12, "after": 2},
        {"runs": [{"text": "目标 80%，", "size": 11, "color": "sub"}, {"text": "没有达到", "size": 11, "color": "ink",
                                                                     "bold": True}]},
    ], name="实验一数字1说明")
    w_target = adv("目标 80%，", "body", 11)
    mark(s, "没有达到下划线", sk.underline, L + w_target - 0.03, sep_y + 1.12 + 0.43, adv("没有达到", "label", 11) + 0.08, 0.1)
    # 右边两个数字比 42.6% 小，说明文字和 42.6% 的说明对齐
    stat(s, 4.75, sep_y + 0.52, 3.9, "0.403 → 0.080", "", "千问校准前后的 ECE（越小，说的把握越准）", vsize=34,
         name="实验一数字2")
    stat(s, 9.05, sep_y + 0.52, 3.4, "6", "次", "补充实验，按事先定的标准都没有采用", vsize=34, name="实验一数字3")
    foot(s, "实验一：WOTR 公开图片 243 张，负责人按标注规则逐张确认（校准集 95 张、测试集 148 张）；第 4.3.1 节。")
    notes(s, "大模型的准确率没有达到目标，这一点如实讲：主要错在把不构成障碍的照片也判成有障碍。"
             "所以系统不让 AI 单独定案：校准以后作为一条打了折的证据进入融合。车牌还没打码，正式上线前补齐。"
             "提示词 v2、豆包 2.1-lite、三家组合、深度思考、更大的模型、多次采样投票六次补充实验，都按事先定的标准判定，"
             "都没有采用。")

    # 7 融合 ----------------------------------------------------------------
    s = new("系统与算法")
    header(s, 7, "融合　核心算法")
    title(s, "证据在对数几率上相加，没人确认就按半衰期回落")

    def fm(*parts, size=18):
        runs = []
        for part in parts:
            if isinstance(part, tuple):
                runs.append({"text": part[1], "sub": part[0] == "_", "sup": part[0] == "^"})
            else:
                runs.append({"text": part})
        return {"runs": runs, "size": size, "role": "math", "after": 4, "ls": 1.2}

    cards = [
        ("证据相加", [fm("ℓ = ln [P / (1 − P)]"), fm("δ = w", ("_", "u"), " max(0, logit r) + w", ("_", "a"), " logit p",
                                                    size=15.5)],
         "r 是上报者信誉，p 是校准后的 AI 概率；\nAI 和用户看同一张照片，AI 项打 0.6 折；\n信誉不高于 0.5 的人，上报这一项为 0。"),
        ("按类型衰减", [fm("ℓ(t) = ℓ", ("_", "0"), " + (ℓ", ("_", "k"), " − ℓ", ("_", "0"), ") · 2", ("^", "−Δt / T½"))],
         "没有新证据，就按类型的半衰期回到先验：\n车辆压盲道 2 小时，电梯停用 24 小时；\n盲道中断这类永久障碍不衰减。"),
        ("迟滞判定", [fm("生效 ≥ 0.75，保持 ≥ 0.60"), fm("失效 < 0.40")],
         "进出生效用两个阈值，附近波动不会来回翻转；\n跌破阈值的时刻直接解出，\n定时任务只结算到期的事件。"),
    ]
    colw = 3.6
    gap = (CW - 3 * colw) / 2
    for i, (hd, fms, body) in enumerate(cards):
        x = L + i * (colw + gap)
        text(s, x, 2.3, colw, 0.4, [{"runs": [{"text": f"0{i + 1}", "size": 12, "role": "kicker", "color": "faint",
                                               "track": 1}, {"text": "　" + hd, "size": 16, "role": "label"}]}],
             name=f"融合{i + 1}标题")
        text(s, x, 2.85, colw, 1.0, fms, name=f"融合{i + 1}公式")
        text(s, x, 3.95, colw, 1.4, [{"text": body, "size": 11.5, "color": "sub", "ls": 1.35}], name=f"融合{i + 1}说明")
    l1 = "上报者信誉：复核证实 α + 1，驳回 β + 2，每周向先验收缩 2%。"
    l2a, l2b = "刷单无效：低信誉账号用相似照片连报 5 次，可信度", "只到 0.69，仍是疑似"
    rep = text(s, L, 5.55, CW, 0.75, [
        {"runs": [{"text": "上报者信誉：", "size": 13, "role": "label"}, {"text": l1[6:], "size": 13}], "after": 5},
        {"runs": [{"text": "刷单无效：", "size": 13, "role": "label"}, {"text": l2a[5:] + l2b + "。", "size": 13}]},
    ], name="信誉")
    x_hl = L + adv("刷单无效：", "label", 13) + adv(l2a[5:], "body", 13)
    mark(s, "信誉荧光笔", sk.highlight, x_hl - 0.08, 5.55 + line_h(13, 1.15) + 5 / 72 + 13 / 72 * 0.678,
         adv(l2b, "body", 13) + 0.18, 13 / 72 * 0.635, under=rep)
    foot(s, "参数用 5 个算例自检，写成单元测试（FusionEngineSelfCheckTest）；fusion-core 行覆盖率 94.6%。式 (2-1)–(2-3)、(4-2)。")
    notes(s, "融合是本项目的核心。三点：证据在对数几率空间相加，AI 打折；按类型的半衰期衰减到先验，旧障碍自然消失；"
             "迟滞阈值防止状态来回翻转，跃迁时刻解析求出，不用每分钟重算全部事件。信誉让刷单无效。")

    # 8 一个事件的可信度 -------------------------------------------------------
    s = new("系统与算法")
    header(s, 8, "融合　一个事件的可信度")
    title(s, "一人上报是疑似，两人才生效，没人确认就自己失效")
    cx, cy, cw_, ch_ = L - 0.1, 2.15, 8.0, 4.45
    chart_cred(s, cx, cy, cw_, ch_)
    t3 = T_SECOND_H + crossing(P_SECOND, 0.60)
    t4 = T_SECOND_H + crossing(P_SECOND, 0.40)
    events = [
        ((0, P_FIRST), "第 0 分钟", f"新用户（信誉 0.6）上报，\nAI 概率 0.9 → {P_FIRST}，疑似"),
        ((T_SECOND_H, P_SECOND), "第 20 分钟", f"另一名新用户同类上报，\nAI 概率 0.85 → {P_SECOND}，生效"),
        ((t3, 0.60), f"约第 {t3:.1f} 小时", "没人再确认，按 2 小时半衰期回落；\n低于 0.60，回到疑似"),
        ((t4, 0.40), f"约第 {t4:.1f} 小时", "低于 0.40，失效：\n地图上不再显示，路线也不再绕开"),
    ]
    for i, ((tt, pp), when, what) in enumerate(events):
        px_, py_ = xy_point(cx, cy, cw_, ch_, tt, pp)
        ring(s, f"曲线圈{i + 1}", px_, py_, 0.17, 0.13, start=0.7 + 0.35 * i)
        dx, dy = ((0.17, 0.08), (0.2, -0.42), (0.2, -0.42), (0.2, -0.42))[i]  # 第 1 个标在右下，免得碰到第 2 个圈
        text(s, px_ + dx, py_ + dy, 0.3, 0.3, [{"text": str(i + 1), "size": 12, "role": "kicker", "color": "ink"}],
             name=f"曲线标号{i + 1}")
        y = 2.3 + i * 1.03
        text(s, 8.75, y, 0.4, 0.5, [{"text": str(i + 1), "size": 22, "role": "num", "color": "faint", "ls": 1.0}],
             name=f"曲线说明{i + 1}编号")
        text(s, 9.15, y, R - 9.15, 0.95, [
            {"text": when, "size": 13.5, "role": "label", "after": 2},
            {"text": what, "size": 11, "color": "sub", "ls": 1.3},
        ], name=f"曲线说明{i + 1}")
    foot(s, "按式 (2-2)、(2-3) 计算，参数同表 4-5 的算例（A01 盲道被车辆占压：先验 0.3，半衰期 2 小时）；现场用演示时钟加速演示。")
    notes(s, "这是融合模型对表 4-5 前两个算例的计算结果，不是实测数据。一人上报只到疑似，第二人上报才生效；"
             "没有人再确认，可信度按半衰期回落，先回到疑似，再失效。现场演示时可以把演示时钟调快，看事件自己失效。"
             "注意：算例里的 AI 概率 0.9 是表 4-5 的设定；按实验一，线上千问校准后最高只有 0.62，新用户单独上报只到 0.46，"
             "两个新用户也只到 0.63，都停在疑似。现场演示的第二次上报要用高信誉账号或由审核员复核通过（规划 §13.2、"
             "部署运维手册 6.4–6.6 节）。")

    # 9 实验二 ----------------------------------------------------------------
    s = new("实验与实现")
    header(s, 9, "实验二　众包仿真")
    ph = title(s, "有人捣乱时，融合比常见做法稳")
    highlight_title(s, ph, "有人捣乱时，融合比常见做法", "稳", name="实验二标题荧光笔")
    text(s, L - 0.06, 2.45, 4.8, 1.5, [{"text": "0.815", "size": 100, "role": "num", "ls": 1.0}], name="大数字")
    text(s, L, 4.05, 4.6, 0.8, [
        {"text": "F1，恶意用户占 20% 时", "size": 15, "after": 4},
        {"text": "常见做法里最好的“多数投票”只有 0.309", "size": 12, "color": "sub"},
    ], name="大数字说明")
    for i, (v, unit, note) in enumerate((("+50.5", "个百分点", "比最佳基线高"), ("0.45", "个半衰期", "障碍消失后残留时长的中位数"))):
        stat(s, L + i * 2.35, 5.2, 2.2, v, unit, note, vsize=30, name=f"小数字{i + 1}")
    gx, gy, gw, gh = 6.0, 2.45, 6.6, 4.1
    text(s, gx + 0.1, 2.15, 3, 0.3, [{"text": "F1 随恶意用户占比的变化", "size": 10, "color": "sub"}], name="图名")
    chart_exp2(s, gx, gy, gw, gh)
    right = gx + (EXP2_LAYOUT[0] + EXP2_LAYOUT[2]) * gw
    text(s, right - 2.0, gy + gh + 0.02, 2.0, 0.3, [{"text": "横轴：恶意用户占比", "size": 9, "color": "faint", "align": "r"}],
         name="横轴说明")
    px_, py_ = cat_point(gx, gy, gw, gh, 2, 0.815)
    mark(s, "实验二圈", sk.circle, px_ - 0.42, py_ - 0.3, 0.84, 0.6)
    hx, hy = px_ + 0.31, py_ + 0.2  # 箭头尖：圈的右下方外侧
    aw, ah = 0.62, 0.42
    mark(s, "实验二箭头", sk.arrow, hx - 0.1 * aw, hy - 0.2 * ah, aw, ah, (0.93, 0.78), (0.5, 0.98), (0.1, 0.2))
    tx, ty = hx - 0.1 * aw + 0.93 * aw, hy - 0.2 * ah + 0.78 * ah
    text(s, tx + 0.07, ty - 0.22, 1.6, 0.44, [{"text": "恶意用户占两成，", "size": 10.5, "color": "sub"},
                                               {"text": "F1 仍有 0.815", "size": 10.5, "color": "sub"}],
         name="图上标注", anchor="m")
    foot(s, "众包仿真：300 名用户，恶意用户占 0%–40%，障碍会出现和消失；对比计数阈值、多数投票、只看 AI 三种做法，各 3 个随机种子（第 4.3.2 节）。")
    notes(s, "真实的众包数据量不够，所以用仿真：同一份融合引擎在虚拟时间里回放。恶意用户越多，三种常见做法越被伪造的上报拖垮，"
             "本文方法一直稳定在 0.75 以上。恶意用户占 20% 时 F1 0.815，比最好的多数投票高 50.5 个百分点；"
             "障碍消失以后，地图上残留时间的中位数只有 0.45 个半衰期。"
             "消融：去掉上报者信誉 F1 降得最多（8.5 个百分点）；去掉时效衰减，幽灵残留从 0.45 个半衰期增加到 2.30 个；"
             "去掉多样性折扣、迟滞阈值的差别比种子之间的波动还小，在这个设定下看不出作用。"
             "可能被问：去掉 AI 校准 F1 反而高 4.8 个百分点，但每天误报生效从 0 升到 8.2 次；假的“生效”会让轮椅路线判为走不通，"
             "所以线上保留校准，偏向少报错（第 4.3.2 节第 4 点）。完整结果见表 4-12 和图 4-4 至图 4-6。")

    # 10 画像路由 -------------------------------------------------------------
    s = new("实验与实现")
    header(s, 10, "实验三　画像路由")
    title(s, "同一段路，对轮椅、婴儿车和视障者的代价不同")
    text(s, L - 0.05, 2.35, 5.6, 1.2, [{"runs": [{"text": "360", "size": 76, "role": "num"},
                                                   {"text": " / 360", "size": 40, "role": "num", "color": "sub"}],
                                         "ls": 1.0}], name="大数字")
    text(s, L, 3.55, 5.4, 1.1, [
        {"text": "次请求全部判对", "size": 15, "after": 4},
        {"text": "20 组起终点 × 6 种画像 × 3 档障碍：\n340 条路线都不经过不可通行的边；\n另外 20 次确实走不通，逐个出入口说明原因",
         "size": 11.5, "color": "sub", "ls": 1.35},
    ], name="大数字说明")
    stat(s, L, 5.15, 2.3, "51.5", "ms", "单客户端规划时延 P95", vsize=30, name="小数字1")
    text(s, L + 2.6, 5.15, 3.0, 1.2, [
        {"runs": [{"text": "6", "size": 30, "role": "num"}, {"text": "  种出行画像", "size": 12, "color": "sub"}],
         "after": 2, "ls": 1.0},
        {"text": "手动轮椅、电动轮椅、婴儿车、\n拉杆箱、视障、老年", "size": 11, "color": "sub", "ls": 1.25},
    ], name="小数字2")
    pw, py0 = 1.95, 2.15
    phs = 1688 / 780 * pw
    shots10 = [("route-vi.jpg", "视障：507 米，B 口走楼梯", (58, 375, 1262),
                "视障画像的路线：507 米，比普通最短路多走 45 米，已避开盲道被车辆占压等；花庄站推荐 B 口，走楼梯进站"),
               ("route-wc.jpg", "手动轮椅：305 米，C 口坐直梯", (58, 312, 1209),
                "手动轮椅画像的路线：305 米；花庄站推荐 C 口，有直梯；A 口直梯暂停使用，B 口只有台阶或扶梯，轮椅走不通")]
    for i, (f, cap, (ux0, ux1, uy), descr) in enumerate(shots10):
        x = R - 2 * pw - 0.45 + i * (pw + 0.45)
        phone(s, f, x, py0, pw, name=f"路线截图{i + 1}", descr=descr)
        k = pw / 780
        mark(s, f"路线下划线{i + 1}", sk.underline, x + ux0 * k - 0.02, py0 + uy * k - 0.05, (ux1 - ux0) * k + 0.04, 0.1)
        text(s, x - 0.3, py0 + phs + 0.12, pw + 0.6, 0.3, [{"text": cap, "size": 10.5, "color": "sub", "align": "c"}],
             name=f"路线截图{i + 1}说明")
    foot(s, "路网 376 条边，从 OSM 自动生成（两个试点片区）；疑似障碍只做软惩罚，生效的阻断类障碍对该画像不可通行（第 4.3.3 节）。")
    notes(s, "画像路由在 PostgreSQL 里用 pgRouting 现算代价：同一条边对轮椅、婴儿车、视障者的代价不同，活事件按当前可信度加惩罚。"
             "右边是同一起终点的两种画像：视障画像推荐 B 口走楼梯，手动轮椅推荐 C 口坐直梯（A 口直梯暂停）。"
             "实验三 360 次请求全部判对：给出的 340 条路线没有一条经过对该画像不可通行的边，另 20 次都是轮椅去花庄站，"
             "独立搜索确认确实到不了，接口逐个出入口说明原因。")

    # 11 鸿蒙端 ---------------------------------------------------------------
    s = new("实验与实现")
    header(s, 11, "鸿蒙端　视障和行动障碍者")
    ph = title(s, ("提醒只说前方的；", "遇到危险，先让人停下"), size=30, w=5.8)
    highlight_title(s, ph, "遇到危险，", "先让人停下", size=30, line=1, name="鸿蒙标题荧光笔")
    pts = [
        ("两级预警", "前方 45° 以内的障碍，远近两级提醒，语音加振动"),
        ("按读屏设计", "大按钮、高对比；锁屏后用实况窗或常驻通知继续提醒"),
        ("一键求助", "应用内或桌面卡片一键发起；接单后共享位置，15 米内判定到达"),
        ("端侧视觉", "盲道偏离和红绿灯在手机上识别，不依赖网络；红绿灯只报灯色"),
    ]
    for i, (lab, desc) in enumerate(pts):
        y = 2.95 + i * 0.93
        text(s, L, y + 0.02, 0.6, 0.4, [{"text": f"0{i + 1}", "size": 12, "color": "faint", "role": "kicker",
                                         "track": 1}], name=f"要点{i + 1}编号")
        text(s, L + 0.55, y - 0.03, 5.3, 0.9, [
            {"text": lab, "size": 15, "role": "label", "after": 3},
            {"text": desc, "size": 12, "color": "sub", "ls": 1.3},
        ], name=f"要点{i + 1}")
    sw, sgap = 1.75, 0.28
    x0 = R - (3 * sw + 2 * sgap)
    hm = [("hm-travel.jpg", "危险预警", "鸿蒙端出行模式：危险，前方施工围挡或临时封闭，26 米，请停下；下方波形条表示振动"),
          ("hm-help.jpg", "志愿者接单", "鸿蒙端呼叫志愿者：志愿者小周已接单，距离约 251 米；下面是取消求助、结束求助按钮"),
          ("hm-tactile.jpg", "盲道偏离", "鸿蒙端盲道引导：偏右了，盲道在左边，画面上标出盲道和偏移")]
    shh = sw * 1544 / 716
    for i, (f, cap, descr) in enumerate(hm):
        x = x0 + i * (sw + sgap)
        phone(s, f, x, 1.3, sw, name=f"鸿蒙截图{i + 1}", descr=descr)
        text(s, x, 1.3 + shh + 0.16, sw, 0.3, [{"text": cap, "size": 11, "color": "sub", "align": "c"}],
             name=f"鸿蒙截图{i + 1}说明")
    k = sw / 716  # 第一张截图里“请停下”在原图 x 468–621、y 616–667
    mark(s, "请停下下划线", sk.underline, x0 + 460 * k, 1.3 + 680 * k - 0.05, 170 * k, 0.1)
    foot(s, "截图取自演示视频里的鸿蒙模拟器录屏；模拟器不支持振动，界面上用波形条表示振动的节奏（第 8 章）。")
    notes(s, "鸿蒙端面向视障和行动障碍者，按读屏使用设计。预警只说前方的、按远近两级；严重度 5 的危险障碍先让人停下。"
             "盲道偏离和红绿灯在端侧运行，不依赖网络：盲道分割模型 mAP50 0.794，模拟器单帧中位 143 毫秒；"
             "红绿灯只报灯色，不替人做过街的决定。")

    # 12 Web 管理端 -----------------------------------------------------------
    s = new("实验与实现")
    header(s, 12, "Web 管理端　治理闭环")
    title(s, "从一张照片到整改验收，每一步都留痕")
    steps = ["随手拍上报", "AI 初筛", "人工复核", "事件生效", "自动建单派单", "整改验收", "事件失效"]
    tx0, ty0, tstep = L + 0.5, 2.4, 0.62
    fx, fy = L - 0.2, 2.1  # 线框画布的左上角（左边留出回流弧线的位置）
    items = []
    for i in range(len(steps) - 1):
        items.append({"line": [(tx0 - fx, ty0 + i * tstep + 0.09 - fy), (tx0 - fx, ty0 + (i + 1) * tstep - 0.09 - fy)],
                      "width": 4.5})
    yb, yt = ty0 + 6 * tstep - fy, ty0 - fy
    items.append({"arrow": [(tx0 - fx - 0.14, yb + 0.02), (tx0 - fx - 0.8, (yb + yt) / 2), (tx0 - fx - 0.14, yt - 0.02)],
                  "width": 4.5})
    for i in range(len(steps)):
        items.append({"dot": (tx0 - fx, ty0 + i * tstep - fy, 0.13), "fill": sk.YELLOW if i in (3, 6) else sk.INK})
    mark(s, "闭环线", sk.frame, fx, fy, 1.2, 4.2, items)
    for i, st in enumerate(steps):
        text(s, tx0 + 0.25, ty0 + i * tstep - 0.16, 1.85, 0.32, [{"text": st, "size": 13,
                                                                   "role": "label" if i in (3, 6) else "body"}],
             name=f"闭环{i + 1}", anchor="m")
    rv_x, rv_y, rv_w = 3.45, 2.2, 5.75
    _, (_, _, _, rv_h) = shot(s, "web-review.jpg", rv_x, rv_y, rv_w, None, name="复核截图", radius=0.06,
                              descr="复核工作台：待复核列表、打码后的照片、AI 结论、上报者信誉、相似图片提示和地图")
    fl_h = rv_h
    _, (fl_x, _, fl_w, _) = shot(s, "web-flow.jpg", R - fl_h * 770 / 1095, rv_y, None, fl_h, name="工单截图",
                                 radius=0.06, descr="工单流转记录：建单、派单、接单、开始处置、上传整改照片、验收通过、已办结")
    k = rv_w / 1500  # 复核截图里“有 1 张其他用户的高度相似图片”在 x 1031–1376、y 774
    ring(s, "相似图片圈", rv_x + 1203.5 * k, rv_y + 774 * k, 172.5 * k + 0.1, 0.15)
    k2 = fl_w / 770  # 工单截图里“验收通过 待验收 → 已办结”在 x 136–381
    mark(s, "验收下划线", sk.underline, fl_x + 130 * k2, rv_y + 1042 * k2 - 0.051, 260 * k2, 0.1)  # 字在 y 1016–1035
    text(s, rv_x, rv_y + rv_h + 0.12, rv_w, 0.3, [{"text": "复核工作台：AI 结论、上报者信誉、相似图片；看原图要按住 V，并记审计",
                                                   "size": 10.5, "color": "sub"}], name="复核截图说明")
    text(s, fl_x, rv_y + rv_h + 0.12, fl_w, 0.3, [{"text": "工单流转：从派单到验收办结", "size": 10.5,
                                                   "color": "sub"}], name="工单截图说明")
    notes(s, "管理端把众包上报变成可追踪的治理数据：AI 初筛后进复核，复核工作台显示 AI 结论、上报者信誉和相似图片（防盗图），"
             "看原图要按住 V 并记审计；生效的事件自动建单派给处置单位，处置人员上传整改照片，验收通过后办结，事件失效。"
             "现场演示走一遍这个闭环。")

    # 13 AI 协作 --------------------------------------------------------------
    s = new("工程与总结")
    header(s, 13, "工程化　AI 协作")
    title(s, "人定方向，AI 写代码，人把关")
    roles = [("组长", "需求取舍和排期；AI 写的代码合并前必须读懂；\n批准下载、推送和密钥相关的操作"),
             ("Claude Code", "主力开发：设计、编码、测试和过程文档；\n评审 Antigravity 的改动"),
             ("Antigravity", "按任务卡做边界清楚的任务：\n只改白名单里的文件，写执行记录，评审后合并")]
    colw = 3.4
    gap = (CW - 3 * colw) / 2
    for i, (who, duty) in enumerate(roles):
        x = L + i * (colw + gap)
        text(s, x, 2.3, colw, 1.4, [{"text": who, "size": 17, "role": "label", "after": 4},
                                    {"text": duty, "size": 11.5, "color": "sub", "ls": 1.35}], name=f"角色{i + 1}")
        if i < 2:
            mark(s, f"角色箭头{i + 1}", sk.arrow, x + colw - 0.05 + 0.08, 2.42, gap - 0.16, 0.3,
                 (0.02, 0.62), (0.5, 0.15), (0.97, 0.62))
    nums = [("175", "个提交", "截至 12-18，都带 AI 参与的尾注"), ("7 / 7", "张任务卡", "评审通过"),
            ("112", "条 AI 典型错误", "4 周 AI 日志逐条记录"), ("9", "条铁律", "写在 AGENTS.md，加一份完成定义")]
    colw = 2.75
    gap = (CW - 4 * colw) / 3
    for i, (v, unit, note) in enumerate(nums):
        stat(s, L + i * (colw + gap), 3.95, colw, v, unit, note, vsize=36, name=f"协作数字{i + 1}")
    e1, e2 = "最多的一类错误：", "按印象写文档、记错数字或日期（33 条）"
    err = text(s, L, 5.6, CW, 0.8, [
        {"runs": [{"text": e1, "size": 13, "role": "label"}, {"text": e2 + "。", "size": 13}], "after": 4},
        {"text": "对策：写完逐条对照代码和原文；表格和截图由脚本从真实接口和文档生成；改完必跑测试。", "size": 12, "color": "sub"},
    ], name="典型错误")
    mark(s, "典型错误荧光笔", sk.highlight, L + adv(e1, "label", 13) - 0.05, 5.6 + 13 / 72 * 0.678,
         adv(e2, "body", 13) + 0.14, 13 / 72 * 0.635, under=err)
    notes(s, "AI 协作是本课程的重点。分工：人定方向和把关，Claude Code 主写，Antigravity 按任务卡做边界清楚的任务。"
             "全程留痕：提交尾注、任务卡、每周 AI 日志。典型错误如实记录，最多的是按印象写文档。"
             "提交数截至 12-18（报告 v1.27 修订时），典型错误数截至 12-20（报告 v1.31）。")

    # 14 测试 ----------------------------------------------------------------
    s = new("工程与总结")
    header(s, 14, "测试")
    title(s, "测试做了两轮；性能、无障碍和安全专项还没做")
    text(s, L - 0.05, 2.3, 5.6, 1.3, [{"runs": [{"text": "168", "size": 84, "role": "num"},
                                                 {"text": " / 182", "size": 44, "role": "num", "color": "sub"}],
                                       "ls": 1.0}], name="大数字")
    text(s, L, 3.65, 5.0, 0.8, [{"text": "个用例通过", "size": 15, "after": 3},
                                {"text": "部分通过 1 个，未执行 13 个", "size": 11.5, "color": "sub"}], name="大数字说明")
    small = [("286", "个", "自动化测试全部通过", None), ("94.6%", "", "融合引擎 fusion-core 行覆盖率", "门槛 90%"),
             ("15", "个", "缺陷全部修复", "开发中 8 个，两轮测试 7 个"), ("41", "条", "接口黑盒检查", "系统测试脚本"),
             ("7", "项", "量化目标达标", "KPI-04、05、06、07、10、12、15")]
    for i, (v, unit, lab, note) in enumerate(small):
        x = 6.55 + (i % 2) * 3.1
        y = 2.3 + (i // 2) * 1.12
        stat(s, x, y, 2.95, v, unit, lab, vsize=30, name=f"测试数字{i + 1}", note=note)
    t1 = "还没做："
    y_todo = 6.0
    text(s, L, y_todo, CW, 0.7, [{"runs": [
        {"text": t1, "size": 13, "role": "label"},
        {"text": "性能、无障碍、安全和 5–8 人可用性测试（KPI-08、11、13、14），留到第 3 轮；鸿蒙端还没在真机上测。", "size": 13}]}],
        name="未做的测试")
    mark(s, "还没做下划线", sk.underline, L - 0.02, y_todo + 0.27, adv(t1, "label", 13) - 0.06, 0.1)
    notes(s, "测试按单元、集成、系统三级做了两轮，并补测了 T-007 和 BL-11，用例 182 个，通过 168 个。"
             "自动化测试 286 个全部通过。性能、无障碍、安全和可用性专项还没做，如实说明。")

    # 15 不足与下一步 ----------------------------------------------------------
    s = new("工程与总结")
    header(s, 15, "不足与下一步")
    title(s, "如实说：识别没达标，专项没测，鸿蒙没上真机")
    lacks = [
        "大模型识别没达标：Top-1 最好 42.6%（目标 80%），\n会把不构成障碍的照片也判成有障碍；\n六次补充实验都没过事先定的标准",
        "融合偏重精确率：短时的车辆压盲道在仿真里发现率只有 2.9%；\n女巫攻击每天 3 次里约 2 次能让伪造的障碍生效",
        "性能、无障碍、安全、可用性专项没做；\n标注一致性的 50 张盲重标（κ）没做",
        "鸿蒙端只在模拟器上测过；没有真实用户的试点",
        "车牌打码、接口限流、原图定时清理尚未实现（正式上线前补齐）",
    ]
    nexts = [
        "识别：在提示词里放例图，用盲道分割模型判断“压没压”；扩大校准集",
        "融合：用真实试点数据调 AI 项权重和生效阈值；\n注册加手机号或设备门槛，限制新账号的分量",
        "测试：第 3 轮集中做路线接口压测、读屏自查、\nLighthouse 和 ZAP 扫描、5–8 人可用性测试；补做盲重标算 κ",
        "落地：借真机验证；在一个片区小范围试用，\n结合正式域名和 HTTPS 上云部署",
    ]
    colw = 5.55
    for j, (hd, rows) in enumerate((("不足", lacks), ("下一步", nexts))):
        x = L + j * (CW - colw)
        text(s, x, 2.25, colw, 0.4, [{"text": hd, "size": 16, "role": "label"}], name=f"{hd}标题")
        mark(s, f"{hd}下划线", sk.underline, x - 0.02, 2.62, adv(hd, "label", 16) + 0.1, 0.1)
        text(s, x, 2.95, colw, 3.8, [{"runs": [{"text": f"{i + 1}\t", "size": 12, "role": "kicker", "color": "faint"},
                                               {"text": r, "size": 12, "color": "sub"}], "ls": 1.4, "after": 10,
                                      "hang": 0.3} for i, r in enumerate(rows)], name=hd)
    foot(s, "与报告第 10 章表 10-4 一致。")
    notes(s, "不足如实讲，和第 10 章表 10-4 一致。T-007（SEC-05/06）与 BL-11（Compose 局域网演示）均已完成并同步。")

    # 16 结尾 ----------------------------------------------------------------
    s = new("工程与总结")
    text(s, L, 1.55, 6.6, 0.4, [{"text": COVER["en"], "size": 14, "color": "sub", "role": "kicker", "track": 1.2}],
         name="英文名")
    title(s, [{"text": "谢谢", "size": 80, "role": "display", "ls": 1.0},
              {"text": "请各位老师批评指正", "size": 24, "role": "light", "color": "sub", "ls": 1.3, "before": 6}],
          x=L - 0.04, y=1.95, w=6.6, h=2.3, name="结尾标题")
    cover_art(s)
    dot(s, R, Y_GROUND, 0.16, name="!!dot")
    text(s, L, 5.38, 5.5, 0.4, [{"text": COVER["slogan"], "size": 16}], name="口号")
    text(s, 6.2, 5.38, R - 6.2, 1.2, [
        {"text": "指导教师　邵秀凤", "size": 11, "color": "sub", "align": "r", "after": 4},
        {"text": "公开数据　WOTR、TP-Dataset、PTL、OpenStreetMap", "size": 11, "color": "sub", "align": "r", "after": 4},
        {"text": "协作工具　Claude Code、Antigravity", "size": 11, "color": "sub", "align": "r"},
    ], name="致谢")
    notes(s, "致谢：指导教师邵秀凤、公开数据集的作者、协作工具。然后进入提问环节，高频问题预案见规划 §13.4。")

    add_sections(prs, sections)
    p = prs.part._element  # PowerPoint 另存时嵌入用到的字（只嵌子集）
    p.set("embedTrueTypeFonts", "1")
    p.set("saveSubsetFonts", "1")
    return prs


RULE_PNG = SKETCH / "rule.png"  # 页眉线
RULE_WIDE_PNG = SKETCH / "rule-wide.png"  # 封面和结尾通栏的线
COVER_PNG = SKETCH / "cover.png"


def main() -> None:
    sk.rule(RULE_PNG, CW + 0.1)
    sk.rule(RULE_WIDE_PNG, W + 0.1)
    sk.cover(COVER_PNG)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    build().save(OUT)
    print(f"已写入 {OUT.relative_to(REPO)}")


if __name__ == "__main__":
    main()
