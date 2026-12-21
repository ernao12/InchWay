"""答辩 PPT 的手绘素材：封面插画（盲道砖和盲杖）、场景小图、页眉手绘线、批注（圈、箭头、下划线、荧光笔）、
手绘线框图（方框和箭头，文字由 PPT 里的文本框叠上去）。

make_deck.py 按每个素材在页面上的实际尺寸调用这里的函数，在 300 dpi 下画成透明底 PNG，所以全片的笔触粗细一致。
随机抖动按素材名取种子，同一个素材每次画出来都一样，加新素材不会改变旧的。
"""

from __future__ import annotations

import zlib
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
import numpy as np  # noqa: E402
from matplotlib.patches import Polygon  # noqa: E402
from scipy.ndimage import gaussian_filter1d  # noqa: E402

INK = "#1E1E1E"
RULE = "#B9B2A3"
YELLOW = "#F2B705"
DPI = 300
PEN = 6.0  # 标准墨线粗细（300 dpi 下的像素，约 1.4 磅）
rng = np.random.default_rng(0)


# ---------------------------------------------------------------- 画布和笔触


def canvas(name: str, w_in: float, h_in: float):
    global rng
    rng = np.random.default_rng(zlib.crc32(name.encode("utf-8")))
    fig = plt.figure(figsize=(w_in, h_in), dpi=DPI)
    ax = fig.add_axes([0, 0, 1, 1])
    w, h = w_in * DPI, h_in * DPI
    ax.set_xlim(0, w)
    ax.set_ylim(h, 0)
    ax.axis("off")
    fig.patch.set_alpha(0)
    return fig, ax, w, h


def save(fig, path: Path) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(path, dpi=DPI, transparent=True)
    plt.close(fig)
    return path


def resample(pts, step=2.0):
    pts = np.asarray(pts, float)
    seg = np.hypot(*np.diff(pts, axis=0).T)
    d = np.r_[0, np.cumsum(seg)]
    n = max(int(d[-1] / step), 4)
    s = np.linspace(0, d[-1], n)
    return np.c_[np.interp(s, d, pts[:, 0]), np.interp(s, d, pts[:, 1])]


def wobble(pts, amp, smooth):
    p = resample(pts)
    noise = gaussian_filter1d(rng.normal(0, 1, (len(p), 2)), smooth, axis=0, mode="nearest")
    noise /= np.abs(noise).max() + 1e-9
    return p + noise * amp


def brush(ax, pts, width=PEN, color=INK, alpha=1.0, amp=1.4, smooth=22, taper=0.18, z=3):
    """一笔：路径轻微抖动，两头收笔变细，中间粗细略有起伏。"""
    p = wobble(pts, amp, smooth)
    d = np.gradient(p, axis=0)
    nrm = np.c_[-d[:, 1], d[:, 0]]
    nrm /= np.linalg.norm(nrm, axis=1, keepdims=True) + 1e-9
    t = np.linspace(0, 1, len(p))
    prof = np.clip(np.minimum(t / taper, (1 - t) / taper), 0, 1) ** 0.55
    wv = width * (0.35 + 0.65 * prof) * (1 + 0.10 * gaussian_filter1d(rng.normal(0, 1, len(p)), 12))
    poly = np.r_[p + nrm * wv[:, None] / 2, (p - nrm * wv[:, None] / 2)[::-1]]
    ax.add_patch(Polygon(poly, closed=True, fc=color, ec="none", alpha=alpha, zorder=z))


def bowed(p1, p2, bow=0.02, n=30):
    """两点之间略带弧度的路径。"""
    p1, p2 = np.asarray(p1, float), np.asarray(p2, float)
    m = (p1 + p2) / 2
    nv = np.array([-(p2 - p1)[1], (p2 - p1)[0]])
    m = m + nv * bow * rng.uniform(-1, 1)
    t = np.linspace(0, 1, n)[:, None]
    return (1 - t) ** 2 * p1 + 2 * (1 - t) * t * m + t ** 2 * p2


