"""传统视觉盲道偏离检测（FR-H07 兜底算法，规划 §6.4.2）的 Python 原型。

先在实拍视频上标定参数、做事件级测试，再按同样的步骤移植到鸿蒙端 ``vision/TactileCv.ets``。
为了让两边结果一致，这里只用移植起来简单的操作：HSV 阈值、3×3 开闭运算、4 邻域连通域、最小二乘直线拟合。

每帧的步骤：
1. 按宽 120 像素等比缩小（竖屏 1080×1920 → 120×213），BGR → HSV（OpenCV 的 8 位尺度：H 0–180，S、V 0–255）；
2. 黄色阈值：H 在 [h_min, h_max]，S ≥ s_min，V ≥ v_min；
3. 3×3 开运算去噪点、闭运算补缝；
4. 只看画面下 2/3，在形状合格（够高、不太宽）的连通域里取最大的，面积不到下 2/3 的 3% 判为“丢失”；
5. 对连通域像素拟合 x = a·y + b，算画面底部的横向偏移（归一化到 -1..1，正数表示盲道在右边）和走向角；
6. 偏移超过 offset_threshold：盲道在右边 → 用户偏左（LEFT）；盲道在左边 → 用户偏右（RIGHT）；否则居中（CENTER）。

时间上的平滑在 ``DriftSmoother``：偏离连续 5 帧（1 秒）才算数，丢失要连续 3 秒；提示之间至少隔 3 秒。
"""

from __future__ import annotations

import math
from dataclasses import dataclass

import cv2
import numpy as np

CENTER = "CENTER"
LEFT = "LEFT"
RIGHT = "RIGHT"
LOST = "LOST"


@dataclass(frozen=True)
class Params:
    """算法参数。

    默认值是在 N01（夜间）上扫描标定的结果：固定 HSV 阈值放宽到 S ≥ 40、V ≥ 60，再加形状约束——
    连通域外接框的高度至少占下 2/3 的 40%、宽度不超过画面的 60%（路灯照黄的整片地面会连成很宽的一块，
    这时判为丢失，宁可不提示也不乱提示）。规划 §6.4.2 原来的参数见 ``PLAN_PARAMS``。

    mode = "adaptive" 是试过但没有采用的变体：在色相范围内再要求“黄度”高出画面下 2/3 的中位数 yb_delta 以上。
    夜里盲道只比路面黄 0.07 左右，阈值稍高就整段丢失，结果见 ml/tactile/README.md。鸿蒙端只移植 fixed。
    """

    mode: str = "fixed"
    width: int = 120
    h_min: int = 15
    h_max: int = 35
    s_min: int = 40
    v_min: int = 60
    yb_min: float = 0.3
    yb_delta: float = 0.25
    min_height_ratio: float = 0.4
    max_width_ratio: float = 0.6
    roi_top: float = 1 / 3
    min_area_ratio: float = 0.03
    offset_threshold: float = 0.4


PLAN_PARAMS = Params(s_min=80, v_min=80, min_height_ratio=0.0, max_width_ratio=1.0, offset_threshold=0.3)
"""规划 §6.4.2 原文的参数（白天鲜黄盲道的经验值），作为对照。"""


@dataclass(frozen=True)
class Detection:
    state: str
    offset: float
    angle_deg: float
    area_ratio: float


def resize_to_width(frame_bgr: np.ndarray, width: int) -> np.ndarray:
    h, w = frame_bgr.shape[:2]
    height = max(1, round(h * width / w))
    return cv2.resize(frame_bgr, (width, height), interpolation=cv2.INTER_AREA)


def yellowness(small_bgr: np.ndarray) -> np.ndarray:
    """黄度 ((R+G)/2 − B) / 平均亮度：灰色约 0，鲜黄约 0.9，和亮度无关。"""
    b = small_bgr[:, :, 0].astype(np.float32)
    g = small_bgr[:, :, 1].astype(np.float32)
    r = small_bgr[:, :, 2].astype(np.float32)
    mean = (r + g + b) / 3
    return ((r + g) / 2 - b) / np.maximum(mean, 1.0)


def yellow_mask(small_bgr: np.ndarray, p: Params) -> np.ndarray:
    hsv = cv2.cvtColor(small_bgr, cv2.COLOR_BGR2HSV)
    h, s, v = hsv[:, :, 0], hsv[:, :, 1], hsv[:, :, 2]
    mask = (h >= p.h_min) & (h <= p.h_max) & (s >= p.s_min) & (v >= p.v_min)
    if p.mode == "adaptive":
        yb = yellowness(small_bgr)
        top = int(small_bgr.shape[0] * p.roi_top)
        threshold = max(p.yb_min, float(np.median(yb[top:, :])) + p.yb_delta)
        mask &= yb >= threshold
    return mask.astype(np.uint8)


def open_close(mask: np.ndarray) -> np.ndarray:
    kernel = np.ones((3, 3), np.uint8)
    opened = cv2.morphologyEx(mask, cv2.MORPH_OPEN, kernel)
    return cv2.morphologyEx(opened, cv2.MORPH_CLOSE, kernel)


