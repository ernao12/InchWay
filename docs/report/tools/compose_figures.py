"""把截图拼成报告第 8 章用的图：手机长截图切成几屏并排，管理端截图原样或上下拼接。

原图由 screenshots.mjs（Web、H5）和 hm.mjs（鸿蒙模拟器）截到不入库的 build/report-demo/shots/，
本脚本按下面 FIGS 的配置裁剪、缩放、加小标题，写到 docs/report/images/ch8/。缺原图的图跳过。

在仓库根目录运行（需要 Pillow；字体用 Windows 自带的微软雅黑）：
    python -X utf8 docs/report/tools/compose_figures.py
"""

from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

REPO = Path(__file__).resolve().parents[3]
SHOTS = REPO / "build" / "report-demo" / "shots"
OUT = REPO / "docs" / "report" / "images" / "ch8"
FONT = "C:/Windows/Fonts/msyh.ttc"

PANEL_W = 560  # 每块手机截图缩放后的宽度（像素）
GAP = 48
MARGIN = 24
LABEL_H = 56
BORDER = (213, 217, 224)

# 名字 → 拼法。phones：(原图, (上, 下) 裁剪的纵向范围，None 表示整张, 小标题[, 要模糊的区域])；
# stack：上下拼；single：原样。
# 模糊区域按原图像素给 (左, 上, 右, 下)，用来盖住经纬度这类不该出现在报告里的内容
FIGS: dict[str, dict] = {
    "fig-web-map": {"single": "web-map"},
    "fig-web-event": {"single": "web-event"},
    "fig-web-review": {"single": "web-review"},
    "fig-web-orders": {"stack": [("web-orders", "(a) 工单列表"), ("web-order", "(b) 工单详情：流转记录和整改照片")]},
    "fig-web-dashboard": {"single": "web-dashboard"},
    "fig-web-volunteers": {"single": "web-volunteers"},
    "fig-web-network": {"single": "web-network"},
    "fig-h5-home": {
        "phones": [
            ("h5-index", (0, 1688), "(a) 首页"),
            ("h5-index", (1692, 3352), "(b) 附近障碍列表"),
            ("h5-event", (0, 1688), "(c) 障碍详情：它还在吗？"),
        ]
    },
    "fig-h5-report": {
        "phones": [
            ("h5-report", (0, 1688), "(a) 拍照和定位"),
            ("h5-report", (1720, 2766), "(b) 确认 AI 识别结果"),
        ]
    },
    "fig-h5-mine": {
        "phones": [
            ("h5-mine", (0, 1688), "(a) 我的上报"),
            ("h5-progress", (0, 1688), "(b) 上报进度（上半）"),
            ("h5-progress", (1600, 3182), "(c) 上报进度（下半）"),
        ]
    },
    "fig-h5-route": {
        "phones": [
            ("h5-route", (0, 2330), "(a) 视障画像的规划结果"),
            ("h5-route", (2330, 3946), "(b) 逐段说明和出入口推荐"),
            ("h5-route-wc", (1150, 3262), "(c) 手动轮椅画像：走不通的原因"),
        ]
    },
    "fig-h5-volunteer": {"phones": [("h5-volunteer", (0, 1200), "志愿者模式：收到附近的求助")]},
    # 鸿蒙端（模拟器截图 1320×2856）：去掉顶部 140 像素的状态栏；设置页顶部还有半截登录按钮，多裁一些
    "fig-hm-home": {
        "phones": [
            ("hm-index", (140, 2856), "(a) 首页"),
            ("hm-settings", (330, 2856), "(b) 设置：出行画像、播报与振动"),
        ]
    },
    "fig-hm-travel": {
        "phones": [
            ("hm-travel", (140, 2500), "出行模式：接近前方障碍时的提醒", [(225, 2040, 750, 2112)]),
        ]
    },
    "fig-hm-vision": {
        "phones": [
            ("hm-tactile", (140, 2650), "(a) 盲道引导：开始前选画面来源和识别方式"),
            ("hm-traffic", (140, 2650), "(b) 红绿灯辅助：只报灯色，不给通行建议"),
        ]
    },
    "fig-hm-help": {
        "phones": [
            ("hm-help", (140, 2400), "(a) 选择求助类型"),
            ("hm-help-matched", (140, 2400), "(b) 志愿者已接单"),
        ]
    },
}


def source(name: str) -> Path | None:
    for ext in (".png", ".jpeg", ".jpg"):
        p = SHOTS / f"{name}{ext}"
        if p.exists():
            return p
    return None


def font(size: int) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(FONT, size)


def label(draw: ImageDraw.ImageDraw, text: str, cx: int, top: int) -> None:
    f = font(24)
    w = draw.textlength(text, font=f)
    draw.text((cx - w / 2, top + 14), text, fill=(40, 44, 52), font=f)


def phones(spec: list[tuple]) -> Image.Image:
    panels = []
    for name, rng, text, *rest in spec:
        im = Image.open(source(name)).convert("RGB")
        for box in rest[0] if rest else []:
            im.paste(im.crop(box).filter(ImageFilter.GaussianBlur(16)), box[:2])
        if rng:
            im = im.crop((0, rng[0], im.width, min(rng[1], im.height)))
        scale = PANEL_W / im.width
        panels.append((im.resize((PANEL_W, round(im.height * scale)), Image.LANCZOS), text))
    height = max(p.height for p, _ in panels)
    width = MARGIN * 2 + PANEL_W * len(panels) + GAP * (len(panels) - 1)
    fig = Image.new("RGB", (width, MARGIN + height + LABEL_H + MARGIN // 2), "white")
    draw = ImageDraw.Draw(fig)
    for i, (p, text) in enumerate(panels):
        x = MARGIN + i * (PANEL_W + GAP)
        fig.paste(p, (x, MARGIN))
        draw.rectangle([x - 1, MARGIN - 1, x + p.width, MARGIN + p.height], outline=BORDER, width=2)
        label(draw, text, x + PANEL_W // 2, MARGIN + height)
    return fig


def stack(spec: list[tuple[str, str]]) -> Image.Image:
    ims = [(Image.open(source(n)).convert("RGB"), t) for n, t in spec]
    width = max(im.width for im, _ in ims)
    fig = Image.new("RGB", (width, sum(im.height + LABEL_H for im, _ in ims)), "white")
    draw = ImageDraw.Draw(fig)
    y = 0
    for im, text in ims:
        fig.paste(im, (0, y))
        draw.rectangle([0, y, im.width - 1, y + im.height - 1], outline=BORDER, width=2)
        label(draw, text, width // 2, y + im.height - 6)
        y += im.height + LABEL_H
    return fig


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    for name, spec in FIGS.items():
        kind, parts = next(iter(spec.items()))
        needed = [parts] if kind == "single" else [p[0] for p in parts]
        missing = [n for n in needed if source(n) is None]
        if missing:
            print(f"跳过 {name}：缺原图 {', '.join(missing)}")
            continue
        if kind == "single":
            fig = Image.open(source(parts)).convert("RGB")
        elif kind == "stack":
            fig = stack(parts)
        else:
            fig = phones(parts)
        path = OUT / f"{name}.png"
        # 界面截图大多是平涂色，256 色调色板看不出差别，文件小到四分之一左右
        fig.quantize(colors=256, method=Image.Quantize.FASTOCTREE, dither=Image.Dither.NONE).save(path, optimize=True)
        print(f"{path.relative_to(REPO)}  {fig.width}×{fig.height}  {path.stat().st_size // 1024} KB")


if __name__ == "__main__":
    main()