def quad(p0, p1, p2, n=60):
    t = np.linspace(0, 1, n)[:, None]
    p0, p1, p2 = (np.asarray(p, float) for p in (p0, p1, p2))
    return (1 - t) ** 2 * p0 + 2 * (1 - t) * t * p1 + t ** 2 * p2


def ellipse_path(cx, cy, rx, ry, start=None, over=0.35, jitter=0.03):
    a0 = rng.uniform(0, 2 * np.pi) if start is None else start
    a = np.linspace(a0, a0 + 2 * np.pi + over, 220)
    k = 1 + jitter * gaussian_filter1d(rng.normal(0, 1, len(a)), 25)
    spiral = np.linspace(0, 0.06, len(a))  # 收尾时稍微错开，像一笔圈过去
    return np.c_[cx + rx * (k + spiral) * np.cos(a), cy + ry * (k + spiral) * np.sin(a)]


def wash(ax, poly, color=YELLOW, alpha=0.9, off=(0, 0), amp=2.5, z=1):
    """色块：边缘不规则，稍微错开线稿，像手工上色。"""
    p = np.asarray(poly, float)
    p = np.vstack([p, p[:1]])
    p = wobble(p, amp, 8) + np.asarray(off)
    ax.add_patch(Polygon(p, closed=True, fc=color, ec="none", alpha=alpha, zorder=z))


def head(ax, path, size=40, width=PEN, color=INK):
    """箭头：在路径末端画两笔。"""
    path = np.asarray(path, float)
    d = path[-1] - path[-6]
    d /= np.linalg.norm(d)
    for ang in (2.55, -2.55):
        rot = np.array([[np.cos(ang), -np.sin(ang)], [np.sin(ang), np.cos(ang)]])
        brush(ax, [path[-1], path[-1] + rot @ d * size], width, color=color, amp=0.6, taper=0.2)


def sketch_box(ax, x, y, w, h, width=PEN, over=7, color=INK):
    """手绘方框：四条边分开画，角上略微出头。"""
    c = [(x, y), (x + w, y), (x + w, y + h), (x, y + h)]
    for i in range(4):
        a, b = np.array(c[i], float), np.array(c[(i + 1) % 4], float)
        u = (b - a) / np.linalg.norm(b - a)
        a2 = a - u * rng.uniform(0, over) + rng.normal(0, 1.2, 2)
        b2 = b + u * rng.uniform(1, over) + rng.normal(0, 1.2, 2)
        brush(ax, bowed(a2, b2, 0.006), width, color=color, amp=1.0, smooth=30, taper=0.06)


# ---------------------------------------------------------------- 封面插画：透视的盲道砖，盲杖点在提示砖上


