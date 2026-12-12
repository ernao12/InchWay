// 盲道引导（FR-H07，规划 §6.4）：相机或回放帧 → 盲道掩膜（分割模型，或颜色阈值兜底）→ 同一套几何判定
// → 时间平滑（DriftSmoother）→ 偏左、偏右、没看到盲道时用语音 + 振动提示，回到盲道上轻振一下。
// rawfile/models/ 里有分割模型时可以选用；没有或加载失败时用颜色阈值。统计每帧耗时，用于止损闸门（≤ 150 毫秒）。
// 模拟器上用实拍视频导出的图片序列回放，算法和交互与真机一致。提示只是辅助，不能代替盲杖；画面不上传、不保存。
import { abilityAccessCtrl, common, Permissions } from '@kit.AbilityKit';
import { image } from '@kit.ImageKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { driftText, PATTERN_CONFIRM, PATTERN_DRIFT, PATTERN_LOST, TACTILE_DISCLAIMER } from '../alert/Phrases';
import { appContext } from '../common/AppContext';
import { AppSettings } from '../common/AppSettings';
import { ChoiceButton } from '../components/ChoiceButton';
import { Palette } from '../components/Palette';
import { Haptics } from '../feedback/Haptics';
import { Speaker } from '../feedback/Speaker';
import { CameraFrameSource } from '../vision/CameraFrameSource';
import { DriftSmoother } from '../vision/DriftSmoother';
import { ClipInfo, FrameSource, ImageSequenceFrameSource, listClips, VisionFrame } from '../vision/FrameSource';
import { ModelInput, ModelOutput, toModelInput } from '../vision/ModelIO';
import { MsliteModel, TACTILE_MODEL } from '../vision/MsliteModel';
import { Detection, detect, DriftState } from '../vision/TactileCv';
import { detectFromSegOutputs } from '../vision/TactileModel';

const CAMERA_PERMISSIONS: Permissions[] = ['ohos.permission.CAMERA'];
/** 选“相机”时的选项值；其余选项值是片段目录。 */
const CAMERA: string = 'camera';

function stateLabel(s: DriftState): string {
  switch (s) {
    case 'LEFT':
      return '偏左了（盲道在右边）';
    case 'RIGHT':
      return '偏右了（盲道在左边）';
    case 'LOST':
      return '没看到盲道';
    default:
      return '在盲道上';
  }
}

function stateColor(s: DriftState): string {
  if (s === 'CENTER') {
    return Palette.SUCCESS;
  }
  return s === 'LOST' ? Palette.TEXT_SECONDARY : Palette.DANGER;
}

@Entry
@Component
struct TactileGuide {
  @State running: boolean = false;
  @State clips: ClipInfo[] = [];
  @State choice: string = CAMERA;
  @State shown: DriftState = 'CENTER';
  @State frameText: string = '还没开始';
  @State lastPrompt: string = '';
  @State statsText: string = '';
  @State errorText: string = '';
  @State preview: image.PixelMap | undefined = undefined;
  @State aspect: number = 0.5625;
  /** rawfile 里有分割模型、系统支持 MindSpore Lite。 */
  @State modelAvailable: boolean = false;
  @State useModel: boolean = false;

  private source: FrameSource | undefined = undefined;
  private model: MsliteModel | null = null;
  /** 这一轮实际用的识别方式（模型加载失败时退回颜色）。 */
  private methodLabel: string = '颜色';
  private smoother: DriftSmoother = new DriftSmoother();
  private speaker: Speaker = new Speaker();
  private haptics: Haptics = new Haptics();
  private retired: image.PixelMap | undefined = undefined;
  private frames: number = 0;
  private totalMs: number = 0;
  /** 模型路线这一帧的“前处理|推理|后处理”毫秒数，颜色路线为空。 */
  private stageMs: string = '';
  private prompts: number = 0;
  private canvasReady: boolean = false;
  private canvasSettings: RenderingContextSettings = new RenderingContextSettings(true);
  private canvas: CanvasRenderingContext2D = new CanvasRenderingContext2D(this.canvasSettings);

  aboutToAppear(): void {
    this.speaker.init();
    AppSettings.load(appContext());
    this.clips = listClips(appContext());
    // 模拟器上默认选第一个回放片段；没有导出片段时只能用相机
    this.choice = this.clips.length > 0 ? this.clips[0].dir : CAMERA;
    this.modelAvailable = MsliteModel.available(appContext(), TACTILE_MODEL);
    this.useModel = this.modelAvailable;
  }

