// 传统视觉盲道偏离检测（FR-H07 兜底算法，规划 §6.4.2）。纯逻辑，单测覆盖。
// 和 ml/tactile/tactile_cv.py 的 fixed 模式是同一套步骤和参数，在实拍视频上的标定和事件级测试见 ml/tactile/README.md：
//   1. 按宽 120 像素等比缩小（区域平均），RGB → HSV（OpenCV 的 8 位尺度：H 0–180，S、V 0–255）；
//   2. 黄色阈值 H 15–35、S ≥ 40、V ≥ 60；
//   3. 3×3 开运算去噪点、闭运算补缝；
//   4. 只看画面下 2/3，在形状合格（外接框高度 ≥ 下 2/3 的 40%、宽度 ≤ 画面的 60%）的 4 邻域连通域里取最大的，
//      面积不到下 2/3 的 3% 判为丢失（路灯照黄的整片地面会连成很宽的一块，这时也判丢失，宁可不提示也不乱提示）；
//   5. 拟合 x = a·y + b，画面底部的横向偏移超过 0.4：盲道在右边 → 用户偏左，盲道在左边 → 用户偏右。
// 局限：只认黄色盲道，米色、灰色盲道和暗光下效果差（实测数据见 README），分割模型是主方案。

export type DriftState = 'CENTER' | 'LEFT' | 'RIGHT' | 'LOST';

export interface CvParams {
  width: number;
  hMin: number;
  hMax: number;
  sMin: number;
  vMin: number;
  minHeightRatio: number;
  maxWidthRatio: number;
  roiTop: number;
  minAreaRatio: number;
  offsetThreshold: number;
}

export const DEFAULT_CV_PARAMS: CvParams = {
  width: 120,
  hMin: 15,
  hMax: 35,
  sMin: 40,
  vMin: 60,
  minHeightRatio: 0.4,
  maxWidthRatio: 0.6,
  roiTop: 1 / 3,
  minAreaRatio: 0.03,
  offsetThreshold: 0.4
};

/** 一帧 RGBA 像素：每像素 4 字节，stride 是每行的字节数（可能大于 width × 4）。 */
export interface RgbaFrame {
  data: Uint8Array;
  width: number;
  height: number;
  stride: number;
}

export interface Detection {
  state: DriftState;
  /** 画面底部的横向偏移，-1..1（最多 ±1.5），正数表示盲道在右边。 */
  offset: number;
  /** 走向角（度），正数表示盲道往远处偏右。 */
  angleDeg: number;
  /** 选中的连通域占画面下 2/3 的比例。 */
  areaRatio: number;
  /** 拟合直线 x = a·y + b，处理尺寸下的像素坐标，界面画线用；丢失时都是 0。 */
  a: number;
  b: number;
  /** 处理尺寸。 */
  width: number;
  height: number;
}

/** 按区域平均缩到指定宽度（高度等比取整），近似 OpenCV 的 INTER_AREA；输出紧密排列（stride = 宽 × 4）。 */
export function resizeToWidth(src: RgbaFrame, width: number): RgbaFrame {
  const height: number = Math.max(1, Math.round(src.height * width / src.width));
  const out: Uint8Array = new Uint8Array(width * height * 4);
  const sx: number = src.width / width;
  const sy: number = src.height / height;
  for (let oy = 0; oy < height; oy++) {
    const y0: number = Math.floor(oy * sy);
    const y1: number = Math.max(y0 + 1, Math.min(src.height, Math.floor((oy + 1) * sy)));
    for (let ox = 0; ox < width; ox++) {
      const x0: number = Math.floor(ox * sx);
      const x1: number = Math.max(x0 + 1, Math.min(src.width, Math.floor((ox + 1) * sx)));
      let r: number = 0;
      let g: number = 0;
      let b: number = 0;
      for (let y = y0; y < y1; y++) {
        let i: number = y * src.stride + x0 * 4;
        for (let x = x0; x < x1; x++) {
          r += src.data[i];
          g += src.data[i + 1];
          b += src.data[i + 2];
          i += 4;
        }
      }
      const n: number = (y1 - y0) * (x1 - x0);
      const o: number = (oy * width + ox) * 4;
      out[o] = Math.round(r / n);
      out[o + 1] = Math.round(g / n);
      out[o + 2] = Math.round(b / n);
      out[o + 3] = 255;
    }
  }
  const frame: RgbaFrame = { data: out, width: width, height: height, stride: width * 4 };
  return frame;
}

