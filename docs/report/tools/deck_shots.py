"""答辩 PPT（make_deck.py）用的截图：从演示视频的录屏帧里取，裁剪后存成 JPEG，放在 docs/report/defense/shots/。

录屏在不入库的 build/demo-video/takes/（见 docs/report/video/README.md），所以截图本身入库，PPT 可以直接重建。
只在要换截图时运行一次（仓库根目录）：

    D:\\Miniconda3\\envs\\test\\python.exe -I -X utf8 docs/report/tools/deck_shots.py
"""

from __future__ import annotations

import subprocess
from pathlib import Path

from PIL import Image

REPO = Path(__file__).resolve().parents[3]
TAKES = REPO / "build" / "demo-video" / "takes"
OUT = REPO / "docs" / "report" / "defense" / "shots"

# 文件名：(来源, 裁剪框 (左, 上, 右, 下) 或 None, 输出宽度)
FRAMES = {
    "h5-home.jpg": ("t2-h5/frames/000001.jpg", None, 780),  # 公众首页：随手拍、附近障碍
    "route-vi.jpg": ("t4-route/frames/001022.jpg", None, 780),  # 视障画像：507 米，推荐 B 口
    "route-wc.jpg": ("t4-route/frames/001560.jpg", None, 780),  # 手动轮椅画像：305 米，推荐 C 口
    "web-map.jpg": ("t3-detail/frames/000057.jpg", None, 1600),  # 障碍事件地图：可信度 92%，独立上报 3 人
    "web-review.jpg": ("t3-review/frames/000076.jpg", (330, 0, 2160, 1215), 1500),  # 复核工作台（去掉左侧菜单）
    "web-flow.jpg": ("t7-verify/frames/000415.jpg", (330, 85, 1100, 1180), 770),  # 工单流转记录：建单到验收办结
}
# 鸿蒙模拟器录屏（mp4，716×1544）：文件名：(录屏, 秒)
VIDEO = {
    "hm-home.jpg": ("t6-home.mp4", 5),
    "hm-travel.jpg": ("t6-travel.mp4", 36),  # 危险：前方施工围挡或临时封闭，26 米，请停下
    "hm-help.jpg": ("t6-help.mp4", 12),  # 志愿者小周已接单，距离约 251 米（两行距离一致的一帧）
    "hm-tactile.jpg": ("t6-tactile.mp4", 36),  # 偏右了（盲道在左边）
}


def save(im: Image.Image, name: str, width: int) -> None:
    if im.width > width:
        im = im.resize((width, round(im.height * width / im.width)), Image.LANCZOS)
    im.convert("RGB").save(OUT / name, quality=90, optimize=True, progressive=True)
    print(name, im.size)


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    for name, (src, box, width) in FRAMES.items():
        im = Image.open(TAKES / src)
        save(im.crop(box) if box else im, name, width)
    for name, (src, sec) in VIDEO.items():
        tmp = OUT / (name + ".png")
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-ss", str(sec), "-i", str(TAKES / src), "-frames:v", "1", str(tmp)],
                       check=True)
        save(Image.open(tmp), name, 716)
        tmp.unlink()


if __name__ == "__main__":
    main()
