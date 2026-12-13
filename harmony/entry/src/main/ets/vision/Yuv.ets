// 相机预览帧 NV21（YUV 4:2:0，Y 平面 + VU 交错平面）→ RGBA，同时缩到处理宽度、按相机安装角度转成竖屏。纯逻辑，单测覆盖。
// 预览流本来就要缩到 120 像素宽处理，所以直接按目标像素取最近的源像素，不先转整张图。
import { RgbaFrame } from './TactileCv';

function clamp255(v: number): number {
  return v < 0 ? 0 : v > 255 ? 255 : Math.round(v);
}

/**
 * @param data NV21 数据：前 rowStride × height 字节是 Y，后面是 VU 交错（每 2×2 像素一对）
 * @param width 源图宽（传感器方向）
 * @param height 源图高
 * @param rowStride 每行字节数（≥ width）
 * @param rotation 画面要顺时针转多少度才是正的（相机的 cameraOrientation：0、90、180、270）
 * @param outWidth 输出宽度，高度按转正后的比例算
 */
export function nv21ToRgba(data: Uint8Array, width: number, height: number, rowStride: number, rotation: number,
  outWidth: number): RgbaFrame {
  const rot: number = ((rotation % 360) + 360) % 360;
  const swap: boolean = rot === 90 || rot === 270;
  const uprightW: number = swap ? height : width;
  const uprightH: number = swap ? width : height;
  const outHeight: number = Math.max(1, Math.round(uprightH * outWidth / uprightW));
  const out: Uint8Array = new Uint8Array(outWidth * outHeight * 4);
  const uvBase: number = rowStride * height;
  for (let oy = 0; oy < outHeight; oy++) {
    const uy: number = Math.min(uprightH - 1, Math.floor((oy + 0.5) * uprightH / outHeight));
    for (let ox = 0; ox < outWidth; ox++) {
      const ux: number = Math.min(uprightW - 1, Math.floor((ox + 0.5) * uprightW / outWidth));
      // 转正后的 (ux, uy) 对应传感器方向的 (x, y)
      let x: number = ux;
      let y: number = uy;
      if (rot === 90) {
        x = uy;
        y = height - 1 - ux;
      } else if (rot === 180) {
        x = width - 1 - ux;
        y = height - 1 - uy;
      } else if (rot === 270) {
        x = width - 1 - uy;
        y = ux;
      }
      const yv: number = data[y * rowStride + x];
      const uvi: number = uvBase + (y >> 1) * rowStride + (x & ~1);
      const v: number = data[uvi] - 128;
      const u: number = data[uvi + 1] - 128;
      const o: number = (oy * outWidth + ox) * 4;
      out[o] = clamp255(yv + 1.402 * v);
      out[o + 1] = clamp255(yv - 0.344 * u - 0.714 * v);
      out[o + 2] = clamp255(yv + 1.772 * u);
      out[o + 3] = 255;
    }
  }
  const frame: RgbaFrame = { data: out, width: outWidth, height: outHeight, stride: outWidth * 4 };
  return frame;
}