/** RGB → HSV，OpenCV 8 位尺度：H 0–180，S、V 0–255。返回 [h, s, v]。 */
export function rgbToHsv(r: number, g: number, b: number): number[] {
  const v: number = Math.max(r, g, b);
  const diff: number = v - Math.min(r, g, b);
  const s: number = v === 0 ? 0 : Math.round(diff * 255 / v);
  let h: number = 0;
  if (diff !== 0) {
    if (v === r) {
      h = 60 * (g - b) / diff;
    } else if (v === g) {
      h = 120 + 60 * (b - r) / diff;
    } else {
      h = 240 + 60 * (r - g) / diff;
    }
    if (h < 0) {
      h += 360;
    }
  }
  return [Math.round(h / 2) % 180, s, v];
}

/** 黄色掩膜：1 表示前景。 */
export function yellowMask(f: RgbaFrame, p: CvParams): Uint8Array {
  const mask: Uint8Array = new Uint8Array(f.width * f.height);
  for (let y = 0; y < f.height; y++) {
    let i: number = y * f.stride;
    for (let x = 0; x < f.width; x++) {
      const hsv: number[] = rgbToHsv(f.data[i], f.data[i + 1], f.data[i + 2]);
      if (hsv[0] >= p.hMin && hsv[0] <= p.hMax && hsv[1] >= p.sMin && hsv[2] >= p.vMin) {
        mask[y * f.width + x] = 1;
      }
      i += 4;
    }
  }
  return mask;
}

/** 3×3 腐蚀（erode = true）或膨胀；画面外的像素不参与，和 OpenCV 的默认边界处理一致。 */
function morph(mask: Uint8Array, w: number, h: number, erode: boolean): Uint8Array {
  const out: Uint8Array = new Uint8Array(w * h);
  for (let y = 0; y < h; y++) {
    const ya: number = Math.max(0, y - 1);
    const yb: number = Math.min(h - 1, y + 1);
    for (let x = 0; x < w; x++) {
      const xa: number = Math.max(0, x - 1);
      const xb: number = Math.min(w - 1, x + 1);
      let hit: boolean = erode;
      for (let yy = ya; yy <= yb && hit === erode; yy++) {
        for (let xx = xa; xx <= xb; xx++) {
          const on: boolean = mask[yy * w + xx] === 1;
          if (erode && !on) {
            hit = false;
            break;
          }
          if (!erode && on) {
            hit = true;
            break;
          }
        }
      }
      out[y * w + x] = hit ? 1 : 0;
    }
  }
  return out;
}

/** 开运算（先腐蚀后膨胀）去噪点，再闭运算（先膨胀后腐蚀）补缝。 */
export function openClose(mask: Uint8Array, w: number, h: number): Uint8Array {
  const opened: Uint8Array = morph(morph(mask, w, h, true), w, h, false);
  return morph(morph(opened, w, h, false), w, h, true);
}

/** 一个连通域的统计量：面积、外接框，以及拟合直线要用的累加和。 */
class Blob {
  area: number = 0;
  minX: number = Number.MAX_VALUE;
  maxX: number = -1;
  minY: number = Number.MAX_VALUE;
  maxY: number = -1;
  sumX: number = 0;
  sumY: number = 0;
  sumYY: number = 0;
  sumXY: number = 0;

  add(x: number, y: number): void {
    this.area++;
    this.minX = Math.min(this.minX, x);
    this.maxX = Math.max(this.maxX, x);
    this.minY = Math.min(this.minY, y);
    this.maxY = Math.max(this.maxY, y);
    this.sumX += x;
    this.sumY += y;
    this.sumYY += y * y;
    this.sumXY += x * y;
  }
}

