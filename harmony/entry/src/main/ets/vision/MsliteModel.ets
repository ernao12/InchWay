// MindSpore Lite 推理封装（规划 §6.4）：从 rawfile/models/ 读 .ms 模型，用 CPU 推理（模拟器只有 CPU，见 S1 能力检测）。
// 模型文件不入库（铁律 8）：由 ml/ 下的脚本训练、导出 ONNX，再用 MindSpore Lite 的 converter_lite 转成 .ms 放进来。
// 转换工具可能把输入改成 NHWC，所以按输入张量的形状判断布局：[1, 3, H, W] 是 NCHW，[1, H, W, 3] 是 NHWC。
import { common } from '@kit.AbilityKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { mindSporeLite } from '@kit.MindSporeLiteKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { ModelOutput } from './ModelIO';

export const MODELS_DIR: string = 'models';
/** 盲道分割模型（FR-H07）和红绿灯检测模型（FR-H08）的文件名。 */
export const TACTILE_MODEL: string = 'tactile_seg.ms';
export const TRAFFIC_MODEL: string = 'traffic_det.ms';
/** 推理线程数：模拟器上盲道分割模型（320×192）2 线程推理约 155 毫秒，4 线程约 100 毫秒（12-11 实测）。 */
const THREADS: number = 4;


export class MsliteModel {
  private model: mindSporeLite.Model;
  readonly inputShape: number[];

  constructor(model: mindSporeLite.Model, inputShape: number[]) {
    this.model = model;
    this.inputShape = inputShape;
  }

  /** rawfile/models/ 里有没有这个模型，以及系统支不支持 MindSpore Lite。 */
  static available(context: common.Context, name: string): boolean {
    if (!canIUse('SystemCapability.AI.MindSporeLite')) {
      return false;
    }
    try {
      return context.resourceManager.getRawFileListSync(MODELS_DIR).includes(name);
    } catch (e) {
      return false;
    }
  }

  /** 加载模型；失败返回 null（页面改用传统视觉或提示模型不可用）。 */
  static async load(context: common.Context, name: string): Promise<MsliteModel | null> {
    try {
      const bytes: Uint8Array = await context.resourceManager.getRawFileContent(`${MODELS_DIR}/${name}`);
      const buf: ArrayBuffer = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
      const ctx: mindSporeLite.Context = { target: ['cpu'], cpu: { threadNum: THREADS, precisionMode: 'enforce_fp32' } };
      const model: mindSporeLite.Model = await mindSporeLite.loadModelFromBuffer(buf, ctx);
      const inputs: mindSporeLite.MSTensor[] = model.getInputs();
      if (inputs.length === 0) {
        return null;
      }
      return new MsliteModel(model, inputs[0].shape);
    } catch (e) {
      const err: BusinessError = e as BusinessError;
      hilog.warn(0x0001, 'INCHWAY', 'load model %{public}s failed: %{public}d %{public}s', name, err.code, err.message);
      return null;
    }
  }

  nchw(): boolean {
    return this.inputShape.length === 4 && this.inputShape[1] === 3;
  }

  inputW(): number {
    return this.nchw() ? this.inputShape[3] : this.inputShape[2];
  }

  inputH(): number {
    return this.nchw() ? this.inputShape[2] : this.inputShape[1];
  }

  /** 推理一次；输入已经按 nchw() 的布局排好、归一化到 0–1。 */
  async run(input: Float32Array): Promise<ModelOutput[]> {
    const inputs: mindSporeLite.MSTensor[] = this.model.getInputs();
    inputs[0].setData(input.buffer);
    const outs: mindSporeLite.MSTensor[] = await this.model.predict(inputs);
    return outs.map((t: mindSporeLite.MSTensor) => {
      const o: ModelOutput = { name: t.name, shape: t.shape, data: new Float32Array(t.getData()) };
      return o;
    });
  }
}
