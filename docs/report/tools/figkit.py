"""报告插图绘制库：按《24级软件工程期末大作业模板》的图例样式出图。

样式：黑白、细实线、无彩色填充；图中汉字宋体、英文和数字 Times New Roman，一律五号（10.5 pt）。
所有坐标以厘米为单位（y 轴向下），按最终版面尺寸出图（300 dpi，PNG 里写入分辨率），
插入 Word 时不缩放，图中文字即为五号；图宽超过版心 14.6 cm 时直接报错，由调用方改版式。
"""

from __future__ import annotations

import math
import re
from dataclasses import dataclass, field
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
from matplotlib import font_manager  # noqa: E402
from matplotlib.backends.backend_agg import RendererAgg  # noqa: E402
from matplotlib.font_manager import FontProperties  # noqa: E402
from matplotlib.patches import Ellipse, Polygon  # noqa: E402
from PIL import Image  # noqa: E402

FONTS = Path(r"C:\Windows\Fonts")
for _f in ("times.ttf", "timesbd.ttf", "simsun.ttc"):
    font_manager.fontManager.addfont(str(FONTS / _f))
FAMILY = ["Times New Roman", "SimSun"]

FS = 10.5  # 五号
PT = 2.54 / 72  # 1 pt 合多少厘米
LH = FS * 1.22 * PT  # 行高（cm）
LW = 0.75  # 线宽（pt）
DPI = 300
MAX_W = 14.6  # 版心宽（cm）
MAX_H = 21.5  # 图高上限（cm），图题另占一行
ARROW_L = 0.24  # 实心箭头长（cm）
ARROW_W = 0.17  # 实心箭头底宽（cm）
DASH = (0, (4.0, 2.5))

_R = RendererAgg(10, 10, 72)
_PROPS: dict[tuple[float, bool], FontProperties] = {}
_W: dict[tuple[str, float, bool], float] = {}


def prop(size: float = FS, bold: bool = False) -> FontProperties:
    key = (size, bold)
    if key not in _PROPS:
        _PROPS[key] = FontProperties(family=FAMILY, size=size, weight="bold" if bold else "normal")
    return _PROPS[key]


def tw(s: str, size: float = FS, bold: bool = False) -> float:
    """文字宽度（cm）。"""
    key = (s, size, bold)
    if key not in _W:
        if not s:
            _W[key] = 0.0
        else:
            w, _h, _d = _R.get_text_width_height_descent(s, prop(size, bold), ismath=False)
            _W[key] = w * PT
    return _W[key]


def clean(s: str) -> str:
    """把 Mermaid 标签里的换行、实体和 Markdown 记号换成纯文本。"""
    s = s.replace("<br/>", "\n").replace("<br>", "\n").replace("<br />", "\n")
    s = s.replace("#quot;", "\u201c").replace("&quot;", '"').replace("&lt;", "<").replace("&gt;", ">")
    s = s.replace("&amp;", "&").replace("#lt;", "<").replace("#gt;", ">").replace("#35;", "#")
    s = re.sub(r"\*\*(.+?)\*\*", r"\1", s).replace("`", "")
    return s


_CJK = re.compile(r"[\u2e80-\u9fff\uf900-\ufaff\uff00-\uffef\u3000-\u303f\u2018\u2019\u201c\u201d\u2014\u2026\u00b7\u2190-\u21ff\u2460-\u24ff\u25a0-\u25ff\u2600-\u27bf]")
NO_START = set("，。、；：？！）》」』】”’…%％,.;:?!)]}·")
NO_END = set("（《「『【“‘([{≤≥<>=+×÷→←")
GOOD_AFTER = set("，、；：。！？）》」』】”’")
_CODE = re.compile(r"^([A-Z]\d{4}) (.+)$")
GOOD_BEFORE = set("（《「『【“‘")


def _tokens(s: str) -> list[str]:
    out: list[str] = []
    buf = ""
    for ch in s:
        if _CJK.match(ch):
            if buf:
                out.append(buf)
                buf = ""
            out.append(ch)
        elif ch == " ":
            out.append(buf + " ")
            buf = ""
        elif ch in "/_.-=、" and len(buf) >= 6:
            out.append(buf + ch)
            buf = ""
        else:
            buf += ch
    if buf:
        out.append(buf)
    return out


def _wrap(s: str, maxw: float | None, size: float, nice: bool) -> list[str]:
    lines: list[str] = []
    for para in s.split("\n"):
        if maxw is None or tw(para, size) <= maxw:
            lines.append(para)
            continue
        m = _CODE.match(para)
        if m and tw(m.group(2), size) <= maxw:  # 错误码单独一行
            lines += [m.group(1), m.group(2)]
            continue
        line = ""
        for t in _tokens(para):
            cand = line + t
            if not line.strip() or tw(cand.rstrip(), size) <= maxw:
                line = cand
                continue
            if t[0] in NO_START:
                line = cand
                continue
            if nice:  # 优先在标点处断行（断点前的部分不短于行宽的 55%）
                cut = None
                for i in range(len(line) - 1, 0, -1):
                    if (line[i - 1] in GOOD_AFTER or line[i] in GOOD_BEFORE) and line[i] not in NO_START \
                            and line[i - 1] not in NO_END:
                        if tw(line[:i].rstrip(), size) >= 0.55 * maxw:
                            cut = i
                        break
                if cut is not None:
                    lines.append(line[:cut].rstrip())
                    line = line[cut:].lstrip() + t
                    continue
            carry = ""
            body = line.rstrip()
            trail = line[len(body):]
            while body and body[-1] in NO_END:  # 左括号、运算符挪到下一行
                carry = body[-1] + trail + carry
                body = body[:-1]
                stripped = body.rstrip()
                trail = body[len(stripped):]
                body = stripped
            if not body:  # 整行都挪不动时照原样断开
                body, carry = line.rstrip(), ""
            lines.append(body)
            line = carry + t.lstrip()
        if line.strip():
            lines.append(line.rstrip())
    return lines


def wrap(s: str, maxw: float | None, size: float = FS) -> list[str]:
    """按宽度折行：汉字逐字可断，英文按词断；行首不放标点，行尾不放左括号；不增加行数时优先在标点处断。"""
    plain = _wrap(s, maxw, size, False)
    if maxw is None:
        return plain
    nice = _wrap(s, maxw, size, True)
    return nice if len(nice) <= len(plain) else plain


def _bad_breaks(lines: list[str]) -> int:
    """断在词中间的次数：断点两侧都是汉字且不在标点处。"""
    n = 0
    for a, b in zip(lines, lines[1:]):
        if not a or not b or a[-1] in GOOD_AFTER or b[0] in GOOD_BEFORE:
            continue
        if a[-1].isdigit() and not b[0].isascii():  # 数字和单位分开
            n += 1
            continue
        if a[-1].isascii() or b[0].isascii():
            continue
        n += 1
    return n


def wrap_balanced(s: str, maxw: float | None, size: float = FS) -> list[str]:
    """行数取按 maxw 折行时的行数，在此前提下让各行尽量等长、少在词中间断开。"""
    lines = wrap(s, maxw, size)
    if maxw is None or len(lines) <= 1 or _CODE.match(s.split("\n")[0]):
        return lines
    n = len(lines)
    best = (lines_w(lines, size) + 0.5 * _bad_breaks(lines), lines)
    lo = max((tw(t.strip(), size) for t in _tokens(s.replace("\n", " "))), default=0.3)
    for k in range(31):
        w = lo + (maxw - lo) * k / 30
        for cand in (_wrap(s, w, size, True), _wrap(s, w, size, False)):
            if len(cand) != n or lines_w(cand, size) > maxw + 1e-6:
                continue
            cost = lines_w(cand, size) + 0.5 * _bad_breaks(cand)
            if cost < best[0] - 1e-6:
                best = (cost, cand)
    return best[1]


def lines_w(lines: list[str], size: float = FS, bold: bool = False) -> float:
    return max((tw(x, size, bold) for x in lines), default=0.0)


# ---------------------------------------------------------------------------
# 画布：先记录图元并累计外接框，最后一次性按实际尺寸画出
# ---------------------------------------------------------------------------


