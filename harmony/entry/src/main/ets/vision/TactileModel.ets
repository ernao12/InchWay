// 盲道分割模型的输出 → 偏离判定（FR-H07 主方案，规划 §6.4.2）。纯逻辑，单测覆盖。
// 模型输出两个张量：检测头 [1, 4 + 类别数 + 32, N] 和原型 [1, 32, mh, mw]（转换后可能是 [1, mh, mw, 32]）。
// 解出盲道掩膜后交给 TactileCv.detectFromMask，和颜色阈值走同一套判定（形状约束、偏移阈值、时间平滑都一样）。
import { Box, decodeBoxes, decodeSegMask, headOutput, HeadOutput, Letterbox, maskToFrame, ModelOutput,
  nms } from './ModelIO';
import { CvParams, DEFAULT_CV_PARAMS, Detection, detectFromMask } from './TactileCv';

/** 候选框的分数门槛和 NMS 重叠门槛。 */
export const SEG_CONF: number = 0.4;
export const SEG_IOU: number = 0.5;

export function detectFromSegOutputs(outs: ModelOutput[], box: Letterbox, frameW: number, frameH: number,
  p: CvParams = DEFAULT_CV_PARAMS): Detection {
  const procW: number = p.width;
  const procH: number = Math.max(1, Math.round(frameH * procW / frameW));
  const det: ModelOutput | undefined = outs.find((o: ModelOutput) => o.shape.length === 3);
  const proto: ModelOutput | undefined = outs.find((o: ModelOutput) => o.shape.length === 4);
  if (det === undefined || proto === undefined) {
    return detectFromMask(new Uint8Array(procW * procH), procW, procH, p);
  }
  const head: HeadOutput = headOutput(det);
  const nc: number = head.channels - 4 - 32;
  const nhwc: boolean = proto.shape[3] === 32 && proto.shape[1] !== 32;
  const mh: number = nhwc ? proto.shape[1] : proto.shape[2];
  const mw: number = nhwc ? proto.shape[2] : proto.shape[3];
  const boxes: Box[] = nc >= 1 ? nms(decodeBoxes(head.data, head.channels, head.n, nc, SEG_CONF), SEG_IOU) : [];
  // 判定只看画面下 2/3（p.roiTop 以下）：对应的原型行以上不用算；多减一行，免得取整误差丢掉 ROI 的第一行
  const yMin: number = Math.max(0, Math.floor((box.padY + p.roiTop * box.contentH) * mh / box.inH) - 1);
  const protoMask: Uint8Array = decodeSegMask(head.data, head.n, nc, boxes, proto.data, mw, mh, box.inW, box.inH, nhwc,
    yMin);
  return detectFromMask(maskToFrame(protoMask, mw, mh, box, procW, procH), procW, procH, p);
}