  aboutToDisappear(): void {
    this.stop(false);
    this.speaker.shutdown();
  }

  private context(): common.UIAbilityContext {
    return appContext();
  }

  private async start(): Promise<void> {
    this.errorText = '';
    let source: FrameSource;
    if (this.choice === CAMERA) {
      if (!(await this.requestCamera())) {
        this.errorText = '没有相机权限；模拟器上可以选回放片段';
        return;
      }
      source = new CameraFrameSource(this.context());
    } else {
      const clip: ClipInfo | undefined = this.clips.find((c: ClipInfo) => c.dir === this.choice);
      if (clip === undefined) {
        this.errorText = '找不到回放片段';
        return;
      }
      source = new ImageSequenceFrameSource(this.context(), clip);
    }
    if (this.useModel && this.model === null) {
      this.model = await MsliteModel.load(this.context(), TACTILE_MODEL);
      if (this.model === null) {
        this.errorText = '分割模型加载失败，这次改用颜色识别（只认黄色盲道）';
      }
    }
    this.methodLabel = this.useModel && this.model !== null ? '分割模型' : '颜色';
    this.smoother.reset();
    this.frames = 0;
    this.totalMs = 0;
    this.prompts = 0;
    this.lastPrompt = '';
    this.shown = 'CENTER';
    this.source = source;
    const ok: boolean = await source.start((f: VisionFrame) => this.onFrame(f), () => this.onEnd());
    if (!ok) {
      this.source = undefined;
      this.errorText = this.choice === CAMERA ? '相机打不开；模拟器上可以选回放片段' : '回放片段读不出来';
      return;
    }
    this.running = true;
    this.frameText = `正在取帧：${source.label()}`;
    this.speaker.speak(TACTILE_DISCLAIMER);
  }

  private stop(announce: boolean): void {
    this.source?.stop();
    this.source = undefined;
    if (this.running && announce) {
      this.speaker.speak('盲道引导结束');
    }
    this.running = false;
    // 预览区随 running 一起销毁，下次开始时画布重新 onReady
    this.canvasReady = false;
    this.preview?.release();
    this.preview = undefined;
    this.retired?.release();
    this.retired = undefined;
  }

  private onEnd(): void {
    // 统计数字在下面一行单独显示，这里不再重复
    this.frameText = '回放结束';
    this.stop(false);
    this.speaker.speak('回放结束');
  }

  private async requestCamera(): Promise<boolean> {
    try {
      const atManager: abilityAccessCtrl.AtManager = abilityAccessCtrl.createAtManager();
      const result = await atManager.requestPermissionsFromUser(this.context(), CAMERA_PERMISSIONS);
      return result.authResults.every((r: number) => r === 0);
    } catch (e) {
      return false;
    }
  }

  /** 一帧的盲道判定：有模型时分割，否则颜色阈值。模型路线把前处理、推理、后处理的耗时记进 stageMs（写日志用）。 */
  private async judge(f: VisionFrame): Promise<Detection> {
    if (this.methodLabel === '分割模型' && this.model !== null) {
      const t0: number = Date.now();
      const input: ModelInput = toModelInput(f.rgba, this.model.inputW(), this.model.inputH(), this.model.nchw());
      const t1: number = Date.now();
      const outs: ModelOutput[] = await this.model.run(input.data);
      const t2: number = Date.now();
      const d: Detection = detectFromSegOutputs(outs, input.box, f.rgba.width, f.rgba.height);
      this.stageMs = `${t1 - t0}|${t2 - t1}|${Date.now() - t2}`;
      return d;
    }
    this.stageMs = '';
    return detect(f.rgba);
  }

