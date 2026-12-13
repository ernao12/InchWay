// 帧源抽象（规划 §6.4.1）：真机用相机预览流，模拟器用 rawfile 里的图片序列回放实拍视频，算法和交互完全一致。
// 图片序列由 ml/tactile/eval_field.py export 从实拍视频导出到 rawfile/tactile/<片段>/（f0000.jpg… + meta.json），
// 实拍视频和导出的帧都只在本机，不入库（铁律 8）。画面只在内存里处理，不上传、不保存。
import { common } from '@kit.AbilityKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { image } from '@kit.ImageKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { util } from '@kit.ArkTS';
import { RgbaFrame } from './TactileCv';

export const CLIPS_DIR: string = 'tactile';

export interface VisionFrame {
  rgba: RgbaFrame;
  /** 界面显示用；调用方用完要 release。 */
  pixelMap: image.PixelMap | undefined;
  /** 帧的时间（毫秒）：回放时是片段内的时间，相机是从开始取帧起算的时间。 */
  timeMs: number;
}

/** 处理一帧（检测可能要调用模型推理，所以是异步的）；帧源等它处理完再给下一帧。 */
export type FrameHandler = (f: VisionFrame) => Promise<void>;

export interface FrameSource {
  label(): string;
  /** 开始取帧；失败（没有片段、相机打不开等）返回 false。 */
  start(onFrame: FrameHandler, onEnd: () => void): Promise<boolean>;
  stop(): void;
}

/** 一个回放片段（rawfile/tactile/<dir>/meta.json）。 */
export interface ClipInfo {
  dir: string;
  title: string;
  fps: number;
  frames: number;
}

interface ClipMeta {
  title: string;
  fps: number;
  frames: number;
}

/** 读 rawfile 里的 JSON；文件不存在或格式不对时抛出带路径的错误。 */
function readJson(context: common.Context, path: string): Object {
  try {
    const raw: Uint8Array = context.resourceManager.getRawFileContentSync(path);
    return JSON.parse(util.TextDecoder.create('utf-8').decodeToString(raw)) as Object;
  } catch (e) {
    throw new Error(`读不出 ${path}`);
  }
}

/** 列出 rawfile/tactile 下导出的回放片段；没有时返回空数组。 */
export function listClips(context: common.Context, dir: string = CLIPS_DIR): ClipInfo[] {
  const clips: ClipInfo[] = [];
  let names: string[] = [];
  try {
    names = context.resourceManager.getRawFileListSync(dir);
  } catch (e) {
    return clips;
  }
  names.sort().forEach((name: string) => {
    try {
      const meta: ClipMeta = readJson(context, `${dir}/${name}/meta.json`) as ClipMeta;
      const clip: ClipInfo = { dir: `${dir}/${name}`, title: meta.title, fps: meta.fps, frames: meta.frames };
      clips.push(clip);
    } catch (e) {
      // 不是片段目录（没有 meta.json），跳过
    }
  });
  return clips;
}

/** 解码一张 rawfile 里的 JPEG，得到 RGBA 像素和显示用的 PixelMap。 */
async function decodeRawJpeg(context: common.Context, path: string, timeMs: number): Promise<VisionFrame> {
  let bytes: Uint8Array;
  try {
    bytes = await context.resourceManager.getRawFileContent(path);
  } catch (e) {
    throw new Error(`读不出 ${path}`);
  }
  const buf: ArrayBuffer = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
  const src: image.ImageSource = image.createImageSource(buf);
  try {
    const opts: image.DecodingOptions = { desiredPixelFormat: image.PixelMapFormat.RGBA_8888 };
    const pm: image.PixelMap = await src.createPixelMap(opts);
    const info: image.ImageInfo = await pm.getImageInfo();
    const pixels: ArrayBuffer = new ArrayBuffer(pm.getPixelBytesNumber());
    await pm.readPixelsToBuffer(pixels);
    const rgba: RgbaFrame = {
      data: new Uint8Array(pixels),
      width: info.size.width,
      height: info.size.height,
      stride: pm.getBytesNumberPerRow()
    };
    const frame: VisionFrame = { rgba: rgba, pixelMap: pm, timeMs: timeMs };
    return frame;
  } finally {
    src.release();
  }
}

/** 模拟器帧源：按片段的帧率逐张回放图片序列，时间戳按帧序号算（解码慢时顺延，不丢帧，结果可复现）。 */
export class ImageSequenceFrameSource implements FrameSource {
  private context: common.Context;
  private clip: ClipInfo;
  private names: string[] = [];
  private timer: number = -1;
  private index: number = 0;
  private busy: boolean = false;

  constructor(context: common.Context, clip: ClipInfo) {
    this.context = context;
    this.clip = clip;
  }

  label(): string {
    return `回放：${this.clip.title}`;
  }

  async start(onFrame: FrameHandler, onEnd: () => void): Promise<boolean> {
    try {
      this.names = this.context.resourceManager.getRawFileListSync(this.clip.dir)
        .filter((n: string) => n.endsWith('.jpg'))
        .sort();
    } catch (e) {
      return false;
    }
    if (this.names.length === 0) {
      return false;
    }
    this.index = 0;
    this.timer = setInterval(() => {
      this.tick(onFrame, onEnd);
    }, Math.round(1000 / this.clip.fps));
    return true;
  }

  stop(): void {
    if (this.timer >= 0) {
      clearInterval(this.timer);
      this.timer = -1;
    }
  }

  private async tick(onFrame: FrameHandler, onEnd: () => void): Promise<void> {
    if (this.busy || this.timer < 0) {
      return;
    }
    if (this.index >= this.names.length) {
      this.stop();
      onEnd();
      return;
    }
    this.busy = true;
    const i: number = this.index;
    try {
      const f: VisionFrame = await decodeRawJpeg(this.context, `${this.clip.dir}/${this.names[i]}`,
        Math.round(i * 1000 / this.clip.fps));
      if (this.timer >= 0) {
        await onFrame(f);
      } else {
        f.pixelMap?.release();
      }
    } catch (e) {
      const err: BusinessError = e as BusinessError;
      hilog.warn(0x0001, 'INCHWAY', 'decode frame %{public}d failed: %{public}s', i, err.message);
    } finally {
      this.index = i + 1;
      this.busy = false;
    }
  }
}
