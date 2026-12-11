import { describe, it, expect } from '@ohos/hypium';
import { DriftSmoother } from '../main/ets/vision/DriftSmoother';
import { Detection, detect, RgbaFrame, rgbToHsv } from '../main/ets/vision/TactileCv';
import { nv21ToRgba } from '../main/ets/vision/Yuv';

// 合成画面：灰色路面上画一条黄色盲道。尺寸和实拍视频缩小后一样（120×213，竖屏）。
const W: number = 120;
const H: number = 213;
const GRAY: number[] = [110, 110, 110];
const YELLOW: number[] = [220, 190, 40];

function frame(w: number, h: number, color: number[]): RgbaFrame {
  const data: Uint8Array = new Uint8Array(w * h * 4);
  for (let i = 0; i < w * h; i++) {
    data[i * 4] = color[0];
    data[i * 4 + 1] = color[1];
    data[i * 4 + 2] = color[2];
    data[i * 4 + 3] = 255;
  }
  const f: RgbaFrame = { data: data, width: w, height: h, stride: w * 4 };
  return f;
}

/** 从第 fromRow 行到底部画一条带子：底部中心 xBottom，fromRow 处中心 xTop，半宽 half。 */
function band(f: RgbaFrame, xBottom: number, xTop: number, half: number, fromRow: number = 0): RgbaFrame {
  for (let y = fromRow; y < f.height; y++) {
    const k: number = (y - fromRow) / (f.height - 1 - fromRow);
    const cx: number = xTop + (xBottom - xTop) * k;
    for (let x = Math.max(0, Math.round(cx - half)); x <= Math.min(f.width - 1, Math.round(cx + half)); x++) {
      const i: number = y * f.stride + x * 4;
      f.data[i] = YELLOW[0];
      f.data[i + 1] = YELLOW[1];
      f.data[i + 2] = YELLOW[2];
    }
  }
  return f;
}

/** 4×2 的 NV21：Y 两行，VU 一行（每 2×2 像素一对）。 */
function nv21(y: number[], v: number, u: number): Uint8Array {
  const data: Uint8Array = new Uint8Array(12);
  y.forEach((val: number, i: number) => {
    data[i] = val;
  });
  for (let i = 8; i < 12; i += 2) {
    data[i] = v;
    data[i + 1] = u;
  }
  return data;
}