def cover(path: Path) -> Path:
    """画布 5.4×5.6 英寸：近处砖边在 5.27 英寸处，最右的内容在 4.83 英寸处。"""
    fig, ax, _, _ = canvas("cover", 5.4, 5.6)
    vp = np.array([1480.0, 150.0])
    near_y, xl, xr = 1610.0, 150.0, 1090.0

    def at(u, z):  # u：横向 0–1；z：远近（1 最近）
        y = vp[1] + (near_y - vp[1]) / z
        x_l = vp[0] + (xl - vp[0]) / z
        x_r = vp[0] + (xr - vp[0]) / z
        return np.array([x_l + u * (x_r - x_l), y])

    zs = [1.0]
    for _ in range(7):
        zs.append(zs[-1] * 1.42)
    for k in range(len(zs) - 1):
        z0, z1 = zs[k], zs[k + 1]
        for c in range(2):
            g = 0.035
            u0, u1 = c / 2 + g / 2, (c + 1) / 2 - g / 2
            zz0, zz1 = z0 * (1 + g * 0.6), z1 / (1 + g * 0.6)
            q = [at(u0, zz0), at(u1, zz0), at(u1, zz1), at(u0, zz1)]
            fill = (0.88, 0.6, 0.28, 0.12)[k] if k < 4 else 0  # 黄色只落在近处几块，越远越淡
            if fill:
                wash(ax, q, alpha=fill, off=(rng.uniform(-6, 6), rng.uniform(-4, 4)))
            lw = 4.2 * (1 / zz0) ** 0.5 + 1.0
            for a, b in zip(q, q[1:] + q[:1]):
                brush(ax, bowed(a, b, 0.01), lw, alpha=0.9)
            if k < 2:  # 提示砖：圆点
                for i in range(3):
                    for j in range(3):
                        u = u0 + (u1 - u0) * (0.2 + 0.3 * j)
                        zc = zz0 + (zz1 - zz0) * (0.2 + 0.3 * i)
                        cx, cy = at(u, zc)
                        r = 46 / zc
                        brush(ax, ellipse_path(cx, cy, r, r * 0.42, over=0.25, jitter=0.02), lw * 0.75, alpha=0.9)
            else:  # 行进砖：顺着行进方向的条
                for j in range(3):
                    u = u0 + (u1 - u0) * (0.22 + 0.28 * j)
                    pa, pb = at(u, zz0 + (zz1 - zz0) * 0.15), at(u, zz0 + (zz1 - zz0) * 0.85)
                    brush(ax, bowed(pa, pb, 0.01), lw * 1.6, alpha=0.9)
    # 盲杖：直杆，顶端是握把，杖尖点在第一排提示砖上，地面上两圈波纹
    tip = at(0.33, 1.28)
    top = np.array([330.0, 250.0])
    brush(ax, bowed(top, tip, 0.004), 9, amp=1.0, taper=0.03)
    brush(ax, [top, top + (tip - top) * 0.15], 22, amp=0.6, taper=0.08)
    for i, rx in enumerate((95, 165)):
        a = np.linspace(np.pi * 0.05, np.pi * 0.95, 60)  # 只画靠近观者的半圈，透视压扁
        brush(ax, np.c_[tip[0] + rx * np.cos(a), tip[1] + rx * 0.36 * np.sin(a)], 4.5 - 1.2 * i,
              alpha=0.85 - 0.25 * i, taper=0.25)
    return save(fig, path)


# ---------------------------------------------------------------- 场景小图（第 2 页）


def scene_stairs(path: Path, w_in=2.4, h_in=1.6) -> Path:
    """出入口只有楼梯：台阶往上，旁边的直梯门上打了叉。"""
    fig, ax, w, h = canvas("scene-stairs", w_in, h_in)
    base, x0, step_w, step_h, n = h * 0.9, w * 0.06, w * 0.085, h * 0.11, 6
    pts = [(x0, base)]
    for i in range(n):
        x, y = x0 + i * step_w, base - i * step_h
        pts += [(x + step_w, y), (x + step_w, y - step_h)]
    pts.append((x0 + n * step_w + step_w * 0.9, base - n * step_h))
    brush(ax, resample(pts, 3), PEN, amp=1.0, smooth=6, taper=0.04)
    brush(ax, bowed((x0 - w * 0.03, base), (w * 0.97, base), 0.004), PEN * 0.8, taper=0.04)
    rail = [(x0 + step_w * 0.5, base - h * 0.28), (x0 + (n - 0.2) * step_w, base - n * step_h - h * 0.28)]
    brush(ax, bowed(*rail, 0.01), PEN * 0.8, taper=0.06)
    for k in (0.25, 0.75):  # 扶手立柱
        p = np.array(rail[0]) + (np.array(rail[1]) - np.array(rail[0])) * k
        stairs_y = base - (int((p[0] - x0) / step_w) + 1) * step_h
        brush(ax, [p, (p[0], stairs_y)], PEN * 0.7, taper=0.1)
    # 直梯：门框、中缝、上下箭头，门上一个叉
    ex, ey, ew, eh = w * 0.7, base - h * 0.56, w * 0.24, h * 0.56
    wash(ax, [(ex, ey), (ex + ew, ey), (ex + ew, base), (ex, base)], alpha=0.35, off=(4, 3))
    sketch_box(ax, ex, ey, ew, eh, PEN * 0.9, over=4)
    brush(ax, [(ex + ew / 2, ey + eh * 0.28), (ex + ew / 2, base)], PEN * 0.7, taper=0.08)
    for s, yy in ((-1, ey - h * 0.07), (1, ey - h * 0.15)):
        cx = ex + ew / 2 + s * ew * 0.14
        tri = [(cx - 14, yy + 9 * s), (cx + 14, yy + 9 * s), (cx, yy - 9 * s), (cx - 14, yy + 9 * s)]
        brush(ax, resample(tri, 2), PEN * 0.6, amp=0.4, smooth=4, taper=0.05)
    cx, cy, r = ex + ew / 2, ey + eh * 0.62, ew * 0.3
    for a, b in (((cx - r, cy - r), (cx + r, cy + r)), ((cx + r, cy - r), (cx - r, cy + r))):
        brush(ax, bowed(a, b, 0.02), PEN * 1.2, taper=0.12)
    return save(fig, path)