/** 在 top 行以下找形状合格的最大 4 邻域连通域；没有时返回 null。 */
function pickBlob(mask: Uint8Array, w: number, h: number, top: number, p: CvParams): Blob | null {
  const seen: Uint8Array = new Uint8Array(w * h);
  const stack: number[] = [];
  const rows: number = h - top;
  let best: Blob | null = null;
  const visit = (n: number): void => {
    if (mask[n] === 1 && seen[n] === 0) {
      seen[n] = 1;
      stack.push(n);
    }
  };
  for (let start = top * w; start < w * h; start++) {
    if (mask[start] !== 1 || seen[start] === 1) {
      continue;
    }
    const blob: Blob = new Blob();
    seen[start] = 1;
    stack.push(start);
    while (stack.length > 0) {
      const idx: number = stack.pop() as number;
      const x: number = idx % w;
      const y: number = Math.floor(idx / w);
      blob.add(x, y);
      if (x > 0) {
        visit(idx - 1);
      }
      if (x < w - 1) {
        visit(idx + 1);
      }
      if (y > top) {
        visit(idx - w);
      }
      if (y < h - 1) {
        visit(idx + w);
      }
    }
    const bh: number = blob.maxY - blob.minY + 1;
    const bw: number = blob.maxX - blob.minX + 1;
    if (bh >= p.minHeightRatio * rows && bw <= p.maxWidthRatio * w && (best === null || blob.area > best.area)) {
      best = blob;
    }
  }
  return best;
}

/** 检测一帧（颜色阈值）。传入任意尺寸的 RGBA 帧，内部缩到 p.width 宽再处理。 */
export function detect(frame: RgbaFrame, p: CvParams = DEFAULT_CV_PARAMS): Detection {
  const f: RgbaFrame = frame.width === p.width ? frame : resizeToWidth(frame, p.width);
  return detectFromMask(openClose(yellowMask(f, p), f.width, f.height), f.width, f.height, p);
}

/**
 * 从盲道掩膜（1 表示盲道，w × h，竖屏、上远下近）判定偏离：颜色阈值和分割模型共用这一步，
 * 所以两条路线的判定规则、形状约束和偏移阈值完全一样，对比时只差在掩膜质量上。
 */
export function detectFromMask(mask: Uint8Array, w: number, h: number, p: CvParams = DEFAULT_CV_PARAMS): Detection {
  const top: number = Math.floor(h * p.roiTop);
  const blob: Blob | null = pickBlob(mask, w, h, top, p);
  const roiSize: number = (h - top) * w;
  const areaRatio: number = blob === null ? 0 : blob.area / roiSize;
  if (blob === null || areaRatio < p.minAreaRatio) {
    return lost(areaRatio, w, h);
  }
  const n: number = blob.area;
  const my: number = blob.sumY / n;
  const mx: number = blob.sumX / n;
  const syy: number = blob.sumYY - n * my * my;
  const a: number = syy > 1e-9 ? (blob.sumXY - n * mx * my) / syy : 0;
  const b: number = mx - a * my;
  const half: number = w / 2;
  const offset: number = Math.min(1.5, Math.max(-1.5, (a * (h - 1) + b - half) / half));
  let state: DriftState = 'CENTER';
  if (offset > p.offsetThreshold) {
    state = 'LEFT';
  } else if (offset < -p.offsetThreshold) {
    state = 'RIGHT';
  }
  const d: Detection = {
    state: state,
    offset: offset,
    angleDeg: Math.atan(-a) * 180 / Math.PI,
    areaRatio: areaRatio,
    a: a,
    b: b,
    width: w,
    height: h
  };
  return d;
}

function lost(areaRatio: number, w: number, h: number): Detection {
  const d: Detection = {
    state: 'LOST', offset: 0, angleDeg: 0, areaRatio: areaRatio, a: 0, b: 0, width: w, height: h
  };
  return d;
}