class Scene:
    def __init__(self) -> None:
        self.ops: list = []
        self.x0 = self.y0 = math.inf
        self.x1 = self.y1 = -math.inf

    def ext(self, x0: float, y0: float, x1: float, y1: float) -> None:
        self.x0 = min(self.x0, x0, x1)
        self.y0 = min(self.y0, y0, y1)
        self.x1 = max(self.x1, x0, x1)
        self.y1 = max(self.y1, y0, y1)

    # -- 基本图元 --
    def poly(self, pts, fill="white", lw=LW, dash=False, closed=True, z=2):
        for x, y in pts:
            self.ext(x, y, x, y)
        self.ops.append(("poly", list(pts), fill, lw, dash, closed, z))

    def line(self, pts, lw=LW, dash=False, end=None, start=None, z=3):
        """折线；end/start 为箭头样式：fill 实心三角、open 开口、hollow 空心三角、diamond 实心菱形、odiamond 空心菱形。"""
        pts = [tuple(p) for p in pts]
        if end:
            pts[-1] = self._head(pts[-2], pts[-1], end, z)
        if start:
            pts[0] = self._head(pts[1], pts[0], start, z)
        for x, y in pts:
            self.ext(x, y, x, y)
        self.ops.append(("line", pts, lw, dash, z))

    def _head(self, a, b, kind, z):
        """在 b 端画箭头，返回线段应当终止的点（避免线穿过箭头尖）。"""
        dx, dy = b[0] - a[0], b[1] - a[1]
        d = math.hypot(dx, dy) or 1.0
        ux, uy = dx / d, dy / d
        px, py = -uy, ux
        if kind == "fill":
            L, W = ARROW_L, ARROW_W
            base = (b[0] - ux * L, b[1] - uy * L)
            tri = [b, (base[0] + px * W / 2, base[1] + py * W / 2), (base[0] - px * W / 2, base[1] - py * W / 2)]
            self.poly(tri, fill="black", lw=0.4, z=z + 1)
            return (b[0] - ux * L * 0.9, b[1] - uy * L * 0.9)
        if kind == "open":
            L, W = 0.26, 0.20
            base = (b[0] - ux * L, b[1] - uy * L)
            self.ops.append(("line", [(base[0] + px * W / 2, base[1] + py * W / 2), b,
                                      (base[0] - px * W / 2, base[1] - py * W / 2)], LW, False, z + 1))
            return b
        if kind == "hollow":
            L, W = 0.30, 0.26
            base = (b[0] - ux * L, b[1] - uy * L)
            tri = [b, (base[0] + px * W / 2, base[1] + py * W / 2), (base[0] - px * W / 2, base[1] - py * W / 2)]
            self.poly(tri, fill="white", lw=LW, z=z + 1)
            return base
        if kind in ("diamond", "odiamond"):
            L, W = 0.36, 0.20
            mid = (b[0] - ux * L / 2, b[1] - uy * L / 2)
            back = (b[0] - ux * L, b[1] - uy * L)
            dia = [b, (mid[0] + px * W / 2, mid[1] + py * W / 2), back, (mid[0] - px * W / 2, mid[1] - py * W / 2)]
            self.poly(dia, fill="black" if kind == "diamond" else "white", lw=LW, z=z + 1)
            return back
        raise ValueError(kind)

    def ellipse(self, cx, cy, w, h, fill="white", lw=LW, dash=False, z=2):
        self.ext(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        self.ops.append(("ellipse", cx, cy, w, h, fill, lw, dash, z))

    def text(self, x, y, s, size=FS, ha="center", va="center", bold=False, bg=None, underline=False, z=5,
             rotation=0):
        """单行或多行文字；(x, y) 按 ha/va 对齐。bg 给出白底边距（cm），用于压在线上的标签。"""
        lines = s.split("\n") if isinstance(s, str) else list(s)
        n = len(lines)
        lh = size * 1.22 * PT
        h = n * lh
        w = lines_w(lines, size, bold)
        if rotation:
            w, h = h, w
        left = x - w / 2 if ha == "center" else (x if ha == "left" else x - w)
        top = y - h / 2 if va == "center" else (y if va == "top" else y - h)
        self.ext(left, top, left + w, top + h)
        self.ops.append(("text", left, top, w, h, lines, size, bold, ha, bg, underline, z, rotation))
        return left, top, w, h

    def vtext(self, x, y, s, size=FS, z=5):
        """竖排文字（每个字一行），用于功能结构图的根节点和叶子。"""
        chars = [c for c in s if c != "\n"]
        return self.text(x, y, "\n".join(chars), size=size, z=z)

    # -- 常用形状 --
    def rect(self, cx, cy, w, h, fill="white", lw=LW, dash=False, z=2):
        self.poly([(cx - w / 2, cy - h / 2), (cx + w / 2, cy - h / 2), (cx + w / 2, cy + h / 2), (cx - w / 2, cy + h / 2)],
                  fill=fill, lw=lw, dash=dash, z=z)

    def rrect(self, cx, cy, w, h, r=0.18, fill="white", lw=LW, dash=False, z=2):
        r = min(r, w / 2, h / 2)
        pts = []
        for (ax, ay, a0) in ((cx + w / 2 - r, cy - h / 2 + r, -90), (cx + w / 2 - r, cy + h / 2 - r, 0),
                             (cx - w / 2 + r, cy + h / 2 - r, 90), (cx - w / 2 + r, cy - h / 2 + r, 180)):
            for k in range(0, 91, 10):
                t = math.radians(a0 + k)
                pts.append((ax + r * math.cos(t), ay + r * math.sin(t)))
        self.poly(pts, fill=fill, lw=lw, dash=dash, z=z)

    def stadium(self, cx, cy, w, h, fill="white", lw=LW, z=2):
        self.rrect(cx, cy, w, h, r=h / 2, fill=fill, lw=lw, z=z)

    def diamond(self, cx, cy, w, h, fill="white", lw=LW, z=2):
        self.poly([(cx, cy - h / 2), (cx + w / 2, cy), (cx, cy + h / 2), (cx - w / 2, cy)], fill=fill, lw=lw, z=z)

    def para(self, cx, cy, w, h, slant=0.22, fill="white", lw=LW, z=2):
        self.poly([(cx - w / 2 + slant, cy - h / 2), (cx + w / 2, cy - h / 2), (cx + w / 2 - slant, cy + h / 2),
                   (cx - w / 2, cy + h / 2)], fill=fill, lw=lw, z=z)

    def cylinder(self, cx, cy, w, h, fill="white", lw=LW, z=2):
        e = min(0.16, h * 0.18)
        top, bot = cy - h / 2 + e, cy + h / 2 - e
        pts = [(cx - w / 2, top)]
        for k in range(0, 181, 10):
            t = math.radians(180 - k)
            pts.append((cx + w / 2 * math.cos(t), bot + e * math.sin(t)))
        pts.append((cx + w / 2, top))
        for k in range(0, 181, 10):
            t = math.radians(k)
            pts.append((cx + w / 2 * math.cos(t), top - e * math.sin(t)))
        self.poly(pts, fill=fill, lw=lw, z=z)
        self.ellipse(cx, top, w, 2 * e, fill="none", lw=lw, z=z + 0.1)

    def actor(self, cx, cy, label=None, size=1.0, z=4):
        """火柴人：(cx, cy) 是身体中心；返回 (上沿, 下沿) 便于放名字。"""
        s = 0.42 * size
        head_r = 0.16 * size
        hy = cy - s * 0.95
        pts = []
        for k in range(0, 361, 15):
            t = math.radians(k)
            pts.append((cx + head_r * math.cos(t), hy + head_r * math.sin(t)))
        self.poly(pts, fill="white", lw=LW, z=z)
        neck = hy + head_r
        hip = cy + s * 0.25
        self.line([(cx, neck), (cx, hip)], z=z)
        self.line([(cx - s * 0.55, cy - s * 0.35), (cx + s * 0.55, cy - s * 0.35)], z=z)
        self.line([(cx - s * 0.45, cy + s * 0.95), (cx, hip), (cx + s * 0.45, cy + s * 0.95)], z=z)
        bottom = cy + s * 0.95
        if label:
            self.text(cx, bottom + 0.06, label, va="top")
        return hy - head_r, bottom

    def store(self, cx, cy, w, h, tag=None, z=2):
        """数据流图的数据存储：开口矩形（右侧开口），左侧小格写编号。"""
        x0, x1, y0, y1 = cx - w / 2, cx + w / 2, cy - h / 2, cy + h / 2
        self.poly([(x0, y0), (x1, y0), (x1, y1), (x0, y1)], fill="white", lw=0, z=z)
        self.line([(x1, y0), (x0, y0), (x0, y1), (x1, y1)], z=z + 0.1)
        if tag:
            tx = x0 + tw(tag) + 0.24
            self.line([(tx, y0), (tx, y1)], z=z + 0.1)
            self.text((x0 + tx) / 2, cy, tag)
        return (x0 + tw(tag) + 0.24) if tag else x0

    def box3d(self, cx, cy, w, h, d=0.22, z=2):
        """UML 结点：立体方框。"""
        x0, x1, y0, y1 = cx - w / 2, cx + w / 2, cy - h / 2, cy + h / 2
        self.poly([(x0, y0), (x0 + d, y0 - d), (x1 + d, y0 - d), (x1, y0)], fill="white", z=z)
        self.poly([(x1, y0), (x1 + d, y0 - d), (x1 + d, y1 - d), (x1, y1)], fill="white", z=z)
        self.rect(cx, cy, w, h, z=z)

    def note(self, cx, cy, w, h, fold=0.2, z=2):
        x0, x1, y0, y1 = cx - w / 2, cx + w / 2, cy - h / 2, cy + h / 2
        self.poly([(x0, y0), (x1 - fold, y0), (x1, y0 + fold), (x1, y1), (x0, y1)], fill="white", z=z)
        self.line([(x1 - fold, y0), (x1 - fold, y0 + fold), (x1, y0 + fold)], z=z + 0.1)

    # -- 输出 --
    def render(self, path: Path, margin: float = 0.12, max_w: float = MAX_W, max_h: float = MAX_H,
               min_w: float = 0.0) -> tuple[float, float]:
        x0, y0, x1, y1 = self.x0 - margin, self.y0 - margin, self.x1 + margin, self.y1 + margin
        if x1 - x0 < min_w:
            pad = (min_w - (x1 - x0)) / 2
            x0, x1 = x0 - pad, x1 + pad
        W, H = x1 - x0, y1 - y0
        if W > max_w + 1e-6:
            raise ValueError(f"{path.name}: 图宽 {W:.2f} cm 超过 {max_w} cm")
        if H > max_h + 1e-6:
            raise ValueError(f"{path.name}: 图高 {H:.2f} cm 超过 {max_h} cm")
        fig = plt.figure(figsize=(W / 2.54, H / 2.54), dpi=DPI)
        ax = fig.add_axes([0, 0, 1, 1])
        ax.set_xlim(x0, x1)
        ax.set_ylim(y1, y0)
        ax.axis("off")
        for op in sorted(self.ops, key=lambda o: o[-1] if o[0] != "text" else o[11]):
            kind = op[0]
            if kind == "poly":
                _, pts, fill, lw, dash, closed, z = op
                patch = Polygon(pts, closed=closed, facecolor=fill if fill != "none" else "none",
                                edgecolor="black" if lw > 0 else "none", linewidth=lw,
                                linestyle=DASH if dash else "solid", joinstyle="miter", zorder=z)
                ax.add_patch(patch)
            elif kind == "line":
                _, pts, lw, dash, z = op
                xs, ys = zip(*pts)
                ax.plot(xs, ys, color="black", linewidth=lw, linestyle=DASH if dash else "solid",
                        solid_joinstyle="miter", solid_capstyle="butt", dash_capstyle="butt", zorder=z)
            elif kind == "ellipse":
                _, cx, cy, w, h, fill, lw, dash, z = op
                ax.add_patch(Ellipse((cx, cy), w, h, facecolor=fill if fill != "none" else "none", edgecolor="black",
                                     linewidth=lw, linestyle=DASH if dash else "solid", zorder=z))
            elif kind == "text":
                _, left, top, w, h, lines, size, bold, ha, bg, underline, z, rotation = op
                lh = size * 1.22 * PT
                if bg is not None:
                    ax.add_patch(Polygon([(left - bg, top - bg * 0.5), (left + w + bg, top - bg * 0.5),
                                          (left + w + bg, top + h + bg * 0.5), (left - bg, top + h + bg * 0.5)],
                                         closed=True, facecolor="white", edgecolor="none", zorder=z - 0.5))
                if rotation:
                    ax.text(left + w / 2, top + h / 2, "\n".join(lines), fontproperties=prop(size, bold),
                            ha="center", va="center", rotation=rotation, zorder=z, linespacing=1.22)
                    continue
                for i, ln in enumerate(lines):
                    cy = top + lh * (i + 0.5)
                    if ha == "center":
                        tx = left + w / 2
                    elif ha == "left":
                        tx = left
                    else:
                        tx = left + w
                    ax.text(tx, cy, ln, fontproperties=prop(size, bold), ha=ha, va="center_baseline", zorder=z)
                    if underline:
                        lw_ = tw(ln, size, bold)
                        ux0 = tx - lw_ / 2 if ha == "center" else (tx if ha == "left" else tx - lw_)
                        uy = cy + lh * 0.36
                        ax.plot([ux0, ux0 + lw_], [uy, uy], color="black", linewidth=0.6, zorder=z)
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(".tmp.png")
        fig.savefig(tmp, dpi=DPI, facecolor="white")
        plt.close(fig)
        with Image.open(tmp) as im:
            im.convert("L").save(path, dpi=(DPI, DPI), optimize=True)
        tmp.unlink()
        return W, H


# ---------------------------------------------------------------------------
# 结点—连线图：流程图、数据流图、状态图、架构类框图
# ---------------------------------------------------------------------------

PADX = 0.22
PADY = 0.14


@dataclass
class Node:
    id: str
    text: str
    shape: str = "proc"
    col: float = 0
    row: float = 0
    x: float | None = None
    y: float | None = None
    w: float | None = None
    h: float | None = None
    maxw: float | None = None
    dx: float = 0.0
    dy: float = 0.0
    lines: list[str] = field(default_factory=list)
    opts: dict = field(default_factory=dict)


@dataclass
class Edge:
    a: str
    b: str
    label: str | None = None
    s: str | None = None
    t: str | None = None
    soff: float = 0.0
    toff: float = 0.0
    via: list | None = None
    mid: float | None = None
    dash: bool = False
    end: str | None = "fill"
    start: str | None = None
    lpos: str | tuple | None = None
    lw: float = LW


SHAPE_MAXW = {"proc": 5.4, "term": 4.0, "dec": 4.2, "io": 4.8, "state": 3.6, "ellipse": 3.2, "circle": 2.4,
              "ext": 3.0, "store": 3.6, "db": 2.6, "rrect": 3.8, "text": 5.0, "box3d": 3.6, "note": 4.0,
              "dpro": 3.0}


class Flow:
    """网格布局的结点图。col/row 可以是小数；cols/rows 给出各列中心 x、各行中心 y（cm）时直接用。"""

    def __init__(self, cols: list[float] | None = None, rows: list[float] | None = None, colgap: float = 0.6,
                 rowgap: float = 0.55, size: float = FS) -> None:
        self.nodes: dict[str, Node] = {}
        self.edges: list[Edge] = []
        self._label_boxes = []
        self.warnings: list[str] = []
        self.groups: list[dict] = []
        self.free: list[tuple] = []
        self.cols = cols
        self.rows = rows
        self.colgap = colgap
        self.rowgap = rowgap
        self.size = size

    def n(self, id: str, text: str, shape: str = "proc", col: float = 0, row: float = 0, **kw) -> Node:
        node = Node(id, clean(text), shape, col, row)
        for k in ("x", "y", "w", "h", "maxw", "dx", "dy"):
            if k in kw:
                setattr(node, k, kw.pop(k))
        node.opts = kw
        self.nodes[id] = node
        return node

    def e(self, a: str, b: str, label: str | None = None, **kw) -> Edge:
        ed = Edge(a, b, clean(label) if label else None, **kw)
        self.edges.append(ed)
        return ed

    def group(self, ids: list[str], title: str | None = None, pad: float = 0.25, dash: bool = False,
              title_pos: str = "top-left", extra: tuple = (0, 0, 0, 0), rrect: bool = False) -> None:
        self.groups.append(dict(ids=ids, title=title, pad=pad, dash=dash, title_pos=title_pos, extra=extra,
                                rrect=rrect))

    def label(self, x: float, y: float, s: str, **kw) -> None:
        self.free.append((x, y, s, kw))

    # -- 尺寸 --
    def _size(self, nd: Node) -> None:
        sh = nd.shape
        maxw = nd.maxw if nd.maxw is not None else SHAPE_MAXW.get(sh, 4.0)
        if sh in ("init", "final"):
            nd.lines = []
            nd.w = nd.h = 0.36 if sh == "init" else 0.42
            return
        if sh == "fork":
            nd.lines = []
            nd.w = nd.w or 2.0
            nd.h = nd.h or 0.12
            return
        if sh == "conn":
            nd.lines = [nd.text]
            nd.w = nd.h = max(0.56, tw(nd.text) + 0.24)
            return
        lines = wrap_balanced(nd.text, maxw, self.size) if nd.text else []
        if sh == "dec" and nd.text and "\n" not in nd.text:
            # 菱形：在 1～3 行的各种折法里取菱形最小的一种
            r = nd.opts.get("ratio", 3.0)
            best = None
            full = tw(nd.text, self.size)
            for k in range(40):
                cw = max(full * (0.3 + 0.7 * k / 39) + 0.02, 0.6)
                cand = wrap(nd.text, cw, self.size)
                if len(cand) > 3:
                    continue
                b = (lines_w(cand, self.size) / r + len(cand) * LH) / 2 + 0.05 + 0.08 * _bad_breaks(cand)
                if best is None or b < best[0] - 1e-6:
                    best = (b, cand)
            lines = best[1]
        nd.lines = lines
        tw_ = lines_w(lines, self.size)
        th = len(lines) * LH
        if sh == "dec":
            r = nd.opts.get("ratio", 3.0)
            b = (tw_ / r + th) / 2 + 0.05
            w, h = 2 * r * b, 2 * b
            w = max(w, 1.6)
            h = max(h, 0.8)
        elif sh == "term":
            w, h = tw_ + 2 * 0.42, max(th + 2 * PADY, 0.66)
        elif sh == "io":
            w, h = tw_ + 2 * PADX + 0.44, max(th + 2 * PADY, 0.66)
        elif sh in ("ellipse", "circle"):
            w = tw_ * 1.32 + 0.4
            h = max(th * 1.45 + 0.18, 0.72)
            if sh == "circle":
                w = h = max(w, h)
        elif sh == "store":
            tag = nd.opts.get("tag")
            w, h = tw_ + 2 * PADX + (tw(tag) + 0.24 if tag else 0), max(th + 2 * PADY, 0.62)
        elif sh == "db":
            w, h = tw_ + 2 * PADX, th + 2 * PADY + 0.34
        elif sh == "text":
            w, h = tw_, th
        elif sh == "vtext":
            nd.lines = [c for c in nd.text if c != "\n"]
            w, h = tw("国") + 2 * PADX, len(nd.lines) * LH + 2 * PADY
        else:
            w, h = tw_ + 2 * PADX, max(th + 2 * PADY, 0.66)
        nd.w = nd.w or w
        nd.h = nd.h or h

    def layout(self) -> None:
        for nd in self.nodes.values():
            self._size(nd)
        # 列中心
        if self.cols is None:
            cmax: dict[int, float] = {}
            for nd in self.nodes.values():
                if nd.x is None and not callable(nd.y) and float(nd.col).is_integer():
                    c = int(nd.col)
                    cmax[c] = max(cmax.get(c, 0.0), nd.w)
            xs: dict[int, float] = {}
            x = 0.0
            for c in range(min(cmax, default=0), max(cmax, default=0) + 1):
                w = cmax.get(c, 1.0)
                xs[c] = x + w / 2
                x += w + self.colgap
            self._colx = xs
        else:
            self._colx = dict(enumerate(self.cols))
        if self.rows is None:
            rmax: dict[int, float] = {}
            for nd in self.nodes.values():
                if nd.y is None and not callable(nd.x) and float(nd.row).is_integer():
                    r = int(nd.row)
                    rmax[r] = max(rmax.get(r, 0.0), nd.h)
            ys: dict[int, float] = {}
            y = 0.0
            for r in range(min(rmax, default=0), max(rmax, default=0) + 1):
                h = rmax.get(r, 0.6)
                ys[r] = y + h / 2
                y += h + self.rowgap
            self._rowy = ys
        else:
            self._rowy = dict(enumerate(self.rows))
        later = []
        for nd in self.nodes.values():
            if callable(nd.x) or callable(nd.y):  # 依赖别的结点位置，第二轮再算
                later.append(nd)
                continue
            if nd.x is None:
                nd.x = self._interp(self._colx, nd.col)
            if nd.y is None:
                nd.y = self._interp(self._rowy, nd.row)
            nd.x += nd.dx
            nd.y += nd.dy
        for nd in later:
            nd.x = nd.x(self) if callable(nd.x) else (self._interp(self._colx, nd.col) if nd.x is None else nd.x)
            nd.y = nd.y(self) if callable(nd.y) else (self._interp(self._rowy, nd.row) if nd.y is None else nd.y)
            nd.x += nd.dx
            nd.y += nd.dy

    @staticmethod
    def _interp(table: dict[int, float], v: float) -> float:
        if float(v).is_integer() and int(v) in table:
            return table[int(v)]
        lo, hi = math.floor(v), math.ceil(v)
        keys = sorted(table)
        if lo not in table:
            lo = max(k for k in keys if k <= v) if any(k <= v for k in keys) else keys[0]
        if hi not in table:
            hi = min(k for k in keys if k >= v) if any(k >= v for k in keys) else keys[-1]
        if lo == hi:
            return table[lo]
        return table[lo] + (table[hi] - table[lo]) * (v - lo) / (hi - lo)

    # -- 端口与走线 --
    def port(self, nd: Node, side: str, off: float = 0.0) -> tuple[float, float]:
        x, y, w, h = nd.x, nd.y, nd.w, nd.h
        if nd.shape == "io" and side in "LR":
            k = 0.22 / 2
            return (x - w / 2 + k if side == "L" else x + w / 2 - k, y + off)
        if nd.shape in ("ellipse", "circle", "conn") and off:
            # 椭圆边上的点
            if side in "TB":
                dx = off
                yy = h / 2 * math.sqrt(max(0.0, 1 - (dx / (w / 2)) ** 2))
                return (x + dx, y - yy if side == "T" else y + yy)
            dy = off
            xx = w / 2 * math.sqrt(max(0.0, 1 - (dy / (h / 2)) ** 2))
            return (x - xx if side == "L" else x + xx, y + dy)
        if nd.shape == "dec" and off:
            if side in "TB":
                f = 1 - abs(off) / (w / 2)
                return (x + off, y - h / 2 * f if side == "T" else y + h / 2 * f)
            f = 1 - abs(off) / (h / 2)
            return (x - w / 2 * f if side == "L" else x + w / 2 * f, y + off)
        return {"T": (x + off, y - h / 2), "B": (x + off, y + h / 2), "L": (x - w / 2, y + off),
                "R": (x + w / 2, y + off)}[side]

    def _sides(self, ed: Edge, a: Node, b: Node) -> tuple[str, str]:
        s, t = ed.s, ed.t
        if s and t:
            return s, t
        dx, dy = b.x - a.x, b.y - a.y
        if abs(dy) < 1e-6:
            s = s or ("R" if dx > 0 else "L")
            t = t or ("L" if dx > 0 else "R")
        elif abs(dx) < 1e-6:
            s = s or ("B" if dy > 0 else "T")
            t = t or ("T" if dy > 0 else "B")
        elif dy > 0:
            if a.shape == "dec" and not s:
                s = "R" if dx > 0 else "L"
                t = t or "T"
            else:
                s = s or "B"
                t = t or "T"
        else:
            s = s or ("R" if dx > 0 else "L")
            t = t or "B"
        return s, t

    # 布局后的坐标查询，供 mid/via 的 lambda 使用
    def X(self, i: str) -> float:
        return self.nodes[i].x

    def Y(self, i: str) -> float:
        return self.nodes[i].y

    def left(self, ids) -> float:
        return min(self.nodes[i].x - self.nodes[i].w / 2 for i in ids)

    def right(self, ids) -> float:
        return max(self.nodes[i].x + self.nodes[i].w / 2 for i in ids)

    def top(self, ids) -> float:
        return min(self.nodes[i].y - self.nodes[i].h / 2 for i in ids)

    def bottom(self, ids) -> float:
        return max(self.nodes[i].y + self.nodes[i].h / 2 for i in ids)

    def route(self, ed: Edge) -> list[tuple[float, float]]:
        a, b = self.nodes[ed.a], self.nodes[ed.b]
        s, t = self._sides(ed, a, b)
        p = self.port(a, s, ed.soff)
        q = self.port(b, t, ed.toff)
        if callable(ed.mid):
            ed.mid = ed.mid(self)
        if callable(ed.via):
            ed.via = ed.via(self)
        if ed.via is not None:
            pts = [p]
            cur_vertical = s in "TB"
            for v in ed.via:
                v = tuple(v)
                last = pts[-1]
                if abs(last[0] - v[0]) > 1e-6 and abs(last[1] - v[1]) > 1e-6:
                    pts.append((last[0], v[1]) if cur_vertical else (v[0], last[1]))
                pts.append(v)
                cur_vertical = abs(pts[-1][0] - pts[-2][0]) < 1e-6
            last = pts[-1]
            if abs(last[0] - q[0]) > 1e-6 and abs(last[1] - q[1]) > 1e-6:
                pts.append((q[0], last[1]) if t in "TB" else (last[0], q[1]))
            pts.append(q)
            return _simplify(pts)
        out = 0.35
        if s in "TB" and t in "TB":
            if abs(p[0] - q[0]) < 1e-6:
                return [p, q]
            if s == "B" and t == "T":
                ym = ed.mid if ed.mid is not None else (p[1] + q[1]) / 2
            elif s == "T" and t == "B":
                ym = ed.mid if ed.mid is not None else (p[1] + q[1]) / 2
            elif s == "B":
                ym = ed.mid if ed.mid is not None else max(p[1], q[1]) + out
            else:
                ym = ed.mid if ed.mid is not None else min(p[1], q[1]) - out
            return _simplify([p, (p[0], ym), (q[0], ym), q])
        if s in "LR" and t in "LR":
            if abs(p[1] - q[1]) < 1e-6:
                return [p, q]
            if s != t:
                xm = ed.mid if ed.mid is not None else (p[0] + q[0]) / 2
            elif s == "R":
                xm = ed.mid if ed.mid is not None else max(p[0], q[0]) + out
            else:
                xm = ed.mid if ed.mid is not None else min(p[0], q[0]) - out
            return _simplify([p, (xm, p[1]), (xm, q[1]), q])
        if s in "LR":
            return _simplify([p, (q[0], p[1]), q])
        return _simplify([p, (p[0], q[1]), q])

    def draw(self, sc: Scene) -> None:
        self.layout()
        for g in self.groups:
            nds = [self.nodes[i] for i in g["ids"]]
            pad = g["pad"]
            ex = g["extra"]
            x0 = min(n.x - n.w / 2 for n in nds) - pad - ex[0]
            y0 = min(n.y - n.h / 2 for n in nds) - pad - ex[1]
            x1 = max(n.x + n.w / 2 for n in nds) + pad + ex[2]
            y1 = max(n.y + n.h / 2 for n in nds) + pad + ex[3]
            title = g["title"]
            if title and g["title_pos"].startswith("top"):
                y0 -= LH + 0.06
            if title and g["title_pos"] == "bottom-left":
                y1 += LH + 0.06
            if g["rrect"]:
                sc.rrect((x0 + x1) / 2, (y0 + y1) / 2, x1 - x0, y1 - y0, r=0.2, fill="white", dash=g["dash"], z=0.5)
            else:
                sc.poly([(x0, y0), (x1, y0), (x1, y1), (x0, y1)], fill="white", dash=g["dash"], z=0.5)
            if title:
                if g["title_pos"] == "top-left":
                    sc.text(x0 + 0.12, y0 + 0.05, title, ha="left", va="top")
                elif g["title_pos"] == "top":
                    sc.text((x0 + x1) / 2, y0 + 0.05, title, va="top")
                elif g["title_pos"] == "bottom-left":
                    sc.text(x0 + 0.12, y1 - 0.05, title, ha="left", va="bottom")
                g["box"] = (x0, y0, x1, y1)
        for nd in self.nodes.values():
            draw_node(sc, nd, self.size)
        routes = []
        for ed in self.edges:
            pts = self.route(ed)
            routes.append((ed, pts))
            sc.line(pts, lw=ed.lw, dash=ed.dash, end=ed.end, start=ed.start)
            if ed.label:
                n0 = len(sc.ops)
                if callable(ed.lpos):
                    ed.lpos = ed.lpos(self)
                place_label(sc, pts, ed.label, ed.lpos, self.size)
                for op in sc.ops[n0:]:
                    if op[0] == "text":
                        self._label_boxes.append((ed, op[1], op[2], op[1] + op[3], op[2] + op[4]))
        for x, y, s, kw in self.free:
            sc.text(x, y, s, **kw)
        self.check(routes)

    _label_boxes: list = []

    def _inside(self, nid: str, x: float, y: float) -> bool:
        n = self.nodes[nid]
        dx, dy = abs(x - n.x), abs(y - n.y)
        if n.shape == "dec":
            return dx / (n.w / 2) + dy / (n.h / 2) < 0.97
        if n.shape in ("ellipse", "circle", "conn"):
            return (dx / (n.w / 2)) ** 2 + (dy / (n.h / 2)) ** 2 < 0.95
        return dx < n.w / 2 - 0.03 and dy < n.h / 2 - 0.03

    def _box_hits(self, nid: str, x0: float, y0: float, x1: float, y1: float) -> bool:
        k = 6
        for i in range(k + 1):
            for j in range(k + 1):
                if self._inside(nid, x0 + (x1 - x0) * i / k, y0 + (y1 - y0) * j / k):
                    return True
        return False

    def check(self, routes) -> None:
        """粗查版式问题：连线穿过结点、连线交叉、结点重叠、标签压到结点。"""
        warn = []
        boxes = {i: (n.x - n.w / 2 + 0.03, n.y - n.h / 2 + 0.03, n.x + n.w / 2 - 0.03, n.y + n.h / 2 - 0.03)
                 for i, n in self.nodes.items() if n.shape not in ("text",)}
        ids = list(boxes)
        for i in range(len(ids)):
            for j in range(i + 1, len(ids)):
                a, b = boxes[ids[i]], boxes[ids[j]]
                if a[0] < b[2] and b[0] < a[2] and a[1] < b[3] and b[1] < a[3]:
                    warn.append(f"结点重叠：{ids[i]} / {ids[j]}")
        segs = []
        for ed, pts in routes:
            for k in range(len(pts) - 1):
                segs.append((ed, pts[k], pts[k + 1]))
                (x0, y0), (x1, y1) = pts[k], pts[k + 1]
                for nid, bx in boxes.items():
                    if nid in (ed.a, ed.b):
                        continue
                    lo_x, hi_x = min(x0, x1), max(x0, x1)
                    lo_y, hi_y = min(y0, y1), max(y0, y1)
                    if lo_x < bx[2] and bx[0] < hi_x + 1e-9 and lo_y < bx[3] and bx[1] < hi_y + 1e-9:
                        steps = 60
                        if any(self._inside(nid, x0 + (x1 - x0) * q / steps, y0 + (y1 - y0) * q / steps)
                               for q in range(steps + 1)):
                            warn.append(f"连线 {ed.a}->{ed.b} 穿过结点 {nid}")
        for i in range(len(segs)):
            for j in range(i + 1, len(segs)):
                e1, a1, b1 = segs[i]
                e2, a2, b2 = segs[j]
                if e1 is e2:
                    continue
                h1 = abs(a1[1] - b1[1]) < 1e-6
                h2 = abs(a2[1] - b2[1]) < 1e-6
                if h1 == h2:
                    continue
                hs, vs = ((a1, b1), (a2, b2)) if h1 else ((a2, b2), (a1, b1))
                y = hs[0][1]
                x = vs[0][0]
                if min(hs[0][0], hs[1][0]) + 0.02 < x < max(hs[0][0], hs[1][0]) - 0.02 and \
                        min(vs[0][1], vs[1][1]) + 0.02 < y < max(vs[0][1], vs[1][1]) - 0.02:
                    warn.append(f"连线交叉：{e1.a}->{e1.b} × {e2.a}->{e2.b}")
        for ed, x0, y0, x1, y1 in self._label_boxes:
            for nid, bx in boxes.items():
                if x0 < bx[2] and bx[0] < x1 and y0 < bx[3] and bx[1] < y1 and self._box_hits(nid, x0, y0, x1, y1):
                    warn.append(f"标签“{ed.label}”压到结点 {nid}")
            for ed2, pts in routes:  # 标签压到别的连线
                if ed2 is ed:
                    continue
                for (ax, ay), (bx_, by_) in zip(pts, pts[1:]):
                    if min(ax, bx_) < x1 and x0 < max(ax, bx_) and min(ay, by_) < y1 and y0 < max(ay, by_):
                        warn.append(f"标签“{ed.label}”压到连线 {ed2.a}->{ed2.b}")
                        break
        self.warnings = warn

    def render(self, path: Path, **kw) -> tuple[float, float]:
        sc = Scene()
        self.draw(sc)
        for w_ in self.warnings:
            print(f"  ! {path.name}: {w_}")
        return sc.render(path, **kw)


def _simplify(pts):
    out = [pts[0]]
    for p in pts[1:]:
        if abs(p[0] - out[-1][0]) < 1e-6 and abs(p[1] - out[-1][1]) < 1e-6:
            continue
        out.append(p)
    # 去掉共线的中间点
    res = [out[0]]
    for i in range(1, len(out) - 1):
        a, b, c = res[-1], out[i], out[i + 1]
        if (abs(a[0] - b[0]) < 1e-6 and abs(b[0] - c[0]) < 1e-6) or (abs(a[1] - b[1]) < 1e-6 and abs(b[1] - c[1]) < 1e-6):
            continue
        res.append(b)
    res.append(out[-1])
    return res


def draw_node(sc: Scene, nd: Node, size: float = FS) -> None:
    x, y, w, h, sh = nd.x, nd.y, nd.w, nd.h, nd.shape
    dash = nd.opts.get("dash", False)
    if sh == "proc" or sh == "ext":
        sc.rect(x, y, w, h, dash=dash)
        if sh == "ext" and nd.opts.get("double", False):
            sc.rect(x, y, w - 0.1, h - 0.1, fill="none")
    elif sh == "dpro":  # 预定义处理：两侧双竖线
        sc.rect(x, y, w, h)
        sc.line([(x - w / 2 + 0.12, y - h / 2), (x - w / 2 + 0.12, y + h / 2)])
        sc.line([(x + w / 2 - 0.12, y - h / 2), (x + w / 2 - 0.12, y + h / 2)])
    elif sh == "term":
        sc.stadium(x, y, w, h)
    elif sh in ("state", "rrect"):
        sc.rrect(x, y, w, h, r=nd.opts.get("r", 0.2), dash=dash)
    elif sh == "dec":
        sc.diamond(x, y, w, h)
    elif sh == "io":
        sc.para(x, y, w, h)
    elif sh in ("ellipse", "circle"):
        sc.ellipse(x, y, w, h, dash=dash)
    elif sh == "db":
        sc.cylinder(x, y, w, h)
    elif sh == "store":
        sc.store(x, y, w, h, tag=nd.opts.get("tag"))
        tag = nd.opts.get("tag")
        if tag:
            tx = x - w / 2 + tw(tag) + 0.24
            sc.text((tx + x + w / 2) / 2, y, "\n".join(nd.lines), size=size)
            return
    elif sh == "box3d":
        sc.box3d(x, y, w, h)
    elif sh == "note":
        sc.note(x, y, w, h)
    elif sh == "init":
        sc.ellipse(x, y, w, h, fill="black")
        return
    elif sh == "final":
        sc.ellipse(x, y, w, h, fill="white")
        sc.ellipse(x, y, w * 0.58, h * 0.58, fill="black", z=2.5)
        return
    elif sh == "fork":
        sc.rect(x, y, w, h, fill="black")
        return
    elif sh == "conn":
        sc.ellipse(x, y, w, h)
    elif sh in ("text", "vtext"):
        pass
    else:
        raise ValueError(sh)
    if nd.lines:
        if sh == "vtext":
            sc.rect(x, y, w, h, dash=dash)
        ul = nd.opts.get("underline", False)
        if nd.opts.get("align") == "left":
            sc.text(x - w / 2 + PADX, y, "\n".join(nd.lines), size=size, ha="left", underline=ul)
        else:
            sc.text(x, y, "\n".join(nd.lines), size=size, underline=ul)


def place_label(sc: Scene, pts, text: str, lpos, size: float = FS) -> None:
    # 起点处过短的一段（几乎对齐时的小拐弯）不算，标签贴着下一段放
    if len(pts) > 2 and math.hypot(pts[1][0] - pts[0][0], pts[1][1] - pts[0][1]) < 0.2:
        pts = [pts[0]] + list(pts[2:]) if abs(pts[2][0] - pts[0][0]) < 0.2 or abs(pts[2][1] - pts[0][1]) < 0.2 \
            else pts[1:]
        if len(pts) >= 2 and abs(pts[1][0] - pts[0][0]) < 0.2:
            pts = [(pts[1][0], pts[0][1])] + list(pts[1:])
    lines = text.split("\n")
    w = lines_w(lines, size)
    h = len(lines) * size * 1.22 * PT
    if isinstance(lpos, tuple) and len(lpos) == 2 and isinstance(lpos[0], (int, float)):
        sc.text(lpos[0], lpos[1], text, size=size, bg=0.04)
        return
    if lpos in (None, "s", "src"):
        a, b = pts[0], pts[1]
        if abs(a[1] - b[1]) < 1e-6:  # 水平段：写在线上方，靠近起点
            d = 1 if b[0] > a[0] else -1
            x = a[0] + d * (0.1 + w / 2)
            sc.text(x, a[1] - 0.06 - h / 2, text, size=size)
        else:  # 竖直段：写在线右侧，靠近起点
            d = 1 if b[1] > a[1] else -1
            y = a[1] + d * (0.03 + h / 2)
            sc.text(a[0] + 0.07 + w / 2, y, text, size=size)
        return
    if lpos in ("h-above", "h-below", "v-right", "v-left"):  # 最长的水平段上方/下方、竖直段右侧/左侧
        horiz = lpos.startswith("h")
        segs = [(pts[i], pts[i + 1]) for i in range(len(pts) - 1)
                if (abs(pts[i][1] - pts[i + 1][1]) < 1e-6) == horiz]
        if segs:
            a, b = max(segs, key=lambda sg: abs(sg[0][0] - sg[1][0]) + abs(sg[0][1] - sg[1][1]))
            mx, my = (a[0] + b[0]) / 2, (a[1] + b[1]) / 2
            if lpos == "h-above":
                sc.text(mx, my - 0.06 - h / 2, text, size=size)
            elif lpos == "h-below":
                sc.text(mx, my + 0.06 + h / 2, text, size=size)
            elif lpos == "v-right":
                sc.text(mx + 0.08 + w / 2, my, text, size=size)
            else:
                sc.text(mx - 0.08 - w / 2, my, text, size=size)
            return
    if lpos in ("sl",):  # 竖直段，写在线左侧
        a, b = pts[0], pts[1]
        d = 1 if b[1] > a[1] else -1
        sc.text(a[0] - 0.08 - w / 2, a[1] + d * (0.08 + h / 2), text, size=size)
        return
    # 中点：取最长的一段，标签压在线上（白底）
    best, seg = -1.0, (pts[0], pts[1])
    for i in range(len(pts) - 1):
        d = math.hypot(pts[i + 1][0] - pts[i][0], pts[i + 1][1] - pts[i][1])
        if d > best:
            best, seg = d, (pts[i], pts[i + 1])
    mx, my = (seg[0][0] + seg[1][0]) / 2, (seg[0][1] + seg[1][1]) / 2
    if lpos == "above" and abs(seg[0][1] - seg[1][1]) < 1e-6:
        sc.text(mx, my - 0.05 - h / 2, text, size=size)
    elif lpos == "right" and abs(seg[0][0] - seg[1][0]) < 1e-6:
        sc.text(mx + 0.08 + w / 2, my, text, size=size)
    elif lpos == "left" and abs(seg[0][0] - seg[1][0]) < 1e-6:
        sc.text(mx - 0.08 - w / 2, my, text, size=size)
    else:
        sc.text(mx, my, text, size=size, bg=0.05)


# ---------------------------------------------------------------------------
# 时序图：解析 Mermaid sequenceDiagram 源码，按 UML 样式画出
# ---------------------------------------------------------------------------

_MSG = re.compile(r"^(?P<a>[^\s\-+>]+?)\s*(?P<arr>-->>|->>|-->|->|--x|-x|--\)|-\))\s*(?P<act>[+-]?)\s*(?P<b>[^\s:]+?)\s*:\s*(?P<t>.*)$")


@dataclass
class SeqPart:
    id: str
    label: str
    actor: bool
    x: float = 0.0
    w: float = 0.0


def sequence(src: str, path: Path, *, max_label: float = 5.2, total_w: float | None = None, gap_min: float = 0.25,
             split_at: list[int] | None = None) -> list[tuple[float, float]]:
    """把 Mermaid 时序图画成黑白 UML 时序图。split_at 给出从第几条消息起另起一张（续图）。"""
    parts: dict[str, SeqPart] = {}
    order: list[str] = []
    events: list[tuple] = []
    autonum = False

    def part(pid: str, label: str | None = None, actor: bool = False) -> None:
        if pid not in parts:
            parts[pid] = SeqPart(pid, clean(label or pid), actor)
            order.append(pid)

    for raw in src.strip().splitlines():
        ln = raw.strip()
        if not ln or ln.startswith("%%") or ln == "sequenceDiagram":
            continue
        if ln == "autonumber":
            autonum = True
            continue
        m = re.match(r"^(participant|actor)\s+(\S+)(?:\s+as\s+(.+))?$", ln)
        if m:
            part(m.group(2), m.group(3), m.group(1) == "actor")
            continue
        m = re.match(r"^(activate|deactivate)\s+(\S+)$", ln)
        if m:
            events.append((m.group(1), m.group(2)))
            continue
        m = re.match(r"^Note\s+(over|right of|left of)\s+([^:]+?)\s*:\s*(.*)$", ln, flags=re.I)
        if m:
            who = [x.strip() for x in m.group(2).split(",")]
            for w_ in who:
                part(w_)
            events.append(("note", m.group(1).lower(), who, clean(m.group(3))))
            continue
        m = re.match(r"^(alt|opt|loop|par|critical|break|rect)\b\s*(.*)$", ln)
        if m:
            events.append(("open", m.group(1), clean(m.group(2))))
            continue
        m = re.match(r"^(else|and|option)\b\s*(.*)$", ln)
        if m:
            events.append(("else", m.group(1), clean(m.group(2))))
            continue
        if ln == "end":
            events.append(("end",))
            continue
        m = _MSG.match(ln)
        if m:
            part(m.group("a"))
            part(m.group("b"))
            events.append(("msg", m.group("a"), m.group("b"), m.group("arr"), m.group("act"), clean(m.group("t"))))
            continue
        raise ValueError(f"无法解析的时序图行：{ln}")

    # 参与者框宽：总宽放不下时，把最宽的名字多折一行（按汉字、空格、驼峰拆），最多 4 行
    def atoms(label: str) -> list[str]:
        out: list[str] = []
        for m in re.finditer(r"[A-Za-z0-9_.\-]+ ?|\s+|.", label.replace("\n", "")):
            t = m.group(0)
            if re.match(r"[A-Za-z0-9_.\-]+ ?$", t) and len(t.strip()) >= 8:  # 长英文词再按驼峰、连字符拆（UniApp、RustFS 不拆）
                out += [x for x in re.split(r"(?<=[a-z0-9])(?=[A-Z])|(?<=-)", t) if x]
            else:
                out.append(t)
        return out

    def split_lines(label: str, m: int) -> str | None:
        a = atoms(label)
        if len(a) < m:
            return None
        best: dict = {}

        def width(i: int, j: int) -> float:
            seg = "".join(a[i:j]).strip()
            if not seg or seg[0] in NO_START or seg[-1] in NO_END:
                return 1e9
            return tw(seg)

        from functools import lru_cache

        @lru_cache(maxsize=None)
        def dp(i: int, k: int):
            if k == 1:
                return (width(i, len(a)), [len(a)])
            res = (1e9, [])
            for j in range(i + 1, len(a) - k + 2):
                w1 = width(i, j)
                if w1 >= res[0]:
                    continue
                w2, cuts = dp(j, k - 1)
                cand = max(w1, w2)
                if cand < res[0]:
                    res = (cand, [j] + cuts)
            return res

        w, cuts = dp(0, m)
        if w >= 1e9:
            return None
        lines, i = [], 0
        for j in cuts:
            lines.append("".join(a[i:j]).strip())
            i = j
        return "\n".join(lines)

    def box_w(p: SeqPart) -> float:
        return max(lines_w(p.label.split("\n")) + 2 * 0.15, 1.0)

    limit = (total_w or MAX_W) - 0.3
    XMIN, XMAX = 0.1, 0.1 + limit          # 每页内容只能落在这个横向范围内

    def refs(evs: list[tuple]) -> set[str]:
        out: set[str] = set()
        for ev in evs:
            if ev[0] == "msg":
                out.update((ev[1], ev[2]))
            elif ev[0] == "note":
                out.update(ev[2])
            elif ev[0] in ("activate", "deactivate"):
                out.add(ev[1])
        return out

    def lay_out(ids: list[str], evs: list[tuple], framed: bool) -> dict[str, SeqPart]:
        """只排本页出现的参与者：名字折行、框宽、横坐标。"""
        ps = {pid: SeqPart(pid, parts[pid].label, parts[pid].actor) for pid in ids}
        for q in ps.values():
            q.label = "\n".join(wrap_balanced(q.label, 3.2))
            q.w = box_w(q)
        n_ = len(ids)
        idx_ = {pid: i for i, pid in enumerate(ids)}
        first, last = ids[0], ids[-1]
        extra_num = 0.45 if autonum else 0.0
        rr = rl = 0.0
        for ev in evs:
            if ev[0] == "msg" and ev[1] == ev[2] == last:
                rr = max(rr, min(tw(ev[5]) + extra_num, 2.2) + 0.17, 0.55)
            elif ev[0] == "note" and ev[1] == "right of" and ev[2][0] == last:
                rr = max(rr, 0.15 + min(tw(ev[3]), 3.6) + 2 * PADX)
            elif ev[0] == "note" and ev[1] == "left of" and ev[2][0] == first:
                rl = max(rl, 0.15 + min(tw(ev[3]), 3.6) + 2 * PADX)
        fpad = 0.17 if framed else 0.0

        def bounds() -> tuple[float, float]:
            lo = XMIN + fpad + max(0.0, rl - ps[first].w / 2)
            hi = XMAX - fpad - max(0.0, rr - ps[last].w / 2)
            return lo, hi

        gmin = gap_min
        while True:
            lo, hi = bounds()
            if sum(q.w for q in ps.values()) + (n_ - 1) * gmin <= hi - lo:
                break
            cands = []
            for q in ps.values():
                k = q.label.count("\n") + 1
                if k >= 4:
                    continue
                lab = split_lines(q.label, k + 1)
                if lab is not None and lines_w(lab.split("\n")) + 2 * 0.15 < q.w - 0.05:
                    cands.append((q, lab))
            if cands:
                q, lab = max(cands, key=lambda c: c[0].w)
                q.label = lab
                q.w = box_w(q)
            elif gmin > 0.12:
                gmin = 0.12
            else:
                raise ValueError(f"{path.name}: 参与者太多，{hi - lo:.1f} cm 放不下")
        lo, hi = bounds()
        if n_ == 1:
            ps[first].x = lo + ps[first].w / 2
            return ps
        gaps = [(ps[ids[i]].w + ps[ids[i + 1]].w) / 2 + gmin for i in range(n_ - 1)]
        extra = (hi - lo) - (ps[first].w / 2 + sum(gaps) + ps[last].w / 2)
        msgs = [ev for ev in evs if ev[0] == "msg" and ev[1] != ev[2]]

        def span(ev):
            return sorted((idx_[ev[1]], idx_[ev[2]]))

        for ev in sorted(msgs, key=lambda e: (span(e)[1] - span(e)[0], -tw(e[5]))):
            i, j = span(ev)
            need = min(tw(ev[5]) + extra_num + 0.45, max_label + 0.45)
            have = sum(gaps[i:j])
            if need > have and extra > 0:
                add = min(need - have, extra)
                for k in range(i, j):
                    gaps[k] += add / (j - i)
                extra -= add
        if extra > 0:
            for k in range(n_ - 1):
                gaps[k] += min(extra / (n_ - 1), 0.5)
        xs = [lo + ps[first].w / 2]
        for g in gaps:
            xs.append(xs[-1] + g)
        for pid, x in zip(ids, xs):
            ps[pid].x = x
        return ps

    pages: list[list[tuple]] = []
    cur: list[tuple] = []
    msg_no = 0
    for ev in events:
        if ev[0] == "msg":
            msg_no += 1
            if split_at and msg_no in split_at and cur:
                pages.append(cur)
                cur = []
        cur.append(ev)
    pages.append(cur)

    sizes = []
    num = 0
    open_stack_carry: list[tuple] = []
    for pi, evs in enumerate(pages):
        used = refs(evs)
        ids = [pid for pid in order if pid in used] or list(order)
        framed = bool(open_stack_carry) or any(ev[0] == "open" for ev in evs)
        ps = lay_out(ids, evs, framed)
        sc = Scene()
        y = 0.0
        head_bottom = 0.0
        bottoms: dict[str, float] = {}
        for pid in ids:
            p = ps[pid]
            nl = p.label.count("\n") + 1
            if p.actor:
                _top, bot = sc.actor(p.x, 0.58)
                sc.text(p.x, bot + 0.04, p.label, va="top")
                hb = bot + 0.04 + nl * LH
            else:
                h = nl * LH + 2 * PADY
                sc.rect(p.x, h / 2, p.w, h)
                sc.text(p.x, h / 2, p.label)
                hb = h
            bottoms[pid] = hb
            head_bottom = max(head_bottom, hb)
        y = head_bottom + 0.3
        stack: list[dict] = []
        # 续图：重新打开跨页的组合片段
        for fr in open_stack_carry:
            stack.append(dict(kind=fr[0], cond=fr[1], y0=y, members=set(fr[2]) & set(ids), elses=[],
                              depth=len(stack)))
            y += LH + 0.25
        acts: dict[str, list[float]] = {}
        act_spans: list[tuple[str, float, float, int]] = []

        def frame_members(who):
            for fr in stack:
                fr["members"].update(who)

        for ev in evs:
            kind = ev[0]
            if kind == "msg":
                _, a, b, arr, act, text = ev
                num += 1
                label = f"{num}. {text}" if autonum else text
                pa, pb = ps[a], ps[b]
                frame_members([a, b])
                if a == b:
                    avail = max(1.2, min(4.2, XMAX - (pa.x + 0.12) - 0.05))
                    lines = wrap_balanced(label, min(avail, max_label))
                    th = len(lines) * LH
                    sc.text(pa.x + 0.12, y, "\n".join(lines), ha="left", va="top", bg=0.03)
                    y += th + 0.05
                    lw_ = 0.5
                    sc.line([(pa.x, y), (pa.x + lw_, y), (pa.x + lw_, y + 0.32), (pa.x + 0.06, y + 0.32)], end="fill",
                            dash=arr.startswith("--"))
                    y += 0.32 + 0.28
                else:
                    span_ = abs(pb.x - pa.x)
                    # 相邻生命线靠得近时，消息文字可以盖过旁边的生命线（白底），不挤成一长条
                    lines = wrap_balanced(label, max(span_ - 0.3, min(max_label, 3.4)))
                    th = len(lines) * LH
                    half = lines_w(lines) / 2 + 0.05
                    cx = min(max((pa.x + pb.x) / 2, XMIN + half), XMAX - half)
                    sc.text(cx, y, "\n".join(lines), va="top", bg=0.03)
                    y += th + 0.06
                    dash = arr.startswith("--")
                    head = "open" if arr in ("-)", "--)") else ("fill" if ">>" in arr else None)
                    if arr in ("-x", "--x"):
                        head = "open"
                    d = 1 if pb.x > pa.x else -1
                    off_a = 0.06 if a in acts and acts[a] else 0
                    off_b = 0.06 if b in acts and acts[b] else 0
                    sc.line([(pa.x + d * off_a, y), (pb.x - d * off_b, y)], dash=dash, end=head)
                    y += 0.32
                if act == "+":
                    acts.setdefault(b, []).append(y - 0.2)
                elif act == "-":
                    if acts.get(a):
                        y0 = acts[a].pop()
                        act_spans.append((a, y0, y - 0.2, len(acts[a])))
            elif kind == "activate":
                acts.setdefault(ev[1], []).append(y - 0.1)
            elif kind == "deactivate":
                if acts.get(ev[1]):
                    y0 = acts[ev[1]].pop()
                    act_spans.append((ev[1], y0, y - 0.1, len(acts[ev[1]])))
            elif kind == "note":
                _, where, who, text = ev
                frame_members(who)
                xs_ = [ps[w_].x for w_ in who]
                if where == "over":
                    x0_, x1_ = min(xs_) - 0.5, max(xs_) + 0.5
                    maxw_ = max(x1_ - x0_ - 2 * PADX, 2.6)
                    lines = wrap_balanced(text, min(maxw_, 6.0, XMAX - XMIN - 2 * PADX))
                    w_ = max(lines_w(lines) + 2 * PADX, x1_ - x0_)
                    cx = (min(xs_) + max(xs_)) / 2
                    cx = min(max(cx, XMIN + w_ / 2), XMAX - w_ / 2)
                elif where == "right of":
                    lines = wrap_balanced(text, max(1.2, min(3.6, XMAX - xs_[0] - 0.15 - 2 * PADX)))
                    w_ = lines_w(lines) + 2 * PADX
                    cx = xs_[0] + 0.15 + w_ / 2
                else:
                    lines = wrap_balanced(text, max(1.2, min(3.6, xs_[0] - 0.15 - XMIN - 2 * PADX)))
                    w_ = lines_w(lines) + 2 * PADX
                    cx = xs_[0] - 0.15 - w_ / 2
                h_ = len(lines) * LH + 2 * PADY
                sc.note(cx, y + h_ / 2, w_, h_)
                sc.text(cx, y + h_ / 2, "\n".join(lines))
                y += h_ + 0.25
            elif kind == "open":
                _, fk, cond = ev
                stack.append(dict(kind=fk, cond=cond, y0=y, members=set(), elses=[], depth=len(stack)))
                y += LH + 0.3
            elif kind == "else":
                stack[-1]["elses"].append((y, ev[2]))
                y += LH + 0.3
            elif kind == "end":
                fr = stack.pop()
                _draw_frame(sc, fr, ps, ids, y, len(stack))
                if stack:
                    stack[-1]["members"].update(fr["members"])
                y += 0.25
        # 页尾仍未闭合的片段：本页画到底，续图里重开
        open_stack_carry = []
        while stack:
            fr = stack.pop()
            _draw_frame(sc, fr, ps, ids, y, len(stack), open_bottom=True)
            open_stack_carry.insert(0, (fr["kind"], fr["cond"] + "（续）" if not fr["cond"].endswith("（续）") else fr["cond"], fr["members"]))
            if stack:
                stack[-1]["members"].update(fr["members"])
        for pid, ys_ in acts.items():
            for y0 in ys_:
                act_spans.append((pid, y0, y, 0))
        y_end = y + 0.1
        for pid in ids:
            p = ps[pid]
            sc.line([(p.x, bottoms[pid]), (p.x, y_end)], dash=True, z=1)
        for pid, y0, y1, depth in act_spans:
            x = ps[pid].x + depth * 0.08
            sc.rect(x, (y0 + y1) / 2, 0.16, max(y1 - y0, 0.2), z=1.5)
        suffix = "" if pi == 0 else f"-{pi + 1}"
        out = path.with_name(path.stem + suffix + path.suffix)
        sizes.append(sc.render(out))
    return sizes


def _draw_frame(sc: Scene, fr: dict, parts: dict, order: list[str], y_end: float, depth: int,
                open_bottom: bool = False) -> None:
    members = [m for m in order if m in fr["members"]] or order
    xs = [parts[m].x for m in members]
    ws = [parts[m].w for m in members]
    inset = 0.12 * depth
    x0 = min(x - w / 2 for x, w in zip(xs, ws)) - 0.15 + inset
    x1 = max(x + w / 2 for x, w in zip(xs, ws)) + 0.15 - inset
    if len(members) == 1:
        x1 = max(x1, xs[0] + 2.4)
    y0 = fr["y0"]
    if fr["kind"] == "rect":
        sc.poly([(x0, y0), (x1, y0), (x1, y_end), (x0, y_end)], fill="none", dash=True, z=0.8)
        return
    if open_bottom:
        sc.line([(x0, y_end), (x0, y0), (x1, y0), (x1, y_end)], z=0.8)
    else:
        sc.poly([(x0, y0), (x1, y0), (x1, y_end), (x0, y_end)], fill="none", z=0.8)
    tag = fr["kind"]
    tw_ = tw(tag) + 0.3
    th_ = LH + 0.08
    sc.poly([(x0, y0), (x0 + tw_, y0), (x0 + tw_, y0 + th_ - 0.12), (x0 + tw_ - 0.12, y0 + th_), (x0, y0 + th_)],
            fill="white", z=0.9)
    sc.text(x0 + tw_ / 2 - 0.04, y0 + th_ / 2, tag)
    if fr["cond"]:
        sc.text(x0 + tw_ + 0.12, y0 + th_ / 2, f"[{fr['cond']}]", ha="left", bg=0.03)
    for ye, cond in fr["elses"]:
        sc.line([(x0, ye), (x1, ye)], dash=True, z=0.8)
        if cond:
            sc.text(x0 + 0.15, ye + 0.05 + LH / 2, f"[{cond}]", ha="left", bg=0.03)


# ---------------------------------------------------------------------------
# 陈氏 E-R 图：矩形实体、菱形联系、椭圆属性（主码加下划线），直线连接，线旁标 1、N、M
# 实体放在网格上，用模拟退火找交叉少、不重叠的摆法；联系的菱形放在两端实体连线的中点
# ---------------------------------------------------------------------------

def _seg_rect(p, q, cx, cy, w, h) -> bool:
    """线段 pq 是否穿过以 (cx, cy) 为中心的矩形（Liang–Barsky）。"""
    x0, y0, x1, y1 = cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2
    dx, dy = q[0] - p[0], q[1] - p[1]
    t0, t1 = 0.0, 1.0
    for pp, qq in ((-dx, p[0] - x0), (dx, x1 - p[0]), (-dy, p[1] - y0), (dy, y1 - p[1])):
        if abs(pp) < 1e-12:
            if qq < 0:
                return False
            continue
        t = qq / pp
        if pp < 0:
            t0 = max(t0, t)
        else:
            t1 = min(t1, t)
        if t0 > t1:
            return False
    return True


def _cross(p1, p2, p3, p4) -> bool:
    def o(a, b, c):
        return (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])
    d1, d2, d3, d4 = o(p3, p4, p1), o(p3, p4, p2), o(p1, p2, p3), o(p1, p2, p4)
    return d1 * d2 < -1e-9 and d3 * d4 < -1e-9


