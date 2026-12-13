// 真机帧源：后置相机预览流经 ImageReceiver 取帧（NV21），每秒最多处理 5 帧，其余直接释放。
// 模拟器上有虚拟相机（S1 能力检测发现 2 个），画面是合成的，只能验证取帧链路；盲道效果用图片序列回放验证。
// 画面只在内存里处理，不上传、不保存。需要相机权限（ohos.permission.CAMERA），由页面在开始前申请。
import { common } from '@kit.AbilityKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { camera } from '@kit.CameraKit';
import { image } from '@kit.ImageKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { FrameHandler, FrameSource, VisionFrame } from './FrameSource';
import { DEFAULT_CV_PARAMS, RgbaFrame } from './TactileCv';
import { nv21ToRgba } from './Yuv';

/** 处理间隔：每秒 5 帧，和实拍视频上标定、测试时一样。 */
const FRAME_INTERVAL_MS: number = 200;
/** 预览分辨率取最接近 640×480 的（够处理用，取帧和转换都快）。 */
const WANT_W: number = 640;
const WANT_H: number = 480;

function pickProfile(profiles: camera.Profile[]): camera.Profile | undefined {
  const yuv: camera.Profile[] = profiles.filter((p: camera.Profile) =>
    p.format === camera.CameraFormat.CAMERA_FORMAT_YUV_420_SP);
  const pool: camera.Profile[] = yuv.length > 0 ? yuv : profiles;
  let best: camera.Profile | undefined = undefined;
  let bestScore: number = Number.MAX_VALUE;
  for (const p of pool) {
    const score: number = Math.abs(p.size.width * p.size.height - WANT_W * WANT_H);
    if (score < bestScore) {
      best = p;
      bestScore = score;
    }
  }
  return best;
}

export class CameraFrameSource implements FrameSource {
  private context: common.UIAbilityContext;
  private receiver: image.ImageReceiver | undefined = undefined;
  private input: camera.CameraInput | undefined = undefined;
  private output: camera.PreviewOutput | undefined = undefined;
  private session: camera.PhotoSession | undefined = undefined;
  private running: boolean = false;
  private busy: boolean = false;
  private startMs: number = 0;
  private lastMs: number = Number.NEGATIVE_INFINITY;
  private rotation: number = 90;

  constructor(context: common.UIAbilityContext) {
    this.context = context;
  }

  label(): string {
    return '相机';
  }

  async start(onFrame: FrameHandler, onEnd: () => void): Promise<boolean> {
    try {
      const mgr: camera.CameraManager = camera.getCameraManager(this.context);
      const cams: camera.CameraDevice[] = mgr.getSupportedCameras();
      const back: camera.CameraDevice | undefined = cams.find((c: camera.CameraDevice) =>
        c.cameraPosition === camera.CameraPosition.CAMERA_POSITION_BACK);
      const cam: camera.CameraDevice | undefined = back ?? (cams.length > 0 ? cams[0] : undefined);
      if (cam === undefined) {
        return false;
      }
      this.rotation = cam.cameraOrientation;
      const cap: camera.CameraOutputCapability = mgr.getSupportedOutputCapability(cam, camera.SceneMode.NORMAL_PHOTO);
      const profile: camera.Profile | undefined = pickProfile(cap.previewProfiles);
      if (profile === undefined) {
        return false;
      }
      const size: image.Size = { width: profile.size.width, height: profile.size.height };
      this.receiver = image.createImageReceiver(size, image.ImageFormat.JPEG, 8);
      const surfaceId: string = await this.receiver.getReceivingSurfaceId();
      this.output = mgr.createPreviewOutput(profile, surfaceId);
      this.input = mgr.createCameraInput(cam);
      await this.input.open();
      const session: camera.PhotoSession = mgr.createSession<camera.PhotoSession>(camera.SceneMode.NORMAL_PHOTO);
      session.beginConfig();
      session.addInput(this.input);
      session.addOutput(this.output);
      await session.commitConfig();
      await session.start();
      this.session = session;
      this.running = true;
      this.startMs = Date.now();
      this.receiver.on('imageArrival', () => {
        this.onArrival(size, onFrame);
      });
      return true;
    } catch (e) {
      const err: BusinessError = e as BusinessError;
      hilog.warn(0x0001, 'INCHWAY', 'camera start failed: %{public}d %{public}s', err.code, err.message);
      this.stop();
      return false;
    }
  }

  stop(): void {
    this.running = false;
    try {
      this.receiver?.off('imageArrival');
    } catch (e) {
      // 没有注册过时会报错，忽略
    }
    const session: camera.PhotoSession | undefined = this.session;
    const input: camera.CameraInput | undefined = this.input;
    const output: camera.PreviewOutput | undefined = this.output;
    const receiver: image.ImageReceiver | undefined = this.receiver;
    this.session = undefined;
    this.input = undefined;
    this.output = undefined;
    this.receiver = undefined;
    // 按会话 → 输入 → 输出 → 接收器的顺序释放，每一步失败都不影响后面
    const release = async (): Promise<void> => {
      try {
        await session?.stop();
        await session?.release();
      } catch (e) {
        hilog.warn(0x0001, 'INCHWAY', 'camera session release failed');
      }
      try {
        await input?.close();
        await output?.release();
        await receiver?.release();
      } catch (e) {
        hilog.warn(0x0001, 'INCHWAY', 'camera io release failed');
      }
    };
    release();
  }

  /** 每来一帧都要读出并释放，否则接收队列会满；只有到了处理间隔、上一帧处理完时才转换和回调。 */
  private onArrival(size: image.Size, onFrame: FrameHandler): void {
    const recv: image.ImageReceiver | undefined = this.receiver;
    if (recv === undefined) {
      return;
    }
    recv.readNextImage().then((img: image.Image) => {
      const now: number = Date.now();
      if (!this.running || this.busy || now - this.lastMs < FRAME_INTERVAL_MS) {
        img.release();
        return;
      }
      this.busy = true;
      this.lastMs = now;
      let released: boolean = false;
      img.getComponent(image.ComponentType.JPEG).then((comp: image.Component) => {
        // 预览流经 ImageReceiver 拿到的是 NV21 数据（分量类型标的是 JPEG）；先转换（复制）再释放
        const rgba: RgbaFrame = nv21ToRgba(new Uint8Array(comp.byteBuffer), size.width, size.height,
          comp.rowStride, this.rotation, DEFAULT_CV_PARAMS.width);
        released = true;
        img.release();
        const opts: image.InitializationOptions = {
          size: { width: rgba.width, height: rgba.height },
          srcPixelFormat: image.PixelMapFormat.RGBA_8888,
          pixelFormat: image.PixelMapFormat.RGBA_8888
        };
        return image.createPixelMap(rgba.data.buffer.slice(0), opts).then((pm: image.PixelMap): Promise<void> => {
          const f: VisionFrame = { rgba: rgba, pixelMap: pm, timeMs: now - this.startMs };
          if (this.running) {
            // 等这一帧处理完（可能要推理）才放下一帧进来
            return onFrame(f);
          }
          pm.release();
          return Promise.resolve();
        });
      }).catch((e: BusinessError) => {
        if (!released) {
          img.release();
        }
        hilog.warn(0x0001, 'INCHWAY', 'camera frame failed: %{public}s', e.message);
      }).finally(() => {
        this.busy = false;
      });
    }).catch((e: BusinessError) => {
      hilog.warn(0x0001, 'INCHWAY', 'readNextImage failed: %{public}s', e.message);
    });
  }
}
