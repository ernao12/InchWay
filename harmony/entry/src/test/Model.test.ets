import { describe, it, expect } from '@ohos/hypium';
import {
  LIGHT_DISCLAIMER,
  LIGHT_GREEN_TEXT,
  LIGHT_LOST_TEXT,
  LIGHT_RED_TEXT,
  lightText
} from '../main/ets/alert/Phrases';
import {
  Box,
  boxToFrame,
  decodeBoxes,
  decodeSegMask,
  Letterbox,
  letterboxInfo,
  maskToFrame,
  nms,
  toModelInput
} from '../main/ets/vision/ModelIO';
import { ModelOutput } from '../main/ets/vision/ModelIO';
import { detectFromMask, RgbaFrame } from '../main/ets/vision/TactileCv';
import { detectFromSegOutputs } from '../main/ets/vision/TactileModel';
import { classifyLight, COCO_TRAFFIC_LIGHT, LightVote, pickLight } from '../main/ets/vision/TrafficLight';

/**
 * 分割模型的假输出：1 类、64 个候选框（真实模型有上千个，总是多于通道数），只有第 0 个框有分数且盖住整幅输入；
 * 原型 2×2，只在右边一列为正。
 */
function fakeSegOutputs(protoNhwc: boolean, headTransposed: boolean): ModelOutput[] {
  const channels: number = 37;
  const n: number = 64;
  const head: Float32Array = new Float32Array(channels * n);
  // 第 0 个候选框的第 c 个通道：[1, C, N] 在 c * n，[1, N, C] 在 c
  const put = (c: number, v: number): void => {
    head[headTransposed ? c : c * n] = v;
  };
  put(0, 4);
  put(1, 4);
  put(2, 8);
  put(3, 8);
  put(4, 0.9);
  put(5, 1);
  const protos: Float32Array = new Float32Array(32 * 4);
  // 原型 2×2：k = 0 的通道左列 -1、右列 1
  const values: number[] = [-1, 1, -1, 1];
  for (let p = 0; p < 4; p++) {
    protos[protoNhwc ? p * 32 : p] = values[p];
  }
  const h: ModelOutput = { name: 'head', shape: headTransposed ? [1, n, channels] : [1, channels, n], data: head };
  const pr: ModelOutput = { name: 'proto', shape: protoNhwc ? [1, 2, 2, 32] : [1, 32, 2, 2], data: protos };
  return [h, pr];
}

function solid(w: number, h: number, rgb: number[]): RgbaFrame {
  const data: Uint8Array = new Uint8Array(w * h * 4);
  for (let i = 0; i < w * h; i++) {
    data[i * 4] = rgb[0];
    data[i * 4 + 1] = rgb[1];
    data[i * 4 + 2] = rgb[2];
    data[i * 4 + 3] = 255;
  }
  const f: RgbaFrame = { data: data, width: w, height: h, stride: w * 4 };
  return f;
}

function paint(f: RgbaFrame, x0: number, y0: number, x1: number, y1: number, rgb: number[]): void {
  for (let y = y0; y < y1; y++) {
    for (let x = x0; x < x1; x++) {
      const i: number = y * f.stride + x * 4;
      f.data[i] = rgb[0];
      f.data[i + 1] = rgb[1];
      f.data[i + 2] = rgb[2];
    }
  }
}

function box(x1: number, y1: number, x2: number, y2: number, score: number): Box {
  const b: Box = { x1: x1, y1: y1, x2: x2, y2: y2, score: score, cls: 0, index: 0 };
  return b;
}

