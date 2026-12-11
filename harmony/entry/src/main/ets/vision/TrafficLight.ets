// 红绿灯辅助的灯色判断和播报状态机（FR-H08，规划 §6.4.3）。纯逻辑，单测覆盖。
// 检测模型给出信号灯的框，这里判断框里亮的是红还是绿，再在 1 秒窗口内投票，只在灯色变化时播报。
// 安全规则（SRS SAF-01）：永远不说“可以通行”；判断不了（黄灯、闪烁、置信不够、1 秒内不一致）不播报；
// 播报过灯色后，2 秒内没有再确认到同一颜色（看不到灯、变黄、闪烁都算）就播报一次“看不清信号灯了”，
// 免得用户以为上一次的灯色还有效（比需求多做一步：需求只要求“看不到信号灯”时提示）。
import { Box, boxToFrame, decodeBoxes, headOutput, HeadOutput, Letterbox, ModelOutput, nms } from './ModelIO';
import { rgbToHsv, RgbaFrame } from './TactileCv';

/** COCO 的“交通信号灯”类别号；COCO 预训练模型（80 类）只看这一类。 */
export const COCO_TRAFFIC_LIGHT: number = 9;
export const LIGHT_CONF: number = 0.35;
export const LIGHT_IOU: number = 0.5;

/**
 * 从检测模型的输出里选出信号灯框（原图像素坐标）：80 类的 COCO 模型只看交通信号灯，自己训练的少类别模型看所有类别；
 * 有多个时取面积最大的（通常离得最近），没有时返回 null。
 * 局限：COCO 的交通信号灯包括机动车信号灯，行人信号灯小，容易认错或认不出（规划 §6.4.3），结果报告时如实写明。
 */
export function pickLight(outs: ModelOutput[], box: Letterbox): Box | null {
  const det: ModelOutput | undefined = outs.find((o: ModelOutput) => o.shape.length === 3);
  if (det === undefined) {
    return null;
  }
  const head: HeadOutput = headOutput(det);
  const nc: number = head.channels - 4;
  if (nc < 1) {
    return null;
  }
  const only: number = nc === 80 ? COCO_TRAFFIC_LIGHT : -1;
  const boxes: Box[] = nms(decodeBoxes(head.data, head.channels, head.n, nc, LIGHT_CONF, only), LIGHT_IOU);
  if (boxes.length === 0) {
    return null;
  }
  const area = (b: Box): number => (b.x2 - b.x1) * (b.y2 - b.y1);
  let best: Box = boxes[0];
  for (const b of boxes) {
    if (area(b) > area(best)) {
      best = b;
    }
  }
  return boxToFrame(best, box);
}

export type LightColor = 'RED' | 'GREEN' | 'UNKNOWN';
/** 一帧的观测：NONE 表示这一帧没检测到信号灯。 */
export type LightObs = LightColor | 'NONE';
/** 要播报的内容：RED、GREEN 是灯色变化，LOST 是“看不清信号灯了”。 */
export type LightAnnounce = 'RED' | 'GREEN' | 'LOST';

/** 亮灯像素：饱和度和亮度都高（灯是自发光的）。 */
const LIT_S: number = 90;
const LIT_V: number = 140;
/** 亮像素至少占框面积的比例。 */
const MIN_LIT_RATIO: number = 0.04;
/** 一种颜色占亮像素的比例达到这个值才判定。 */
const DOMINANT: number = 0.7;

/**
 * 判断框（原图像素坐标）里亮的是红灯还是绿灯。红：H ≤ 10 或 ≥ 160；绿：H 40–95（含偏青的 LED 绿）；
 * 黄灯（H 11–35）和其他颜色占多数时、亮像素太少时都返回 UNKNOWN。
 */
export function classifyLight(f: RgbaFrame, x1: number, y1: number, x2: number, y2: number): LightColor {
  const xa: number = Math.max(0, Math.floor(x1));
  const ya: number = Math.max(0, Math.floor(y1));
  const xb: number = Math.min(f.width - 1, Math.ceil(x2));
  const yb: number = Math.min(f.height - 1, Math.ceil(y2));
  if (xb <= xa || yb <= ya) {
    return 'UNKNOWN';
  }
  let lit: number = 0;
  let red: number = 0;
  let green: number = 0;
  for (let y = ya; y <= yb; y++) {
    let i: number = y * f.stride + xa * 4;
    for (let x = xa; x <= xb; x++) {
      const hsv: number[] = rgbToHsv(f.data[i], f.data[i + 1], f.data[i + 2]);
      if (hsv[1] >= LIT_S && hsv[2] >= LIT_V) {
        lit++;
        if (hsv[0] <= 10 || hsv[0] >= 160) {
          red++;
        } else if (hsv[0] >= 40 && hsv[0] <= 95) {
          green++;
        }
      }
      i += 4;
    }
  }
  const area: number = (xb - xa + 1) * (yb - ya + 1);
  if (lit < MIN_LIT_RATIO * area) {
    return 'UNKNOWN';
  }
  if (red >= DOMINANT * lit) {
    return 'RED';
  }
  return green >= DOMINANT * lit ? 'GREEN' : 'UNKNOWN';
}

class Sample {
  t: number;
  obs: LightObs;

  constructor(t: number, obs: LightObs) {
    this.t = t;
    this.obs = obs;
  }
}

/** 投票窗口（毫秒）和窗口里至少要有的帧数、同一颜色要占的比例。 */
export const VOTE_WINDOW_MS: number = 1000;
export const VOTE_MIN_FRAMES: number = 3;
export const VOTE_RATIO: number = 0.6;
/** 播报过灯色后，这么久没有再确认到同一颜色就提示看不清。 */
export const LOST_AFTER_MS: number = 2000;

export class LightVote {
  /** 最近一次播报的灯色；UNSURE 表示没有有效的灯色。 */
  announced: 'RED' | 'GREEN' | 'UNSURE' = 'UNSURE';
  private samples: Sample[] = [];
  private lastConfirmMs: number = Number.NEGATIVE_INFINITY;

  reset(): void {
    this.announced = 'UNSURE';
    this.samples = [];
    this.lastConfirmMs = Number.NEGATIVE_INFINITY;
  }

  /** 输入一帧的观测，需要播报时返回播报内容，否则返回 null。 */
  update(timeMs: number, obs: LightObs): LightAnnounce | null {
    this.samples.push(new Sample(timeMs, obs));
    this.samples = this.samples.filter((s: Sample) => timeMs - s.t < VOTE_WINDOW_MS);
    if (this.announced !== 'UNSURE' && obs === this.announced) {
      this.lastConfirmMs = timeMs;
    }
    const total: number = this.samples.length;
    const reds: number = this.samples.filter((s: Sample) => s.obs === 'RED').length;
    const greens: number = this.samples.filter((s: Sample) => s.obs === 'GREEN').length;
    let candidate: 'RED' | 'GREEN' | 'UNSURE' = 'UNSURE';
    if (total >= VOTE_MIN_FRAMES && reds >= VOTE_RATIO * total) {
      candidate = 'RED';
    } else if (total >= VOTE_MIN_FRAMES && greens >= VOTE_RATIO * total) {
      candidate = 'GREEN';
    }
    if (candidate !== 'UNSURE' && candidate !== this.announced) {
      this.announced = candidate;
      this.lastConfirmMs = timeMs;
      return candidate;
    }
    if (this.announced !== 'UNSURE' && timeMs - this.lastConfirmMs >= LOST_AFTER_MS) {
      this.announced = 'UNSURE';
      return 'LOST';
    }
    return null;
  }
}