export default function visionTest() {
  describe('TactileCv', () => {
    it('hsvMatchesOpenCvScale', 0, () => {
      expect(rgbToHsv(220, 190, 40)).assertDeepEquals([25, 209, 220]);
      expect(rgbToHsv(128, 128, 128)).assertDeepEquals([0, 0, 128]);
      expect(rgbToHsv(255, 0, 0)).assertDeepEquals([0, 255, 255]);
      expect(rgbToHsv(0, 255, 0)).assertDeepEquals([60, 255, 255]);
      expect(rgbToHsv(0, 0, 255)).assertDeepEquals([120, 255, 255]);
      expect(rgbToHsv(0, 0, 0)).assertDeepEquals([0, 0, 0]);
    });

    it('centerLeftRight', 0, () => {
      const center: Detection = detect(band(frame(W, H, GRAY), 60, 60, 12));
      expect(center.state).assertEqual('CENTER');
      expect(Math.abs(center.offset) < 0.1).assertTrue();
      expect(center.areaRatio > 0.03).assertTrue();
      // 盲道在右边：用户偏左了，提示向右
      const left: Detection = detect(band(frame(W, H, GRAY), 95, 95, 12));
      expect(left.state).assertEqual('LEFT');
      expect(left.offset > 0.4).assertTrue();
      const right: Detection = detect(band(frame(W, H, GRAY), 25, 25, 12));
      expect(right.state).assertEqual('RIGHT');
      expect(right.offset < -0.4).assertTrue();
    });

    it('angleFollowsDirection', 0, () => {
      // 底部居中、往远处偏右的盲道：走向角为正，仍判居中
      const d: Detection = detect(band(frame(W, H, GRAY), 60, 90, 10));
      expect(d.state).assertEqual('CENTER');
      expect(d.angleDeg > 5).assertTrue();
      const back: Detection = detect(band(frame(W, H, GRAY), 60, 30, 10));
      expect(back.angleDeg < -5).assertTrue();
    });

    it('lostWhenNothingOrTooWide', 0, () => {
      expect(detect(frame(W, H, GRAY)).state).assertEqual('LOST');
      // 整片地面都是黄色（路灯照黄）：形状不像盲道，判丢失而不是乱给方向
      expect(detect(frame(W, H, YELLOW)).state).assertEqual('LOST');
      // 只在画面上 1/3 出现（离得远，不在处理区域）
      const far: RgbaFrame = frame(W, H, GRAY);
      for (let y = 0; y < 60; y++) {
        for (let x = 50; x < 70; x++) {
          const i: number = y * far.stride + x * 4;
          far.data[i] = YELLOW[0];
          far.data[i + 1] = YELLOW[1];
          far.data[i + 2] = YELLOW[2];
        }
      }
      expect(detect(far).state).assertEqual('LOST');
    });

    it('openingRemovesSpeckles', 0, () => {
      // 零散的单个黄点（落叶反光之类）被开运算去掉
      const f: RgbaFrame = frame(W, H, GRAY);
      for (let y = 80; y < H; y += 4) {
        for (let x = 2; x < W; x += 5) {
          const i: number = y * f.stride + x * 4;
          f.data[i] = YELLOW[0];
          f.data[i + 1] = YELLOW[1];
          f.data[i + 2] = YELLOW[2];
        }
      }
      expect(detect(f).state).assertEqual('LOST');
    });

    it('largerFramesAreResized', 0, () => {
      const big: Detection = detect(band(frame(240, 426, GRAY), 190, 190, 24));
      expect(big.width).assertEqual(120);
      expect(big.height).assertEqual(213);
      expect(big.state).assertEqual('LEFT');
    });
  });

  describe('DriftSmoother', () => {
    it('confirmsAfterFiveFrames', 0, () => {
      const s: DriftSmoother = new DriftSmoother();
      for (let i = 0; i < 4; i++) {
        expect(s.update(i * 200, 'LEFT')).assertNull();
      }
      expect(s.update(800, 'LEFT')).assertEqual('LEFT');
      // 一直偏着：6 秒后再提示一次
      let again: string | null = null;
      let t: number = 1000;
      while (again === null && t < 10000) {
        again = s.update(t, 'LEFT');
        t += 200;
      }
      expect(again).assertEqual('LEFT');
      expect(t - 200).assertEqual(6800);
    });

    it('lostNeedsThreeSecondsAndOnlyOnce', 0, () => {
      const s: DriftSmoother = new DriftSmoother();
      let first: number = -1;
      for (let i = 0; i < 20; i++) {
        if (s.update(i * 200, 'LOST') !== null && first < 0) {
          first = i;
        }
      }
      expect(first).assertEqual(14);
      // 短暂看到盲道又丢失：10 秒内不再提示丢失
      for (let i = 20; i < 26; i++) {
        s.update(i * 200, 'CENTER');
      }
      let again: boolean = false;
      for (let i = 26; i < 45; i++) {
        if (s.update(i * 200, 'LOST') !== null) {
          again = true;
        }
      }
      expect(again).assertFalse();
    });

    it('cooldownDelaysNextPrompt', 0, () => {
      const s: DriftSmoother = new DriftSmoother();
      for (let i = 0; i < 5; i++) {
        s.update(i * 200, 'LEFT');
      }
      // 第 800 毫秒提示了偏左；马上反向偏右，确认后要等到冷却结束（3800 毫秒）才提示
      let when: number = -1;
      for (let i = 5; i < 30 && when < 0; i++) {
        if (s.update(i * 200, 'RIGHT') === 'RIGHT') {
          when = i * 200;
        }
      }
      expect(when).assertEqual(3800);
    });

    it('backToCenterIsSilent', 0, () => {
      const s: DriftSmoother = new DriftSmoother();
      for (let i = 0; i < 5; i++) {
        s.update(i * 200, 'RIGHT');
      }
      let prompts: number = 0;
      for (let i = 5; i < 20; i++) {
        if (s.update(i * 200, 'CENTER') !== null) {
          prompts++;
        }
      }
      expect(prompts).assertEqual(0);
      expect(s.state).assertEqual('CENTER');
    });
  });

  describe('Yuv', () => {
    it('grayAndRotation', 0, () => {
      const data: Uint8Array = nv21([10, 20, 30, 40, 50, 60, 70, 80], 128, 128);
      const flat: RgbaFrame = nv21ToRgba(data, 4, 2, 4, 0, 4);
      expect(flat.height).assertEqual(2);
      expect(flat.data[0]).assertEqual(10);
      expect(flat.data[3 * 4]).assertEqual(40);
      expect(flat.data[4 * 4]).assertEqual(50);
      // 顺时针转 90 度：原来的下面一行变成左边一列
      const up: RgbaFrame = nv21ToRgba(data, 4, 2, 4, 90, 2);
      expect(up.width).assertEqual(2);
      expect(up.height).assertEqual(4);
      expect(up.data[0]).assertEqual(50);
      expect(up.data[4]).assertEqual(10);
      expect(up.data[(3 * 2) * 4]).assertEqual(80);
      expect(up.data[(3 * 2 + 1) * 4]).assertEqual(40);
    });

    it('colorConversion', 0, () => {
      // V 偏高（红色方向）
      const red: RgbaFrame = nv21ToRgba(nv21([128, 128, 128, 128, 128, 128, 128, 128], 228, 128), 4, 2, 4, 0, 4);
      expect(red.data[0]).assertEqual(255);
      expect(red.data[1]).assertEqual(57);
      expect(red.data[2]).assertEqual(128);
      expect(red.data[3]).assertEqual(255);
    });
  });
}