  private async onFrame(f: VisionFrame): Promise<void> {
    const t0: number = Date.now();
    const d: Detection = await this.judge(f);
    const ms: number = Date.now() - t0;
    this.frames++;
    this.totalMs += ms;
    const before: DriftState = this.smoother.state;
    const prompt: DriftState | null = this.smoother.update(f.timeMs, d.state);
    if (prompt !== null) {
      this.prompts++;
      this.lastPrompt = driftText(prompt);
      this.speaker.speak(this.lastPrompt);
      this.haptics.play(prompt === 'LOST' ? PATTERN_LOST : PATTERN_DRIFT);
    } else if ((before === 'LEFT' || before === 'RIGHT') && this.smoother.state === 'CENTER') {
      this.haptics.play(PATTERN_CONFIRM);
    }
    this.shown = this.smoother.state;
    this.frameText = `第 ${(f.timeMs / 1000).toFixed(1)} 秒，本帧：${stateLabel(d.state)}，偏移 ${d.offset.toFixed(2)}`;
    this.statsText = `${this.methodLabel}：已处理 ${this.frames} 帧，平均每帧 ${(this.totalMs / this.frames).toFixed(1)} 毫秒，`
      + `提示 ${this.prompts} 次`;
    // 逐帧结果写日志，和 Python 版（eval_field.py replay）对照；模型路线另附前处理|推理|后处理的毫秒数
    hilog.info(0x0001, 'INCHWAY_TACTILE', '%{public}d|%{public}s|%{public}s|%{public}s|%{public}d|%{public}s',
      f.timeMs, d.state, d.offset.toFixed(3), prompt ?? '', ms, this.stageMs);
    if (f.pixelMap !== undefined) {
      this.aspect = f.rgba.width / f.rgba.height;
      // 上一帧可能还在显示，晚一帧再释放
      this.retired?.release();
      this.retired = this.preview;
      this.preview = f.pixelMap;
    }
    this.drawOverlay(d);
  }

  /** 在预览上画出处理区域的上边界、画面中线和拟合出的盲道走向。 */
  private drawOverlay(d: Detection): void {
    if (!this.canvasReady) {
      return;
    }
    const w: number = this.canvas.width;
    const h: number = this.canvas.height;
    this.canvas.clearRect(0, 0, w, h);
    const sx: number = w / d.width;
    const sy: number = h / d.height;
    const topRow: number = Math.floor(d.height / 3);
    this.canvas.lineWidth = 2;
    this.canvas.setLineDash([6, 4]);
    this.canvas.strokeStyle = '#FFD400';
    this.canvas.beginPath();
    this.canvas.moveTo(0, topRow * sy);
    this.canvas.lineTo(w, topRow * sy);
    this.canvas.stroke();
    this.canvas.strokeStyle = 'rgba(255,255,255,0.7)';
    this.canvas.beginPath();
    this.canvas.moveTo(w / 2, topRow * sy);
    this.canvas.lineTo(w / 2, h);
    this.canvas.stroke();
    this.canvas.setLineDash([]);
    if (d.state === 'LOST') {
      return;
    }
    const bottomRow: number = d.height - 1;
    this.canvas.lineWidth = 5;
    this.canvas.strokeStyle = d.state === 'CENTER' ? '#22C55E' : '#EF4444';
    this.canvas.beginPath();
    this.canvas.moveTo((d.a * bottomRow + d.b) * sx, bottomRow * sy);
    this.canvas.lineTo((d.a * topRow + d.b) * sx, topRow * sy);
    this.canvas.stroke();
  }