export default function modelTest() {
  describe('ModelIO', () => {
    it('letterboxPortraitIntoSquare', 0, () => {
      // 240×427 的竖屏帧放进 320×320：高贴满，左右补边
      const lb: Letterbox = letterboxInfo(240, 427, 320, 320);
      expect(lb.contentH).assertEqual(320);
      expect(lb.contentW).assertEqual(180);
      expect(lb.padX).assertEqual(70);
      expect(lb.padY).assertEqual(0);
      // 320×192 的竖屏输入几乎不用补边
      const rect: Letterbox = letterboxInfo(240, 427, 192, 320);
      expect(rect.padX).assertEqual(6);
    });

    it('inputLayouts', 0, () => {
      const f: RgbaFrame = solid(4, 4, [255, 0, 0]);
      const nchw: Float32Array = toModelInput(f, 4, 4, true).data;
      expect(nchw[0]).assertEqual(1);
      expect(nchw[16]).assertEqual(0);
      const nhwc: Float32Array = toModelInput(f, 4, 4, false).data;
      expect(nhwc[0]).assertEqual(1);
      expect(nhwc[1]).assertEqual(0);
      // 2×4 的帧放进 4×4：左右各补 1 列灰
      const padded: Float32Array = toModelInput(solid(2, 4, [0, 0, 0]), 4, 4, true).data;
      expect(Math.abs(padded[0] - 114 / 255) < 1e-6).assertTrue();
      expect(padded[1]).assertEqual(0);
    });

    it('decodeAndNms', 0, () => {
      // 3 个候选框、2 类：框 0 和框 1 重叠（类别 1），框 2 分数太低
      const n: number = 3;
      const out: Float32Array = new Float32Array(6 * n);
      const set = (ch: number, j: number, v: number): void => {
        out[ch * n + j] = v;
      };
      set(0, 0, 50);
      set(1, 0, 50);
      set(2, 0, 20);
      set(3, 0, 20);
      set(5, 0, 0.9);
      set(0, 1, 52);
      set(1, 1, 51);
      set(2, 1, 20);
      set(3, 1, 20);
      set(5, 1, 0.8);
      set(0, 2, 10);
      set(1, 2, 10);
      set(2, 2, 4);
      set(3, 2, 4);
      set(4, 2, 0.2);
      const boxes: Box[] = decodeBoxes(out, 6, n, 2, 0.3);
      expect(boxes.length).assertEqual(2);
      expect(boxes[0].cls).assertEqual(1);
      expect(boxes[0].x1).assertEqual(40);
      const kept: Box[] = nms(boxes, 0.5);
      expect(kept.length).assertEqual(1);
      expect(Math.abs(kept[0].score - 0.9) < 1e-6).assertTrue();
      expect(decodeBoxes(out, 6, n, 2, 0.3, 0).length).assertEqual(0);
    });

    it('segMaskToFrameAndDetect', 0, () => {
      // 1 类分割模型，输入 8×8，原型 2×2（简化）：只有右边一列原型为正，框覆盖整幅
      const n: number = 1;
      const channels: number = 4 + 1 + 32;
      const out: Float32Array = new Float32Array(channels * n);
      out[0] = 4;
      out[1] = 4;
      out[2] = 8;
      out[3] = 8;
      out[4] = 0.9;
      out[5] = 1;
      const protos: Float32Array = new Float32Array(32 * 4);
      protos[1] = 1;
      protos[3] = 1;
      protos[0] = -1;
      protos[2] = -1;
      const boxes: Box[] = decodeBoxes(out, channels, n, 1, 0.5);
      const m: Uint8Array = decodeSegMask(out, n, 1, boxes, protos, 2, 2, 8, 8);
      expect(Array.from(m)).assertDeepEquals([0, 1, 0, 1]);
      // 映射回 120×213 的处理帧：去掉左右补边后，右侧约 40% 宽是盲道 → 盲道在右边，用户偏左
      const lb: Letterbox = letterboxInfo(120, 213, 8, 8);
      const frameMask: Uint8Array = maskToFrame(m, 2, 2, lb, 120, 213);
      expect(frameMask[100 * 120 + 119]).assertEqual(1);
      expect(frameMask[100 * 120]).assertEqual(0);
      expect(detectFromMask(frameMask, 120, 213).state).assertEqual('LEFT');
      // 只算第 1 行及以下（判定区以上不算）
      expect(Array.from(decodeSegMask(out, n, 1, boxes, protos, 2, 2, 8, 8, false, 1))).assertDeepEquals([0, 0, 0, 1]);
    });

    it('segOutputsAnyLayout', 0, () => {
      // 转换工具可能把原型改成 NHWC、把检测头转成 [1, N, C]：几种布局都要得到同样的判定
      const lb: Letterbox = letterboxInfo(120, 213, 8, 8);
      expect(detectFromSegOutputs(fakeSegOutputs(false, false), lb, 120, 213).state).assertEqual('LEFT');
      expect(detectFromSegOutputs(fakeSegOutputs(true, false), lb, 120, 213).state).assertEqual('LEFT');
      expect(detectFromSegOutputs(fakeSegOutputs(false, true), lb, 120, 213).state).assertEqual('LEFT');
      expect(detectFromSegOutputs(fakeSegOutputs(true, true), lb, 120, 213).state).assertEqual('LEFT');
      // 缺输出张量（模型不对）：当作没看到盲道
      expect(detectFromSegOutputs([], lb, 120, 213).state).assertEqual('LOST');
    });

    it('pickLightPrefersBiggestCocoLight', 0, () => {
      // COCO 80 类，100 个候选框里 3 个有分数：两个信号灯（类别 9，一大一小），一个分数更高的人（类别 0）
      const n: number = 100;
      const channels: number = 84;
      const out: Float32Array = new Float32Array(channels * n);
      const put = (j: number, cx: number, cy: number, w: number, h: number, cls: number, s: number): void => {
        out[j] = cx;
        out[n + j] = cy;
        out[2 * n + j] = w;
        out[3 * n + j] = h;
        out[(4 + cls) * n + j] = s;
      };
      put(0, 50, 50, 10, 20, COCO_TRAFFIC_LIGHT, 0.6);
      put(1, 150, 60, 30, 60, COCO_TRAFFIC_LIGHT, 0.5);
      put(2, 100, 100, 50, 100, 0, 0.95);
      const lb: Letterbox = letterboxInfo(320, 320, 320, 320);
      const outs: ModelOutput[] = [{ name: 'out', shape: [1, channels, n], data: out }];
      const b: Box | null = pickLight(outs, lb);
      expect(b !== null).assertTrue();
      expect(Math.round((b as Box).x1)).assertEqual(135);
      // 没有信号灯
      const none: Float32Array = new Float32Array(channels * n);
      expect(pickLight([{ name: 'out', shape: [1, channels, n], data: none }], lb)).assertNull();
    });

    it('boxBackToFrame', 0, () => {
      const lb: Letterbox = letterboxInfo(240, 427, 320, 320);
      const b: Box = boxToFrame(box(70, 0, 250, 320, 1), lb);
      expect(Math.round(b.x1)).assertEqual(0);
      expect(Math.round(b.x2)).assertEqual(240);
      expect(Math.round(b.y2)).assertEqual(427);
    });
  });

  describe('TrafficLight', () => {
    it('classifyColors', 0, () => {
      const f: RgbaFrame = solid(60, 20, [20, 20, 20]);
      paint(f, 2, 2, 18, 18, [250, 30, 30]);
      paint(f, 22, 2, 38, 18, [30, 230, 160]);
      paint(f, 42, 2, 58, 18, [250, 190, 20]);
      expect(classifyLight(f, 0, 0, 19, 19)).assertEqual('RED');
      expect(classifyLight(f, 20, 0, 39, 19)).assertEqual('GREEN');
      // 黄灯判断不了，不播报
      expect(classifyLight(f, 40, 0, 59, 19)).assertEqual('UNKNOWN');
      // 灯没亮（暗）
      expect(classifyLight(solid(20, 20, [60, 20, 20]), 0, 0, 19, 19)).assertEqual('UNKNOWN');
    });

    it('voteAnnouncesOnlyChanges', 0, () => {
      const v: LightVote = new LightVote();
      expect(v.update(0, 'RED')).assertNull();
      expect(v.update(200, 'RED')).assertNull();
      expect(v.update(400, 'RED')).assertEqual('RED');
      expect(v.update(600, 'RED')).assertNull();
      // 1 秒内红绿交替：判断不了，不播报
      expect(v.update(800, 'GREEN')).assertNull();
      expect(v.update(1000, 'RED')).assertNull();
      // 稳定变绿后播报绿灯
      let got: string | null = null;
      for (let t = 1200; t <= 2400 && got === null; t += 200) {
        got = v.update(t, 'GREEN');
      }
      expect(got).assertEqual('GREEN');
    });

    it('lostAfterTwoSecondsWithoutConfirm', 0, () => {
      const v: LightVote = new LightVote();
      v.update(0, 'GREEN');
      v.update(200, 'GREEN');
      expect(v.update(400, 'GREEN')).assertEqual('GREEN');
      // 变成黄灯（判断不了）：2 秒后提示看不清，不能让用户以为还是绿灯
      let lost: string | null = null;
      let t: number = 600;
      while (lost === null && t <= 4000) {
        lost = v.update(t, 'UNKNOWN');
        t += 200;
      }
      expect(lost).assertEqual('LOST');
      expect(t - 200).assertEqual(2400);
      expect(v.announced).assertEqual('UNSURE');
      // 之后一直看不到，不再重复提示
      expect(v.update(5000, 'NONE')).assertNull();
    });

    it('phrasesNeverAdvisePassing', 0, () => {
      const all: string[] = [LIGHT_RED_TEXT, LIGHT_GREEN_TEXT, LIGHT_LOST_TEXT, lightText('RED'), lightText('GREEN'),
        lightText('LOST')];
      for (const s of all) {
        expect(s.includes('通行')).assertFalse();
        expect(s.includes('可以')).assertFalse();
        expect(s.includes('请过')).assertFalse();
        expect(s.includes('走吧')).assertFalse();
      }
      expect(LIGHT_GREEN_TEXT.includes('注意来车')).assertTrue();
      expect(LIGHT_DISCLAIMER.includes('自己确认')).assertTrue();
    });
  });
}