def largest_component(roi_mask: np.ndarray, p: Params = Params()) -> np.ndarray:
    """返回满足形状约束的最大 4 邻域连通域：外接框高度不少于 min_height_ratio、宽度不超过 max_width_ratio。
    没有符合的连通域时返回全 0。"""
    n, labels, stats, _ = cv2.connectedComponentsWithStats(roi_mask, connectivity=4)
    rows, cols = roi_mask.shape
    best, best_area = 0, 0
    for i in range(1, n):
        w, h, area = stats[i, cv2.CC_STAT_WIDTH], stats[i, cv2.CC_STAT_HEIGHT], stats[i, cv2.CC_STAT_AREA]
        if h < p.min_height_ratio * rows or w > p.max_width_ratio * cols:
            continue
        if area > best_area:
            best, best_area = i, area
    if best == 0:
        return np.zeros_like(roi_mask)
    return (labels == best).astype(np.uint8)


def detect(frame_bgr: np.ndarray, p: Params = Params()) -> Detection:
    small = resize_to_width(frame_bgr, p.width)
    return detect_small(small, p)


def detect_small(small_bgr: np.ndarray, p: Params = Params()) -> Detection:
    return detect_from_mask(open_close(yellow_mask(small_bgr, p)), p)


def detect_from_mask(mask: np.ndarray, p: Params = Params()) -> Detection:
    """从盲道掩膜（1 是盲道，竖屏、上远下近）判定偏离。颜色阈值和分割模型共用这一步（鸿蒙端 detectFromMask 同此），
    两条路线的形状约束、偏移阈值和时间平滑完全一样，对比时只差在掩膜质量上。"""
    height, width = mask.shape[:2]
    top = int(height * p.roi_top)
    roi = mask[top:, :]
    comp = largest_component(roi, p)
    area = int(comp.sum())
    area_ratio = area / roi.size
    if area_ratio < p.min_area_ratio:
        return Detection(LOST, 0.0, 0.0, area_ratio)
    ys, xs = np.nonzero(comp)
    ys = ys + top
    a, b = fit_line(ys.astype(np.float64), xs.astype(np.float64))
    x_bottom = a * (height - 1) + b
    half = width / 2
    offset = float(np.clip((x_bottom - half) / half, -1.5, 1.5))
    angle = math.degrees(math.atan(-a))
    if offset > p.offset_threshold:
        state = LEFT
    elif offset < -p.offset_threshold:
        state = RIGHT
    else:
        state = CENTER
    return Detection(state, offset, angle, area_ratio)


def fit_line(ys: np.ndarray, xs: np.ndarray) -> tuple[float, float]:
    """最小二乘拟合 x = a·y + b；所有点在同一行时返回竖直线 a = 0。"""
    n = len(ys)
    my = ys.mean()
    mx = xs.mean()
    syy = float(((ys - my) ** 2).sum())
    if n < 2 or syy == 0:
        return 0.0, float(mx)
    a = float(((ys - my) * (xs - mx)).sum() / syy)
    return a, float(mx - a * my)


@dataclass
class Prompt:
    t: float
    state: str


class DriftSmoother:
    """时间上的平滑：

    - 偏左、偏右、居中连续 ``confirm`` 帧才切换（5 帧/秒时 1 秒）；丢失要连续 ``lost_confirm`` 帧（3 秒），
      避免盲道被行人、落叶挡住一下就报丢失；
    - 切到 LEFT、RIGHT 时提示，一直偏着时每 ``repeat_s`` 秒再提示一次；
    - 切到 LOST 时提示一次，两次丢失提示至少隔 ``lost_gap_s`` 秒；
    - 任意两次提示至少隔 ``cooldown_s`` 秒，冷却中切换的状态等冷却结束再提示；
    - 回到居中不提示（界面和振动另行处理）。
    """

    def __init__(
        self,
        confirm: int = 5,
        lost_confirm: int = 15,
        cooldown_s: float = 3.0,
        repeat_s: float = 6.0,
        lost_gap_s: float = 10.0,
    ):
        self.confirm = confirm
        self.lost_confirm = lost_confirm
        self.cooldown_s = cooldown_s
        self.repeat_s = repeat_s
        self.lost_gap_s = lost_gap_s
        self.state = CENTER
        self.candidate = CENTER
        self.count = 0
        self.pending = False
        self.last_prompt_t = -math.inf
        self.last_lost_t = -math.inf

    def update(self, t: float, observed: str) -> Prompt | None:
        if observed == self.candidate:
            self.count += 1
        else:
            self.candidate = observed
            self.count = 1
        needed = self.lost_confirm if observed == LOST else self.confirm
        if self.count >= needed and observed != self.state:
            self.state = observed
            self.pending = observed in (LEFT, RIGHT) or (observed == LOST and t - self.last_lost_t >= self.lost_gap_s)
        drifting = self.state in (LEFT, RIGHT)
        due = self.pending or (drifting and t - self.last_prompt_t >= self.repeat_s)
        if not due or t - self.last_prompt_t < self.cooldown_s:
            return None
        self.pending = False
        self.last_prompt_t = t
        if self.state == LOST:
            self.last_lost_t = t
        return Prompt(t, self.state)