def rounded_rect(x, y, w, h, r, n=8):
    pts = []
    for (cx, cy, a0) in ((x + w - r, y + r, -np.pi / 2), (x + w - r, y + h - r, 0),
                         (x + r, y + h - r, np.pi / 2), (x + r, y + r, np.pi)):
        a = np.linspace(a0, a0 + np.pi / 2, n)
        pts += list(zip(cx + r * np.cos(a), cy + r * np.sin(a)))
    return pts


def scene_car(path: Path, w_in=2.4, h_in=1.6) -> Path:
    """盲道被车占着：俯视的一段盲道，一辆车斜停在上面。"""
    fig, ax, w, h = canvas("scene-car", w_in, h_in)
    bx, bw, by, bh, n = w * 0.04, w * 0.92, h * 0.33, h * 0.34, 6  # 盲道横贯画面
    tw = bw / n
    for i in range(n):
        x = bx + i * tw
        q = [(x + 5, by), (x + tw - 5, by), (x + tw - 5, by + bh), (x + 5, by + bh)]
        wash(ax, q, alpha=0.8 if 1 <= i <= 4 else 0.45, off=(rng.uniform(-4, 4), rng.uniform(-3, 3)))
        sketch_box(ax, x + 5, by, tw - 10, bh, PEN * 0.7, over=3)
        for j in range(3):  # 行进砖的条
            yy = by + bh * (0.25 + 0.25 * j)
            brush(ax, bowed((x + tw * 0.24, yy), (x + tw * 0.76, yy), 0.01), PEN * 1.1, taper=0.15, z=2)
    # 车（俯视）：车身、车厢、两侧后视镜、四个轮子；整体转一个小角度，像随手停的
    cl, cw = w * 0.5, h * 0.42
    ang = np.deg2rad(-7)
    rot = np.array([[np.cos(ang), -np.sin(ang)], [np.sin(ang), np.cos(ang)]])
    c0 = np.array([w * 0.5, h * 0.5])

    def place(pts):
        p = np.asarray(pts, float) - [cl / 2, cw / 2]
        return p @ rot.T + c0

    for wx in (0.2, 0.78):  # 轮子：车身两侧露出一点
        for wy in (-0.06, 0.94):
            q = place([(cl * wx - 26, cw * wy), (cl * wx + 26, cw * wy), (cl * wx + 26, cw * wy + cw * 0.12),
                       (cl * wx - 26, cw * wy + cw * 0.12)])
            wash(ax, q, color=INK, alpha=0.9, amp=1.0, z=4)
    body = place(rounded_rect(0, 0, cl, cw, 58))
    wash(ax, body, color="#FAF8F3", alpha=1.0, amp=0.8, z=5)  # 车身盖住下面的盲道
    brush(ax, resample(np.vstack([body, body[:1]]), 3), PEN, amp=1.0, smooth=10, taper=0.03, z=6)
    cab = place(rounded_rect(cl * 0.3, cw * 0.14, cl * 0.42, cw * 0.72, 34))
    brush(ax, resample(np.vstack([cab, cab[:1]]), 3), PEN * 0.8, amp=0.8, smooth=8, taper=0.03, z=7)
    for a, b in (((0.3, 0.14), (0.2, 0.08)), ((0.3, 0.86), (0.2, 0.92)),  # 前挡风玻璃两侧的线
                 ((0.72, 0.14), (0.8, 0.1)), ((0.72, 0.86), (0.8, 0.9))):
        brush(ax, place([(cl * a[0], cw * a[1]), (cl * b[0], cw * b[1])]), PEN * 0.7, taper=0.1, z=7)
    for my in (-0.05, 1.05):  # 后视镜
        m = place([(cl * 0.28, cw * (0.1 if my < 0 else 0.9)), (cl * 0.25, cw * my)])
        brush(ax, m, PEN * 0.9, taper=0.1, z=7)
    return save(fig, path)


