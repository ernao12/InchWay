// 端侧模型的输入输出处理（规划 §6.4.2 盲道分割、§6.4.3 红绿灯检测）。纯逻辑，单测覆盖。
// 输入：RGBA 帧等比缩放后居中放进模型输入（四周补灰 114，即 letterbox），归一化到 0–1，按模型输入布局排列。
//       输入可以不是正方形（竖屏画面用 320×192 之类，比正方形少浪费一半像素）。
// 输出：YOLO 导出的 ONNX 原始输出（没做 NMS），按“通道 × 候选框”平铺：
//       检测 [1, 4 + 类别数, N]，前 4 个通道是框的中心 x、中心 y、宽、高（输入像素），后面是各类别的分数；
//       分割再加 32 个掩膜系数通道，另有原型 [1, 32, 输入高/4, 输入宽/4]。
import { RgbaFrame } from './TactileCv';

/** 原图放进模型输入的方式：缩放比例和左、上的补边（输入像素）。 */
export interface Letterbox {
  inW: number;
  inH: number;
  scale: number;
  padX: number;
  padY: number;
  /** 内容区（不含补边）的宽高。 */
  contentW: number;
  contentH: number;
}

export interface ModelInput {
  data: Float32Array;
  box: Letterbox;
}

/** 模型的一个输出张量。 */
export interface ModelOutput {
  name: string;
  shape: number[];
  data: Float32Array;
}

/**
 * 检测（或分割）头的输出整理成“通道 × 候选框”：多数导出就是 [1, C, N]，个别转成 [1, N, C] 的在这里转置回来。
 * 靠“较小的一维是通道”区分：候选框有上千个（320×192 输入是 1260 个），通道只有几十个（1 类分割 37、COCO 检测 84）。
 */
export interface HeadOutput {
  data: Float32Array;
  channels: number;
  n: number;
}

export function headOutput(o: ModelOutput): HeadOutput {
  const a: number = o.shape[1];
  const b: number = o.shape[2];
  if (a <= b) {
    const h: HeadOutput = { data: o.data, channels: a, n: b };
    return h;
  }
  // [1, N, C]：候选框个数远多于通道数，转置成 [C, N]
  const t: Float32Array = new Float32Array(a * b);
  for (let i = 0; i < a; i++) {
    for (let c = 0; c < b; c++) {
      t[c * a + i] = o.data[i * b + c];
    }
  }
  const h: HeadOutput = { data: t, channels: b, n: a };
  return h;
}

export interface Box {
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  score: number;
  cls: number;
  /** 在候选框里的序号，分割时取掩膜系数用。 */
  index: number;
}

const PAD_VALUE: number = 114 / 255;

export function letterboxInfo(srcW: number, srcH: number, inW: number, inH: number): Letterbox {
  const scale: number = Math.min(inW / srcW, inH / srcH);
  const contentW: number = Math.min(inW, Math.round(srcW * scale));
  const contentH: number = Math.min(inH, Math.round(srcH * scale));
  const lb: Letterbox = {
    inW: inW,
    inH: inH,
    scale: scale,
    padX: Math.floor((inW - contentW) / 2),
    padY: Math.floor((inH - contentH) / 2),
    contentW: contentW,
    contentH: contentH
  };
  return lb;
}

/** RGBA 帧 → 模型输入。nchw 为 true 时按 [1, 3, H, W] 排列，否则 [1, H, W, 3]。最近邻采样。 */
export function toModelInput(f: RgbaFrame, inW: number, inH: number, nchw: boolean): ModelInput {
  const box: Letterbox = letterboxInfo(f.width, f.height, inW, inH);
  const data: Float32Array = new Float32Array(3 * inW * inH);
  data.fill(PAD_VALUE);
  const plane: number = inW * inH;
  for (let y = 0; y < box.contentH; y++) {
    const sy: number = Math.min(f.height - 1, Math.floor((y + 0.5) / box.scale));
    for (let x = 0; x < box.contentW; x++) {
      const sx: number = Math.min(f.width - 1, Math.floor((x + 0.5) / box.scale));
      const i: number = sy * f.stride + sx * 4;
      const o: number = (y + box.padY) * inW + x + box.padX;
      const r: number = f.data[i] / 255;
      const g: number = f.data[i + 1] / 255;
      const b: number = f.data[i + 2] / 255;
      if (nchw) {
        data[o] = r;
        data[plane + o] = g;
        data[2 * plane + o] = b;
      } else {
        data[o * 3] = r;
        data[o * 3 + 1] = g;
        data[o * 3 + 2] = b;
      }
    }
  }
  const mi: ModelInput = { data: data, box: box };
  return mi;
}

/**
 * 从原始输出里取出分数 ≥ conf 的候选框（输入像素坐标）。
 * @param channels 通道数（4 + 类别数，分割再加 32）
 * @param n 候选框个数
 * @param onlyClass 只看某一类（如 COCO 的 9 = 交通信号灯），-1 表示所有类别
 */