def _clip(shape: dict, tx: float, ty: float) -> tuple[float, float]:
    """从形状中心朝 (tx, ty) 出发，求与形状边界的交点。"""
    cx, cy, w, h = shape["x"], shape["y"], shape["w"], shape["h"]
    dx, dy = tx - cx, ty - cy
    if abs(dx) < 1e-9 and abs(dy) < 1e-9:
        return cx, cy
    k = shape["kind"]
    if k == "rel":
        t = 1 / (abs(dx) / (w / 2) + abs(dy) / (h / 2))
    elif k == "attr":
        t = 1 / math.sqrt((dx / (w / 2)) ** 2 + (dy / (h / 2)) ** 2)
    else:
        t = min((w / 2) / abs(dx) if abs(dx) > 1e-9 else math.inf, (h / 2) / abs(dy) if abs(dy) > 1e-9 else math.inf)
    return cx + dx * t, cy + dy * t


def chen(path: Path, ents: list[tuple], rels: list[tuple], links: list[tuple] = (), *, cols: int = 3, rows: int = 6,
         px: float = 5.2, py: float = 2.6, fixed: dict | None = None, iters: int = 6000, seeds: int = 4,
         attr_dist: float = 0.55, place: dict | None = None) -> tuple[float, float]:
    """ents: (id, 名称, [(属性, 是否主码), ...], 是否联系实体)；rels: (名称, a, b, a 端基数, b 端基数, 虚线?, [属性])；
    links: 联系实体与两端实体的直接连线 (a, b, a 端基数, b 端基数)。place 可以直接给出实体的网格坐标，跳过退火。"""
    import random

    E: dict[str, dict] = {}
    for e in ents:
        eid, name = e[0], clean(e[1])
        attrs = e[2] if len(e) > 2 else []
        assoc = e[3] if len(e) > 3 else False
        w = tw(name) + (1.3 if assoc else 0.6)
        h = LH + (0.7 if assoc else 0.36)
        E[eid] = dict(id=eid, kind="ent", name=name, attrs=attrs, assoc=assoc, w=w, h=h, x=0.0, y=0.0)
    R: list[dict] = []
    for r in rels:
        name, a, b, ca, cb = r[:5]
        dash = r[5] if len(r) > 5 else False
        rattrs = r[6] if len(r) > 6 else []
        t = tw(name)
        bb = (t / 2.0 + LH) / 2 + 0.07
        R.append(dict(kind="rel", name=name, a=a, b=b, ca=ca, cb=cb, dash=dash, attrs=rattrs, w=4 * bb, h=2 * bb,
                      x=0.0, y=0.0))
    L = [dict(a=lk[0], b=lk[1], ca=lk[2], cb=lk[3], dash=lk[4] if len(lk) > 4 else False) for lk in links]
    pairs: dict = {}
    for r in R:
        if r["a"] != r["b"]:
            pairs.setdefault(frozenset((r["a"], r["b"])), []).append(r)

    CAND = [(0.5, 0.0), (0.38, 0.0), (0.62, 0.0), (0.5, 0.8), (0.5, -0.8), (0.38, 0.8), (0.62, -0.8),
            (0.38, -0.8), (0.62, 0.8)]   # 菱形在两端实体连线上的位置（比例、垂直偏移 cm）

    def place_rels() -> None:
        for grp in pairs.values():
            n = len(grp)
            for k, r in enumerate(grp):
                a, b = E[r["a"]], E[r["b"]]
                t, o = CAND[r.get("pos", 0)]
                mx, my = a["x"] + (b["x"] - a["x"]) * t, a["y"] + (b["y"] - a["y"]) * t
                dx, dy = b["x"] - a["x"], b["y"] - a["y"]
                d = math.hypot(dx, dy) or 1.0
                nx, ny = -dy / d, dx / d
                step = 1.6 if abs(dx) > abs(dy) else 2.9
                off = (k - (n - 1) / 2) * step + o
                r["x"], r["y"] = mx + nx * off, my + ny * off

    ids = list(E)
    cells = [(c, r) for r in range(rows) for c in range(cols)]

    def apply(assign) -> None:
        for eid, (c, r) in assign.items():
            E[eid]["x"], E[eid]["y"] = c * px, r * py
        place_rels()

    def cost() -> float:
        segs = []
        for i, r in enumerate(R):
            if r["a"] == r["b"]:
                continue
            a, b = E[r["a"]], E[r["b"]]
            segs.append((("r", i), r["a"], r["b"], (a["x"], a["y"]), (r["x"], r["y"])))
            segs.append((("r", i), r["a"], r["b"], (r["x"], r["y"]), (b["x"], b["y"])))
        for i, lk in enumerate(L):
            a, b = E[lk["a"]], E[lk["b"]]
            segs.append((("l", i), lk["a"], lk["b"], (a["x"], a["y"]), (b["x"], b["y"])))
        c = 0.0
        for s in segs:
            c += 0.25 * math.hypot(s[4][0] - s[3][0], s[4][1] - s[3][1])
        for i in range(len(segs)):
            si = segs[i]
            for j in range(i + 1, len(segs)):
                sj = segs[j]
                if si[0] == sj[0] or {si[1], si[2]} & {sj[1], sj[2]}:
                    continue
                if _cross(si[3], si[4], sj[3], sj[4]):
                    c += 40
        shapes = [(eid, e["x"], e["y"], e["w"] + 0.2, e["h"] + 0.2) for eid, e in E.items()]
        shapes += [(("r", i), r["x"], r["y"], r["w"] * 0.62, r["h"] * 0.62) for i, r in enumerate(R) if r["a"] != r["b"]]
        for s in segs:
            for sh in shapes:
                if sh[0] in (s[1], s[2], s[0]):
                    continue
                if _seg_rect(s[3], s[4], sh[1], sh[2], sh[3], sh[4]):
                    c += 120
        # 重叠检查用更大的框：实体上下留出放属性的地方，菱形按实际大小
        boxes = [(eid, e["x"], e["y"], e["w"] + 0.3, e["h"] + 0.3) for eid, e in E.items()]
        boxes += [(("r", i), r["x"], r["y"], r["w"] * 0.9, r["h"] * 0.9) for i, r in enumerate(R) if r["a"] != r["b"]]
        for i in range(len(boxes)):
            for j in range(i + 1, len(boxes)):
                a, b = boxes[i], boxes[j]
                if abs(a[1] - b[1]) < (a[3] + b[3]) / 2 + 0.1 and abs(a[2] - b[2]) < (a[4] + b[4]) / 2 + 0.1:
                    c += 300
        m0 = (MAX_W - 0.3 - (cols - 1) * px) / 2      # 菱形不能伸出版心
        for r in R:
            if r["a"] != r["b"] and (r["x"] - r["w"] / 2 < -m0 or r["x"] + r["w"] / 2 > (cols - 1) * px + m0):
                c += 200
        return c

    if place:
        apply(place)
    else:
        best_all = None
        for sd in range(seeds):
            rnd = random.Random(sd + 7)
            assign = dict(fixed or {})
            free = [cl for cl in cells if cl not in assign.values()]
            rnd.shuffle(free)
            for eid in ids:
                if eid not in assign:
                    assign[eid] = free.pop()
            apply(assign)
            cur = cost()
            best = (cur, dict(assign), [0] * len(R))
            movable = [i for i in ids if not fixed or i not in fixed]
            for r in R:
                r["pos"] = 0
            for it in range(iters):
                temp = 60 * (1 - it / iters) + 0.5
                if rnd.random() < 0.3:           # 换一个菱形的位置
                    r = rnd.choice(R)
                    old_pos = r.get("pos", 0)
                    r["pos"] = rnd.randrange(len(CAND))
                    place_rels()
                    new = cost()
                    if new <= cur or rnd.random() < math.exp((cur - new) / temp):
                        cur = new
                        if cur < best[0]:
                            best = (cur, dict(assign), [x.get("pos", 0) for x in R])
                    else:
                        r["pos"] = old_pos
                        place_rels()
                    continue
                eid = rnd.choice(movable)
                used = {v: k for k, v in assign.items()}
                cell = rnd.choice(cells)
                other = used.get(cell)
                if other == eid or (other and fixed and other in fixed):
                    continue
                old = assign[eid]
                assign[eid] = cell
                if other:
                    assign[other] = old
                apply(assign)
                new = cost()
                if new <= cur or rnd.random() < math.exp((cur - new) / temp):
                    cur = new
                    if cur < best[0]:
                        best = (cur, dict(assign), [x.get("pos", 0) for x in R])
                else:
                    assign[eid] = old
                    if other:
                        assign[other] = cell
            if best_all is None or best[0] < best_all[0]:
                best_all = best
        for r, ps in zip(R, best_all[2]):
            r["pos"] = ps
        apply(best_all[1])
        print(f"  {path.name}: E-R 布局代价 {best_all[0]:.0f}；网格 {best_all[1]}")

    sc = Scene()
    lines: list = []   # 已画的线段，供放属性时避让

    def draw_line(p, q, dash=False):
        sc.line([p, q], dash=dash)
        lines.append((p, q))

    def card(p, q, text):
        """在 p（实体边界）到 q（菱形边界）这段线的中部旁边写基数。"""
        mx, my = p[0] + (q[0] - p[0]) * 0.5, p[1] + (q[1] - p[1]) * 0.5
        dx, dy = q[0] - p[0], q[1] - p[1]
        d = math.hypot(dx, dy) or 1.0
        nx, ny = -dy / d, dx / d
        if ny > 0 or (abs(ny) < 1e-6 and nx < 0):
            nx, ny = -nx, -ny
        sc.text(mx + nx * 0.22, my + ny * 0.22, text)

    for r in R:
        if r["a"] == r["b"]:
            continue
        a, b = E[r["a"]], E[r["b"]]
        pa, pr1 = _clip(a, r["x"], r["y"]), _clip(r, a["x"], a["y"])
        pb, pr2 = _clip(b, r["x"], r["y"]), _clip(r, b["x"], b["y"])
        draw_line(pa, pr1, r["dash"])
        draw_line(pr2, pb, r["dash"])
        if r["ca"]:
            card(pa, pr1, r["ca"])
        if r["cb"]:
            card(pb, pr2, r["cb"])
    for lk in L:
        a, b = E[lk["a"]], E[lk["b"]]
        pa, pb = _clip(a, b["x"], b["y"]), _clip(b, a["x"], a["y"])
        draw_line(pa, pb, lk["dash"])
        mid = ((pa[0] + pb[0]) / 2, (pa[1] + pb[1]) / 2)
        if lk["ca"]:
            card(pa, mid, lk["ca"])
        if lk["cb"]:
            card(pb, mid, lk["cb"])
    # 自联系：菱形放在实体斜上方，两条线分别连到菱形的两个顶点
    occupied = [(e["x"], e["y"], e["w"], e["h"]) for e in E.values()] + \
               [(r["x"], r["y"], r["w"], r["h"]) for r in R if r["a"] != r["b"]]
    for r in R:
        if r["a"] != r["b"]:
            continue
        e = E[r["a"]]
        best = None
        for sx, sy, k in [(sx, sy, k) for k in (0.8, 1.3) for sx in (1, -1) for sy in (-1, 1)]:
            if True:
                x = e["x"] + sx * (e["w"] / 2 + r["w"] / 2 + k)
                y = e["y"] + sy * (e["h"] / 2 + r["h"] / 2 + k * 0.6)
                hit = sum(1 for o in occupied if abs(o[0] - x) < (o[2] + r["w"]) / 2 + 0.1 and
                          abs(o[1] - y) < (o[3] + r["h"]) / 2 + 0.1)
                hit += sum(1 for p, q in lines if _seg_rect(p, q, x, y, r["w"], r["h"]))
                xs0 = [o["x"] for o in E.values()]
                mg = (MAX_W - 0.3 - (max(xs0) - min(xs0))) / 2
                if x - r["w"] / 2 < min(xs0) - mg or x + r["w"] / 2 > max(xs0) + mg:
                    hit += 50
                hit += k
                if best is None or hit < best[0]:
                    best = (hit, x, y, sx, sy)
        _, x, y, sx, sy = best
        r["x"], r["y"] = x, y
        occupied.append((x, y, r["w"], r["h"]))
        p1 = (e["x"] + sx * e["w"] / 4, e["y"] + sy * e["h"] / 2)        # 实体上（下）边 → 菱形下（上）顶点
        q1 = (x, y - sy * r["h"] / 2)
        p2 = (e["x"] + sx * e["w"] / 2, e["y"] + sy * e["h"] / 4)         # 实体左（右）边 → 菱形左（右）顶点
        q2 = (x - sx * r["w"] / 2, y)
        draw_line(p1, q1, r["dash"])
        draw_line(p2, q2, r["dash"])
        card(p1, (p1[0], q1[1]), r["ca"])
        card(p2, (q2[0], p2[1]), r["cb"])
    for e in E.values():
        sc.rect(e["x"], e["y"], e["w"], e["h"])
        if e["assoc"]:
            sc.diamond(e["x"], e["y"], e["w"] - 0.16, e["h"] - 0.12)
        sc.text(e["x"], e["y"], e["name"])
    for r in R:
        sc.diamond(r["x"], r["y"], r["w"], r["h"])
        sc.text(r["x"], r["y"], r["name"])

    # 属性：在实体（联系）四周找不压别的东西的位置，整张图的宽度不超过版心
    xs_ = [e["x"] for e in E.values()]
    margin = (MAX_W - 0.3 - (max(xs_) - min(xs_))) / 2
    xlo, xhi = min(xs_) - margin, max(xs_) + margin

    def put_attrs(owner: dict, attrs: list) -> None:
        for at in attrs:
            text, key = at[0], at[1]
            hint = at[2] if len(at) > 2 else None       # 指定方向（度，0 向右，90 向下），只在附近 ±30° 里找
            t = clean(text)
            lines_ = wrap_balanced(t, 2.4)
            aw = lines_w(lines_) * 1.25 + 0.42
            ah = max(len(lines_) * LH * 1.35 + 0.2, 0.7)
            best = None
            angs = range(0, 360, 15) if hint is None else range(hint - 30, hint + 31, 10)
            for ang in angs:
                for dist in (0.0, 0.4, 0.8, 1.3, 1.9):
                    a = math.radians(ang)
                    ux, uy = math.cos(a), math.sin(a)
                    # 属性中心到实体边界的距离再加 attr_dist
                    bx = owner["w"] / 2 + aw / 2 + attr_dist + dist
                    by = owner["h"] / 2 + ah / 2 + attr_dist + dist
                    x, y = owner["x"] + ux * bx, owner["y"] + uy * by
                    hit = 0.0
                    for o in occupied:
                        if abs(o[0] - x) < (o[2] + aw) / 2 + 0.12 and abs(o[1] - y) < (o[3] + ah) / 2 + 0.12:
                            hit += 40
                    for p, q in lines:
                        if _seg_rect(p, q, x, y, aw * 0.9, ah * 0.9):
                            hit += 25
                    p0 = _clip(owner, x, y)
                    for p, q in lines:
                        if _cross(p0, (x, y), p, q):
                            hit += 8
                    for o in occupied:                      # 属性的连线不能穿过别的图形
                        if abs(o[0] - owner["x"]) < 1e-6 and abs(o[1] - owner["y"]) < 1e-6:
                            continue
                        if _seg_rect(p0, (x, y), o[0], o[1], o[2] * 0.85, o[3] * 0.85):
                            hit += 25
                    hit += dist * 1.5
                    if hint is not None:
                        hit += abs(ang - hint) * 0.08
                    if x - aw / 2 < xlo or x + aw / 2 > xhi:   # 不超出版心
                        hit += 200
                    if best is None or hit < best[0]:
                        best = (hit, x, y)
            _, x, y = best
            p0 = _clip(owner, x, y)
            el = dict(kind="attr", x=x, y=y, w=aw, h=ah)
            p1 = _clip(el, owner["x"], owner["y"])
            draw_line(p0, p1)
            sc.ellipse(x, y, aw, ah)
            sc.text(x, y, "\n".join(lines_), underline=key)
            occupied.append((x, y, aw, ah))

    for e in E.values():
        put_attrs(e, e["attrs"])
    for r in R:
        if r["attrs"]:
            put_attrs(r, r["attrs"])
    return sc.render(path)