def scene_crossing(path: Path, w_in=2.4, h_in=1.6) -> Path:
    """过马路：透视的斑马线，路边一盏红绿灯。"""
    fig, ax, w, h = canvas("scene-crossing", w_in, h_in)
    near, far = h * 0.95, h * 0.38
    vx = w * 0.42
    for i in range(6):  # 斑马线：越远越窄
        z0, z1 = 1 + i * 0.55, 1 + i * 0.55 + 0.3
        y0, y1 = far + (near - far) / z0, far + (near - far) / z1
        half0, half1 = w * 0.34 / z0, w * 0.34 / z1
        q = [(vx - half0, y0), (vx + half0, y0), (vx + half1, y1), (vx - half1, y1)]
        brush(ax, resample(q + q[:1], 3), PEN * (1.0 / z0 ** 0.35), amp=0.8, smooth=8, taper=0.03)
    # 路缘
    brush(ax, bowed((w * 0.02, near - 2), (w * 0.98, near - 2), 0.003), PEN * 0.8, taper=0.04)
    # 红绿灯：灯杆、灯箱、三个灯，亮的一个上黄色
    px = w * 0.86
    brush(ax, bowed((px, near - 4), (px, h * 0.36), 0.004), PEN, taper=0.05)
    bx, by, bw, bh = px - w * 0.055, h * 0.04, w * 0.11, h * 0.34
    sketch_box(ax, bx, by, bw, bh, PEN * 0.9, over=4)
    for k in range(3):
        cy = by + bh * (0.2 + 0.3 * k)
        if k == 1:
            wash(ax, ellipse_path(px, cy, 17, 17, over=0, jitter=0.0)[:-1], alpha=0.9, amp=1.0)
        brush(ax, ellipse_path(px, cy, 17, 17, over=0.2, jitter=0.02), PEN * 0.65, amp=0.4)
    return save(fig, path)


# ---------------------------------------------------------------- 页眉手绘线、批注


def rule(path: Path, w_in: float, h_in: float = 0.14) -> Path:
    fig, ax, w, h = canvas("rule", w_in, h_in)
    brush(ax, bowed((8, h / 2), (w - 8, h / 2 + 3), 0.0015), 3.2, color=RULE, amp=1.5, smooth=60, taper=0.04)
    return save(fig, path)


def circle(path: Path, w_in: float, h_in: float, start=0.9) -> Path:
    """批注圈：画布中间的椭圆，半轴为画布宽高的 0.42 和 0.38。"""
    fig, ax, w, h = canvas(path.stem, w_in, h_in)
    brush(ax, ellipse_path(w / 2, h / 2, w * 0.42, h * 0.38, start=np.pi * start, over=0.5), PEN, amp=1.2, taper=0.12)
    return save(fig, path)


