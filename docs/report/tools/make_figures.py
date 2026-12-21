"""按《24级软件工程期末大作业模板》的图例样式生成报告插图（类图仍由 build_word.py 从 Mermaid 渲染）。

用法（仓库根目录）：
    D:\\Miniconda3\\envs\\test\\python.exe -I -X utf8 docs/report/tools/make_figures.py          # 全部
    D:\\Miniconda3\\envs\\test\\python.exe -I -X utf8 docs/report/tools/make_figures.py 7-1 7-6  # 指定图号

产物：docs/report/images/figs/fig-<图号>.png（4-2～4-7 是 figs_charts.py 按实验结果重画的统计图）；拆成两部分的图另有 fig-<图号>-2.png（图题加“（续）”）。
图按最终版面尺寸出图（300 dpi），Word 里不缩放，图中文字为五号宋体 / Times New Roman。
"""

from __future__ import annotations

import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))

import figs_ch1  # noqa: E402
import figs_ch3  # noqa: E402
import figs_ch4  # noqa: E402
import figs_ch5  # noqa: E402
import figs_ch6  # noqa: E402
import figs_ch7  # noqa: E402
import figs_ch8  # noqa: E402
import figs_charts  # noqa: E402

OUT = TOOLS.parent / "images" / "figs"
ALL: dict = {}
for mod in (figs_ch1, figs_ch3, figs_ch4, figs_ch5, figs_ch6, figs_ch7, figs_ch8, figs_charts):
    ALL.update(mod.FIGS)


def main() -> None:
    wanted = sys.argv[1:] or list(ALL)
    OUT.mkdir(parents=True, exist_ok=True)
    bad = [w for w in wanted if w not in ALL]
    if bad:
        raise SystemExit(f"没有这些图：{bad}")
    failed = []
    for num in wanted:
        for old in [OUT / f"fig-{num}.png", *OUT.glob(f"fig-{num}-*.png")]:  # 删掉上次多出来的续图
            old.unlink(missing_ok=True)
        try:
            sizes = ALL[num](OUT / f"fig-{num}.png")
        except ValueError as e:  # 超出版心等版式错误：报出来，接着画别的图
            failed.append(num)
            print(f"图 {num}：失败：{e}")
            continue
        if isinstance(sizes, tuple):
            sizes = [sizes]
        dims = "，".join(f"{w:.1f}×{h:.1f} cm" for w, h in sizes)
        print(f"图 {num}：{len(sizes)} 张，{dims}")
    if failed:
        raise SystemExit(f"{len(failed)} 张图失败：{failed}")


if __name__ == "__main__":
    main()