# ---------------------------------------------------------------------------
# 数据流图（结构化分析画法）：外部实体是方框，加工是圆（第一行写编号），数据存储是开口矩形（左格写编号，
# 重复画出的存储在编号格里多一条竖线）；数据流是直线箭头，可以斜着走，标签横写在线旁边
# ---------------------------------------------------------------------------

def _seg_param(shape: dict, p, q, enter: bool) -> float:
    """直线 p→q 与形状边界交点的参数 t：enter=False 取离开形状处（p 在形状内），enter=True 取进入形状处（q 在形状内）。"""
    dx, dy = q[0] - p[0], q[1] - p[1]
    cx, cy, w, h = shape["x"], shape["y"], shape["w"], shape["h"]
    if shape["kind"] == "proc":
        r = w / 2
        fx, fy = p[0] - cx, p[1] - cy
        a = dx * dx + dy * dy
        b = 2 * (fx * dx + fy * dy)
        c = fx * fx + fy * fy - r * r
        disc = math.sqrt(max(b * b - 4 * a * c, 0.0))
        return (-b - disc) / (2 * a) if enter else (-b + disc) / (2 * a)
    x0, y0, x1, y1 = cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2
    t0, t1 = -math.inf, math.inf
    for pp, qq in ((-dx, p[0] - x0), (dx, x1 - p[0]), (-dy, p[1] - y0), (dy, y1 - p[1])):
        if abs(pp) < 1e-12:
            continue
        t = qq / pp
        if pp < 0:
            t0 = max(t0, t)
        else:
            t1 = min(t1, t)
    return t0 if enter else t1