def arrow(path: Path, w_in: float, h_in: float, p0, p1, p2) -> Path:
    """二次曲线箭头：p0 起笔，p1 控制点，p2 箭头尖（都是画布宽高的比例）。"""
    fig, ax, w, h = canvas(path.stem, w_in, h_in)
    pts = quad(*((w * a, h * b) for a, b in (p0, p1, p2)))
    brush(ax, pts, PEN, amp=1.0, taper=0.12)
    head(ax, pts, 40)
    return save(fig, path)


def underline(path: Path, w_in: float, h_in: float = 0.1) -> Path:
    fig, ax, w, h = canvas(path.stem, w_in, h_in)
    brush(ax, bowed((w * 0.03, h * 0.62), (w * 0.97, h * 0.4), 0.03), 5.5, amp=0.8, smooth=16, taper=0.15)
    return save(fig, path)


def highlight(path: Path, w_in: float, h_in: float = 0.3) -> Path:
    """荧光笔：扁头马克笔划一笔，略微上扬，两头平。"""
    fig, ax, w, h = canvas(path.stem, w_in, h_in)
    brush(ax, bowed((h * 0.25, h * 0.56), (w - h * 0.2, h * 0.44), 0.01), h * 0.62, color=YELLOW, alpha=0.6,
          amp=1.2, smooth=30, taper=0.025)
    return save(fig, path)


# ---------------------------------------------------------------- 手绘线框图


def frame(path: Path, w_in: float, h_in: float, items: list[dict]) -> Path:
    """线框图：坐标都是相对画布左上角的英寸。

    items 里每一项是一种元素：
      {"box": (x, y, w, h), "wash": 透明度（可选）}  手绘方框，可选黄色底
      {"arrow": [(x, y), (x, y), (x, y)]}  二次曲线箭头（起点、控制点、终点）；两点时是直线
      {"line": [(x, y), ...]}  不带箭头的线
      {"dot": (x, y, d), "fill": 颜色}  实心圆点
      {"wash": (x, y, w, h), "alpha": 透明度}  只有黄色底
    """
    fig, ax, w, h = canvas(path.stem, w_in, h_in)
    px = lambda p: (p[0] * DPI, p[1] * DPI)  # noqa: E731
    for it in items:
        if "box" in it:
            x, y, bw, bh = (v * DPI for v in it["box"])
            if it.get("wash"):
                wash(ax, [(x, y), (x + bw, y), (x + bw, y + bh), (x, y + bh)], alpha=it["wash"], off=(6, 5))
            sketch_box(ax, x, y, bw, bh, it.get("width", PEN))
        elif "arrow" in it or "line" in it:
            pts = [px(p) for p in it.get("arrow", it.get("line"))]
            path_pts = quad(*pts) if len(pts) == 3 else bowed(pts[0], pts[1], 0.01) if len(pts) == 2 else resample(pts, 3)
            brush(ax, path_pts, it.get("width", PEN), amp=1.0, taper=0.08)
            if "arrow" in it:
                head(ax, path_pts, it.get("head", 34), it.get("width", PEN))
        elif "dot" in it:
            x, y, d = it["dot"]
            cx, cy, r = x * DPI, y * DPI, d * DPI / 2
            a = np.linspace(0, 2 * np.pi, 40)
            wash(ax, np.c_[cx + r * np.cos(a), cy + r * np.sin(a)], color=it.get("fill", INK), alpha=1.0, amp=0.8, z=4)
        elif "wash" in it:
            x, y, bw, bh = (v * DPI for v in it["wash"])
            wash(ax, [(x, y), (x + bw, y), (x + bw, y + bh), (x, y + bh)], alpha=it.get("alpha", 0.5), amp=2.0)
    return save(fig, path)