  build() {
    Scroll() {
      Column({ space: 16 }) {
        Row() {
          Button('返回')
            .height(48)
            .fontSize(18)
            .backgroundColor(Palette.SURFACE)
            .fontColor(Palette.TEXT)
            .accessibilityText('返回首页')
            .onClick(() => {
              this.getUIContext().getRouter().back();
            })
          Text('盲道引导')
            .fontSize(24)
            .fontWeight(FontWeight.Bold)
            .margin({ left: 12 })
        }
        .width('100%')

        Column({ space: 6 }) {
          Text(this.running ? stateLabel(this.shown) : '还没开始')
            .fontSize(30)
            .fontWeight(FontWeight.Bold)
            .fontColor(this.running ? stateColor(this.shown) : Palette.TEXT)
            .width('100%')
          if (this.lastPrompt.length > 0) {
            Text(`最近一次提示：${this.lastPrompt}`)
              .fontSize(18)
              .width('100%')
          }
        }
        .width('100%')
        .padding(16)
        .borderRadius(16)
        .backgroundColor(Palette.SURFACE)
        .accessibilityGroup(true)
        .accessibilityText(this.running ? `${stateLabel(this.shown)}。${this.lastPrompt}` : '盲道引导还没开始')

        Button(this.running ? '结束引导' : '开始引导')
          .width('100%')
          .height(96)
          .fontSize(30)
          .fontWeight(FontWeight.Bold)
          .backgroundColor(this.running ? Palette.DANGER : Palette.TACTILE)
          .accessibilityText(this.running ? '结束盲道引导' : '开始盲道引导')
          .accessibilityDescription(this.running ? '' : '用相机识别前方的黄色盲道，走偏时用语音和振动提醒')
          .onClick(() => {
            if (this.running) {
              this.stop(true);
            } else {
              this.start();
            }
          })

        if (!this.running) {
          Column({ space: 8 }) {
            Text('画面来源')
              .fontSize(16)
              .fontColor(Palette.TEXT_SECONDARY)
              .width('100%')
            ChoiceButton({
              text: '相机（真机）', selected: this.choice === CAMERA, buttonHeight: 56, onTap: () => {
                this.choice = CAMERA;
              }
            })
            ForEach(this.clips, (c: ClipInfo) => {
              ChoiceButton({
                text: `回放：${c.title}`, selected: this.choice === c.dir, buttonHeight: 56, onTap: () => {
                  this.choice = c.dir;
                }
              })
            }, (c: ClipInfo) => c.dir)
            if (this.clips.length === 0) {
              Text('没有回放片段：在电脑上运行 ml/tactile/eval_field.py export 导出实拍视频片段后重新编译（见 ml/tactile/README.md）')
                .fontSize(14)
                .fontColor(Palette.TEXT_SECONDARY)
                .width('100%')
            }
            Text('识别方式')
              .fontSize(16)
              .fontColor(Palette.TEXT_SECONDARY)
              .width('100%')
              .margin({ top: 8 })
            if (this.modelAvailable) {
              Row({ space: 8 }) {
                ChoiceButton({
                  text: '分割模型', selected: this.useModel, buttonHeight: 56, onTap: () => {
                    this.useModel = true;
                  }
                })
                  .layoutWeight(1)
                ChoiceButton({
                  text: '颜色（兜底）', selected: !this.useModel, buttonHeight: 56, onTap: () => {
                    this.useModel = false;
                  }
                })
                  .layoutWeight(1)
              }
              .width('100%')
            } else {
              Text('没有分割模型，用颜色识别：只认黄色盲道。模型训练好后放进 rawfile/models/ 再编译')
                .fontSize(14)
                .fontColor(Palette.TEXT_SECONDARY)
                .width('100%')
            }
          }
          .width('100%')
        }

        if (this.running && this.preview !== undefined) {
          Stack() {
            Image(this.preview)
              .width('100%')
              .height('100%')
              .objectFit(ImageFit.Fill)
            Canvas(this.canvas)
              .width('100%')
              .height('100%')
              .onReady(() => {
                this.canvasReady = true;
              })
          }
          .width('60%')
          .aspectRatio(this.aspect)
          .borderRadius(12)
          .clip(true)
          .accessibilityLevel('no')
        }

        Text(this.frameText)
          .fontSize(15)
          .fontColor(Palette.TEXT_SECONDARY)
          .width('100%')
        if (this.statsText.length > 0) {
          Text(this.statsText)
            .fontSize(15)
            .fontColor(Palette.TEXT_SECONDARY)
            .width('100%')
        }
        Text(this.useModel && this.modelAvailable
          ? '提示只是辅助：请继续使用盲杖，注意行人和车辆。盲道被遮挡、磨损或光线很暗时可能认不出。画面只在手机上处理，不上传、不保存'
          : '提示只是辅助：请继续使用盲杖，注意行人和车辆。只认黄色盲道，米色、灰色盲道和光线暗时容易认不出。画面只在手机上处理，不上传、不保存')
          .fontSize(15)
          .fontColor(Palette.TEXT_SECONDARY)
          .width('100%')
        if (this.errorText.length > 0) {
          Text(this.errorText)
            .fontSize(16)
            .fontColor(Palette.ERROR)
            .width('100%')
        }
      }
      .width('92%')
      .padding({ top: 16, bottom: 32 })
    }
    .width('100%')
    .height('100%')
    .align(Alignment.Top)
    .backgroundColor(Palette.PAGE)
  }
}