def _pt_seg_dist(px, py, a, b) -> float:
    dx, dy = b[0] - a[0], b[1] - a[1]
    L2 = dx * dx + dy * dy
    t = 0.0 if L2 < 1e-12 else max(0.0, min(1.0, ((px - a[0]) * dx + (py - a[1]) * dy) / L2))
    return math.hypot(px - a[0] - t * dx, py - a[1] - t * dy)


def dfd(path: Path, nodes: dict, flows: list, *, proc_d: float = 1.8, label_w: float = 2.6) -> tuple[float, float]:
    """nodes: id -> dict(kind=ext|proc|store, text, x, y, 可选 w/h/d/tag/dup)；加工的 text 写成“编号 名称”，名称里可用 \\n 断行。
    flows: (起点, 终点, 标签, 选项)。选项：off 平行偏移（cm，正值偏向前进方向左侧；一对来回的数据流都写 off=0.15，
    就分在两侧）；ax/ay、bx/by 两端瞄准点相对形状中心的偏移；side 标签在前进方向的 l 左侧或 r 右侧；t 标签沿线的位置；
    w 标签折行宽度；lab 直接给标签中心；dx/dy 再微调；both 双向箭头。"""
    sc = Scene()
    shp: dict[str, dict] = {}
    for nid, nd in nodes.items():
        kind, text, x, y = nd["kind"], nd["text"], nd["x"], nd["y"]
        if kind == "proc":
            num, _, name = text.partition(" ")
            lines = [num] + name.split("\n")
            n = len(lines)
            r = max(math.hypot(tw(s) / 2, abs((i - (n - 1) / 2) * LH) + LH / 2) for i, s in enumerate(lines)) + 0.1
            d = nd.get("d") or max(proc_d, 2 * r)
            shp[nid] = dict(kind="proc", x=x, y=y, w=d, h=d)
            sc.ellipse(x, y, d, d)
            sc.text(x, y, "\n".join(lines))
        elif kind == "store":
            tag = nd["tag"]
            tagw = tw(tag) + 0.24
            lines = text.split("\n")
            w = nd.get("w") or tagw + lines_w(lines) + 0.4
            h = nd.get("h") or max(len(lines) * LH + 0.24, 0.62)
            shp[nid] = dict(kind="store", x=x, y=y, w=w, h=h)
            tx = sc.store(x, y, w, h, tag=tag)
            if nd.get("dup"):
                x0 = x - w / 2 + 0.09
                sc.line([(x0, y - h / 2), (x0, y + h / 2)], z=2.2)
            sc.text((tx + x + w / 2) / 2, y, "\n".join(lines))
        else:
            lines = text.split("\n")
            w = nd.get("w") or max(lines_w(lines) + 0.44, 1.5)
            h = nd.get("h") or max(len(lines) * LH + 0.3, 0.7)
            shp[nid] = dict(kind="ext", x=x, y=y, w=w, h=h)
            sc.rect(x, y, w, h)
            sc.text(x, y, "\n".join(lines))
    segs = []
    for fl in flows:
        a, b, label = fl[0], fl[1], fl[2]
        o = fl[3] if len(fl) > 3 else {}
        A, B = shp[a], shp[b]
        pa = (A["x"] + o.get("ax", 0.0), A["y"] + o.get("ay", 0.0))
        pb = (B["x"] + o.get("bx", 0.0), B["y"] + o.get("by", 0.0))
        dx, dy = pb[0] - pa[0], pb[1] - pa[1]
        L = math.hypot(dx, dy)
        nx, ny = dy / L, -dx / L
        off = o.get("off", 0.0)
        pa = (pa[0] + nx * off, pa[1] + ny * off)
        pb = (pb[0] + nx * off, pb[1] + ny * off)
        ta, tb = _seg_param(A, pa, pb, False), _seg_param(B, pa, pb, True)
        p = (pa[0] + dx * ta, pa[1] + dy * ta)
        q = (pa[0] + dx * tb, pa[1] + dy * tb)
        sc.line([p, q], end="fill", start="fill" if o.get("both") else None)
        segs.append(dict(a=a, b=b, p=p, q=q, n=(nx, ny), o=o, label=label))

    placed: list[tuple] = []

    def hits(box, si) -> list[str]:
        x0, y0, x1, y1 = box
        out = []
        for j, sg in enumerate(segs):
            if j != si and _seg_rect(sg["p"], sg["q"], (x0 + x1) / 2, (y0 + y1) / 2, x1 - x0 + 0.08, y1 - y0 + 0.06):
                out.append(f"连线 {sg['a']}->{sg['b']}")
        for nid, s_ in shp.items():
            if s_["kind"] == "proc":
                ddx = max(x0 - s_["x"], 0.0, s_["x"] - x1)
                ddy = max(y0 - s_["y"], 0.0, s_["y"] - y1)
                hit = math.hypot(ddx, ddy) < s_["w"] / 2 + 0.05
            else:
                hit = x0 < s_["x"] + s_["w"] / 2 + 0.05 and s_["x"] - s_["w"] / 2 - 0.05 < x1 and \
                    y0 < s_["y"] + s_["h"] / 2 + 0.04 and s_["y"] - s_["h"] / 2 - 0.04 < y1
            if hit:
                out.append(nid)
        for name2, (u0, v0, u1, v1) in placed:
            if x0 < u1 + 0.08 and u0 < x1 + 0.08 and y0 < v1 + 0.05 and v0 < y1 + 0.05:
                out.append(f"标签“{name2}”")
        return out

    warn = []
    for si, sg in enumerate(segs):
        label, o = sg["label"], sg["o"]
        if not label:
            continue
        lines = label.split("\n") if "\n" in label else wrap_balanced(clean(label), o.get("w", label_w))
        w, h = lines_w(lines), len(lines) * LH
        name = "".join(lines)
        p, q = sg["p"], sg["q"]
        cands = []
        if "lab" in o:
            cands.append(o["lab"])
        else:
            pref = o.get("side", "l")
            sides = [pref] if "side" in o else [pref, "r" if pref == "l" else "l"]
            t0 = o.get("t", 0.5)
            ts = [t0] if "t" in o else [0.5, 0.4, 0.6, 0.3, 0.7, 0.22, 0.78]
            for side in sides:
                for t in ts:
                    mx, my = p[0] + (q[0] - p[0]) * t, p[1] + (q[1] - p[1]) * t
                    sx, sy = sg["n"] if side == "l" else (-sg["n"][0], -sg["n"][1])
                    dist = abs(sx) * w / 2 + abs(sy) * h / 2 + 0.07
                    cands.append((mx + sx * dist + o.get("dx", 0.0), my + sy * dist + o.get("dy", 0.0)))
        best = None
        for k, (cx, cy) in enumerate(cands):
            box = (cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
            hs = hits(box, si)
            if best is None or len(hs) < len(best[2]):
                best = ((cx, cy), box, hs)
            if not hs:
                break
        (cx, cy), box, hs = best
        sc.text(cx, cy, "\n".join(lines))
        placed.append((name, box))
        for h_ in hs:
            warn.append(f"标签“{name}”压到 {h_}")
    for i_ in range(len(segs)):
        for j_ in range(i_ + 1, len(segs)):
            if _cross(segs[i_]["p"], segs[i_]["q"], segs[j_]["p"], segs[j_]["q"]):
                warn.append(f"连线交叉：{segs[i_]['a']}->{segs[i_]['b']} × {segs[j_]['a']}->{segs[j_]['b']}")
    for sg in segs:
        for nid, s_ in shp.items():
            if nid in (sg["a"], sg["b"]):
                continue
            if s_["kind"] == "proc":
                if _pt_seg_dist(s_["x"], s_["y"], sg["p"], sg["q"]) < s_["w"] / 2 + 0.05:
                    warn.append(f"连线 {sg['a']}->{sg['b']} 穿过 {nid}")
            elif _seg_rect(sg["p"], sg["q"], s_["x"], s_["y"], s_["w"] + 0.1, s_["h"] + 0.1):
                warn.append(f"连线 {sg['a']}->{sg['b']} 穿过 {nid}")
    for w_ in warn:
        print(f"  ! {path.name}: {w_}")
    return sc.render(path)


# ---------------------------------------------------------------------------
# 陈氏 E-R 图（手工给坐标）：矩形是实体，菱形是联系，椭圆是属性（主码加下划线），连线都是直线，
# 基数写在靠近实体的一端。所有图形的中心坐标由调用方给出，这里只负责画和检查。
# ---------------------------------------------------------------------------

def er_shape(kind: str, text: str, x: float, y: float, **kw) -> dict:
    lines = clean(text).split("\n")
    w_ = lines_w(lines)
    n = len(lines)
    if kind == "ent":
        w, h = max(w_ + 0.6, 1.7), max(n * LH + 0.36, 0.8)
        if kw.get("assoc"):
            w, h = max(w_ * 1.9 + 0.5, 2.0), 1.05
    elif kind == "rel":
        w, h = max(w_ * 1.6 + 0.4, 1.9), max(n * LH * 2.1 + 0.25, 1.15)
    else:
        w, h = w_ + 0.62, max(n * LH * 1.25 + 0.26, 0.72)
    d = dict(kind={"ent": "ent", "rel": "rel", "attr": "attr"}[kind], text="\n".join(lines), x=x, y=y, w=w, h=h)
    d.update(kw)
    return d


def er(path: Path, shapes: dict, links: list, *, gap: float = 0.36, off: float = 0.2) -> tuple[float, float]:
    """shapes：id -> er_shape(...)；links：(a, b, 基数或 None, opts)，a、b 是两个图形的 id，基数写在 a 端（a 是实体时）。
    opts：pa / pb 指定连线落在 a / b 上的点（相对中心的偏移，用于自联系），dash 虚线，side 基数写在线的哪一侧（1 或 -1），
    t 基数离实体边界的距离。"""
    sc = Scene()
    segs = []      # (p, q, a, b)
    labels = []    # (x0, y0, x1, y1, text)
    warns = []

    def pt(s, other, given):
        if given is not None:
            return (s["x"] + given[0], s["y"] + given[1])
        return _clip(s, other[0], other[1])

    pend = []
    for a, b, card, *rest in links:
        o = rest[0] if rest else {}
        A, B = shapes[a], shapes[b]
        pa = pt(A, (B["x"] + (o.get("pb") or (0, 0))[0], B["y"] + (o.get("pb") or (0, 0))[1]), o.get("pa"))
        pb = pt(B, (A["x"] + (o.get("pa") or (0, 0))[0], A["y"] + (o.get("pa") or (0, 0))[1]), o.get("pb"))
        sc.line([pa, pb], dash=o.get("dash", False))
        segs.append((pa, pb, a, b))
        if card:
            pend.append((len(segs) - 1, card, o))
    # 先画完全部连线，再放基数：每个基数在线的两侧、离实体几个距离上找不压线、不压图形、不压别的基数的位置
    for si, card, o in pend:
        pa, pb, a, b = segs[si]
        dx, dy = pb[0] - pa[0], pb[1] - pa[1]
        d = math.hypot(dx, dy) or 1.0
        ux, uy = dx / d, dy / d
        nx, ny = -uy, ux
        lw_ = lines_w(card.split("\n"))
        lh_ = len(card.split("\n")) * LH
        t0 = o.get("t", gap)
        best = None
        for j, t in enumerate((t0, t0 + 0.2, t0 + 0.4, t0 + 0.65)):
            for side in ((o["side"],) if "side" in o else (1, -1)):
                k = off + abs(nx) * lw_ / 2 + abs(ny) * lh_ / 2
                cx = pa[0] + ux * (t + 0.05) + nx * side * k
                cy = pa[1] + uy * (t + 0.05) + ny * side * k
                box = (cx - lw_ / 2, cy - lh_ / 2, cx + lw_ / 2, cy + lh_ / 2)
                hit = 0
                for sj, (p, q, *_) in enumerate(segs):
                    if sj != si and _seg_rect(p, q, cx, cy, lw_ + 0.1, lh_ + 0.06):
                        hit += 1
                for s_ in shapes.values():
                    if abs(s_["x"] - cx) < (s_["w"] + lw_) / 2 + 0.03 and abs(s_["y"] - cy) < (s_["h"] + lh_) / 2 + 0.02:
                        hit += 1
                for l in labels:
                    if box[0] < l[2] + 0.05 and l[0] - 0.05 < box[2] and box[1] < l[3] and l[1] < box[3]:
                        hit += 1
                score = hit * 10 + j
                if best is None or score < best[0]:
                    best = (score, cx, cy, box)
        _, cx, cy, box = best
        sc.text(cx, cy, card)
        labels.append(box + (card,))
    for s in shapes.values():
        x, y, w, h = s["x"], s["y"], s["w"], s["h"]
        if s["kind"] == "ent":
            sc.rect(x, y, w, h)
            if s.get("assoc"):
                sc.diamond(x, y, w - 0.16, h - 0.12)
            sc.text(x, y, s["text"])
        elif s["kind"] == "rel":
            sc.diamond(x, y, w, h)
            sc.text(x, y, s["text"])
        else:
            sc.ellipse(x, y, w, h)
            sc.text(x, y, s["text"], underline=s.get("key", False))
    # 检查：图形重叠、连线穿过别的图形、连线交叉、基数压线
    ids = list(shapes)
    for i, a in enumerate(ids):
        for b in ids[i + 1:]:
            A, B = shapes[a], shapes[b]
            if abs(A["x"] - B["x"]) < (A["w"] + B["w"]) / 2 + 0.08 and abs(A["y"] - B["y"]) < (A["h"] + B["h"]) / 2 + 0.06:
                warns.append(f"图形挨得太近：{A['text']} / {B['text']}")
    for p, q, a, b in segs:
        for k, s in shapes.items():
            if k in (a, b):
                continue
            if _seg_rect(p, q, s["x"], s["y"], s["w"] * 0.9, s["h"] * 0.8):
                warns.append(f"连线 {shapes[a]['text']}—{shapes[b]['text']} 穿过 {s['text']}")
        for l in labels:
            if _seg_rect(p, q, (l[0] + l[2]) / 2, (l[1] + l[3]) / 2, l[2] - l[0] + 0.04, l[3] - l[1]):
                warns.append(f"基数 {l[4]} 压到连线 {shapes[a]['text']}—{shapes[b]['text']}")
    for i, (p1, q1, a1, b1) in enumerate(segs):
        for p2, q2, a2, b2 in segs[i + 1:]:
            if {a1, b1} & {a2, b2}:
                continue
            if _cross(p1, q1, p2, q2):
                warns.append(f"连线交叉：{shapes[a1]['text']}—{shapes[b1]['text']} × {shapes[a2]['text']}—{shapes[b2]['text']}")
    for w_ in warns:
        print(f"  ! {path.name}: {w_}")
    return sc.render(path)