export function decodeBoxes(out: Float32Array, channels: number, n: number, numClasses: number, conf: number,
  onlyClass: number = -1): Box[] {
  const boxes: Box[] = [];
  if (out.length < channels * n) {
    return boxes;
  }
  for (let j = 0; j < n; j++) {
    let best: number = -1;
    let bestScore: number = 0;
    for (let c = 0; c < numClasses; c++) {
      if (onlyClass >= 0 && c !== onlyClass) {
        continue;
      }
      const s: number = out[(4 + c) * n + j];
      if (s > bestScore) {
        bestScore = s;
        best = c;
      }
    }
    if (best < 0 || bestScore < conf) {
      continue;
    }
    const cx: number = out[j];
    const cy: number = out[n + j];
    const w: number = out[2 * n + j];
    const h: number = out[3 * n + j];
    const b: Box = { x1: cx - w / 2, y1: cy - h / 2, x2: cx + w / 2, y2: cy + h / 2, score: bestScore, cls: best, index: j };
    boxes.push(b);
  }
  return boxes;
}

export function iou(a: Box, b: Box): number {
  const w: number = Math.max(0, Math.min(a.x2, b.x2) - Math.max(a.x1, b.x1));
  const h: number = Math.max(0, Math.min(a.y2, b.y2) - Math.max(a.y1, b.y1));
  const inter: number = w * h;
  const union: number = (a.x2 - a.x1) * (a.y2 - a.y1) + (b.x2 - b.x1) * (b.y2 - b.y1) - inter;
  return union > 0 ? inter / union : 0;
}

/** 非极大值抑制：按分数从高到低，和已保留的框重叠超过 thr 的丢掉。 */
export function nms(boxes: Box[], thr: number): Box[] {
  const sorted: Box[] = boxes.slice().sort((a: Box, b: Box) => b.score - a.score);
  const kept: Box[] = [];
  for (const b of sorted) {
    if (kept.every((k: Box) => iou(k, b) <= thr)) {
      kept.push(b);
    }
  }
  return kept;
}

/**
 * 分割掩膜：对每个保留的框，用它的 32 个掩膜系数乘原型，sigmoid 大于 0.5 且在框内的算前景，多个框取并集。
 * 返回原型分辨率（mw × mh，对应模型输入的 1/4）的 0/1 掩膜。
 * protoNhwc：转换工具把原型输出改成了 [1, mh, mw, 32] 时为 true（默认是 [1, 32, mh, mw]）。
 * yMin：只算这一行及以下（盲道判定只看画面下 2/3，上面不用算，省三分之一的时间）。
 * 多个框重叠的像素只算一次（已经是前景就跳过）。
 */
export function decodeSegMask(out: Float32Array, n: number, numClasses: number, boxes: Box[], protos: Float32Array,
  mw: number, mh: number, inW: number, inH: number, protoNhwc: boolean = false, yMin: number = 0): Uint8Array {
  const mask: Uint8Array = new Uint8Array(mw * mh);
  const plane: number = mw * mh;
  const coef: number[] = new Array<number>(32);
  for (const b of boxes) {
    for (let k = 0; k < 32; k++) {
      coef[k] = out[(4 + numClasses + k) * n + b.index];
    }
    const x0: number = Math.max(0, Math.floor(b.x1 * mw / inW));
    const x1: number = Math.min(mw - 1, Math.ceil(b.x2 * mw / inW));
    const y0: number = Math.max(yMin, Math.floor(b.y1 * mh / inH));
    const y1: number = Math.min(mh - 1, Math.ceil(b.y2 * mh / inH));
    for (let y = y0; y <= y1; y++) {
      for (let x = x0; x <= x1; x++) {
        const p: number = y * mw + x;
        if (mask[p] === 1) {
          continue;
        }
        let v: number = 0;
        for (let k = 0; k < 32; k++) {
          v += coef[k] * protos[protoNhwc ? p * 32 + k : k * plane + p];
        }
        // sigmoid(v) > 0.5 等价于 v > 0
        if (v > 0) {
          mask[p] = 1;
        }
      }
    }
  }
  return mask;
}

/**
 * 把原型分辨率的掩膜映射到处理尺寸（outW × outH，和原图同比例）：去掉补边，最近邻取值。
 * 这样分割模型的结果可以直接交给 TactileCv.detectFromMask，和颜色阈值走同一套判定。
 */
export function maskToFrame(mask: Uint8Array, mw: number, mh: number, box: Letterbox, outW: number,
  outH: number): Uint8Array {
  const out: Uint8Array = new Uint8Array(outW * outH);
  for (let y = 0; y < outH; y++) {
    const yin: number = box.padY + (y + 0.5) * box.contentH / outH;
    const my: number = Math.min(mh - 1, Math.floor(yin * mh / box.inH));
    for (let x = 0; x < outW; x++) {
      const xin: number = box.padX + (x + 0.5) * box.contentW / outW;
      const mx: number = Math.min(mw - 1, Math.floor(xin * mw / box.inW));
      out[y * outW + x] = mask[my * mw + mx];
    }
  }
  return out;
}

/** 把输入坐标的框换回原图像素坐标。 */
export function boxToFrame(b: Box, box: Letterbox): Box {
  const m: Box = {
    x1: (b.x1 - box.padX) / box.scale,
    y1: (b.y1 - box.padY) / box.scale,
    x2: (b.x2 - box.padX) / box.scale,
    y2: (b.y2 - box.padY) / box.scale,
    score: b.score,
    cls: b.cls,
    index: b.index
  };
  return m;
}
