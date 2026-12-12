// 红绿灯辅助（FR-H08，规划 §6.4.3）：相机或回放帧 → 检测模型找信号灯 → 框里判灯色 → 1 秒投票 → 只在灯色变化时播报。
// 安全规则（SRS SAF-01）：永远不说“可以通行”；判断不了不播报；播报过灯色后 2 秒没再确认到同一颜色就说“看不清信号灯了”；
// 第一次使用先念免责声明，用户按“我知道了”确认后才能开始；画面不上传，判定只写本机日志。
// 没有检测模型（rawfile/models/traffic_det.ms）时不能开始：只靠颜色找灯，太容易把车尾灯、招牌当成信号灯。
import { abilityAccessCtrl, common, Permissions } from '@kit.AbilityKit';
import { image } from '@kit.ImageKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import {
  LIGHT_DISCLAIMER,
  lightText,
  PATTERN_LIGHT_GREEN,
  PATTERN_LIGHT_LOST,
  PATTERN_LIGHT_RED
} from '../alert/Phrases';
import { appContext } from '../common/AppContext';
import { AppSettings } from '../common/AppSettings';
import { ChoiceButton } from '../components/ChoiceButton';
import { Palette } from '../components/Palette';
import { Haptics } from '../feedback/Haptics';
import { Speaker } from '../feedback/Speaker';
import { CameraFrameSource } from '../vision/CameraFrameSource';
import { ClipInfo, FrameSource, ImageSequenceFrameSource, listClips, VisionFrame } from '../vision/FrameSource';
import { Box, ModelInput, toModelInput } from '../vision/ModelIO';
import { MsliteModel, TRAFFIC_MODEL } from '../vision/MsliteModel';
import { classifyLight, LightAnnounce, LightObs, LightVote, pickLight } from '../vision/TrafficLight';

const CAMERA_PERMISSIONS: Permissions[] = ['ohos.permission.CAMERA'];
const CAMERA: string = 'camera';
/** 路口回放片段放在 rawfile/traffic/，也可以用盲道片段里拍到路口的部分。 */
const TRAFFIC_CLIPS: string = 'traffic';

function shownLabel(s: string): string {
  if (s === 'RED') {
    return '红灯（仅供参考）';
  }
  return s === 'GREEN' ? '绿灯（仅供参考），注意来车' : '没有确定的灯色';
}

/** 单帧观测的中文（界面上显示，读屏也念这个）。 */
function obsLabel(o: LightObs): string {
  if (o === 'RED') {
    return '红灯';
  }
  if (o === 'GREEN') {
    return '绿灯';
  }
  return o === 'UNKNOWN' ? '判断不了' : '没看到信号灯';
}

function shownColor(s: string): string {
  if (s === 'RED') {
    return Palette.DANGER;
  }
  return s === 'GREEN' ? Palette.SUCCESS : Palette.TEXT_SECONDARY;
}

@Entry
@Component
struct TrafficLight {
  @State running: boolean = false;
  @State accepted: boolean = false;
  @State modelAvailable: boolean = false;
  @State clips: ClipInfo[] = [];
  @State choice: string = CAMERA;
  @State shown: string = 'UNSURE';
  @State lastText: string = '';
  @State frameText: string = '还没开始';
  @State statsText: string = '';
  @State errorText: string = '';
  @State preview: image.PixelMap | undefined = undefined;
  @State aspect: number = 0.5625;

  private settings: AppSettings = new AppSettings();
  private model: MsliteModel | null = null;
  private source: FrameSource | undefined = undefined;
  private vote: LightVote = new LightVote();
  private speaker: Speaker = new Speaker();
  private haptics: Haptics = new Haptics();
  private retired: image.PixelMap | undefined = undefined;
  private frames: number = 0;
  private totalMs: number = 0;
  private canvasReady: boolean = false;
  private canvasSettings: RenderingContextSettings = new RenderingContextSettings(true);
  private canvas: CanvasRenderingContext2D = new CanvasRenderingContext2D(this.canvasSettings);

  async aboutToAppear(): Promise<void> {
    await this.speaker.init();
    this.clips = listClips(appContext(), TRAFFIC_CLIPS).concat(listClips(appContext()));
    this.choice = this.clips.length > 0 ? this.clips[0].dir : CAMERA;
    this.modelAvailable = MsliteModel.available(appContext(), TRAFFIC_MODEL);
    this.settings = await AppSettings.load(appContext());
    this.accepted = this.settings.lightDisclaimerAccepted;
    if (!this.accepted) {
      this.speaker.speak(LIGHT_DISCLAIMER);
    }
  }

  aboutToDisappear(): void {
    this.stop(false);
    this.speaker.shutdown();
  }

  private context(): common.UIAbilityContext {
    return appContext();
  }

  private async accept(): Promise<void> {
    this.settings.lightDisclaimerAccepted = true;
    await this.settings.save();
    this.accepted = true;
    this.speaker.speak('已确认，可以开始红绿灯辅助');
  }

  private async start(): Promise<void> {
    this.errorText = '';
    if (!this.accepted) {
      this.speaker.speak(LIGHT_DISCLAIMER);
      return;
    }
    if (!this.modelAvailable) {
      this.errorText = '还没有红绿灯检测模型，暂时不能使用';
      this.speaker.speak(this.errorText);
      return;
    }
    if (this.model === null) {
      this.model = await MsliteModel.load(this.context(), TRAFFIC_MODEL);
      if (this.model === null) {
        this.errorText = '红绿灯检测模型加载失败，暂时不能使用';
        this.speaker.speak(this.errorText);
        return;
      }
    }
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
    this.vote.reset();
    this.frames = 0;
    this.totalMs = 0;
    this.shown = 'UNSURE';
    this.lastText = '';
    this.source = source;
    const ok: boolean = await source.start((f: VisionFrame) => this.onFrame(f), () => this.onEnd());
    if (!ok) {
      this.source = undefined;
      this.errorText = this.choice === CAMERA ? '相机打不开；模拟器上可以选回放片段' : '回放片段读不出来';
      return;
    }
    this.running = true;
    this.frameText = `正在取帧：${source.label()}`;
    this.speaker.speak('红绿灯辅助开始，只在灯色变化时提醒，仅供参考');
  }

  private stop(announce: boolean): void {
    this.source?.stop();
    this.source = undefined;
    if (this.running && announce) {
      this.speaker.speak('红绿灯辅助结束');
    }
    this.running = false;
    this.canvasReady = false;
    this.preview?.release();
    this.preview = undefined;
    this.retired?.release();
    this.retired = undefined;
  }

  private onEnd(): void {
    this.frameText = `回放结束：${this.statsText}`;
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

  private async onFrame(f: VisionFrame): Promise<void> {
    if (this.model === null) {
      f.pixelMap?.release();
      return;
    }
    const t0: number = Date.now();
    const input: ModelInput = toModelInput(f.rgba, this.model.inputW(), this.model.inputH(), this.model.nchw());
    const b: Box | null = pickLight(await this.model.run(input.data), input.box);
    const obs: LightObs = b === null ? 'NONE' : classifyLight(f.rgba, b.x1, b.y1, b.x2, b.y2);
    const ms: number = Date.now() - t0;
    this.frames++;
    this.totalMs += ms;
    const ann: LightAnnounce | null = this.vote.update(f.timeMs, obs);
    if (ann !== null) {
      this.lastText = lightText(ann);
      this.speaker.speak(this.lastText);
      this.haptics.play(ann === 'RED' ? PATTERN_LIGHT_RED : ann === 'GREEN' ? PATTERN_LIGHT_GREEN : PATTERN_LIGHT_LOST);
    }
    this.shown = this.vote.announced;
    this.frameText = `第 ${(f.timeMs / 1000).toFixed(1)} 秒，本帧：${obsLabel(obs)}`;
    this.statsText = `已处理 ${this.frames} 帧，平均每帧 ${(this.totalMs / this.frames).toFixed(1)} 毫秒`;
    // 判定只记本机日志（不上传画面）
    hilog.info(0x0001, 'INCHWAY_LIGHT', '%{public}d|%{public}s|%{public}s|%{public}d', f.timeMs, obs, ann ?? '', ms);
    if (f.pixelMap !== undefined) {
      this.aspect = f.rgba.width / f.rgba.height;
      this.retired?.release();
      this.retired = this.preview;
      this.preview = f.pixelMap;
    }
    this.drawBox(b, obs, f.rgba.width, f.rgba.height);
  }

  private drawBox(b: Box | null, obs: LightObs, frameW: number, frameH: number): void {
    if (!this.canvasReady) {
      return;
    }
    const w: number = this.canvas.width;
    const h: number = this.canvas.height;
    this.canvas.clearRect(0, 0, w, h);
    if (b === null) {
      return;
    }
    const sx: number = w / frameW;
    const sy: number = h / frameH;
    this.canvas.lineWidth = 4;
    this.canvas.strokeStyle = obs === 'RED' ? '#EF4444' : obs === 'GREEN' ? '#22C55E' : '#FFD400';
    this.canvas.strokeRect(b.x1 * sx, b.y1 * sy, (b.x2 - b.x1) * sx, (b.y2 - b.y1) * sy);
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
          Text('红绿灯辅助')
            .fontSize(24)
            .fontWeight(FontWeight.Bold)
            .margin({ left: 12 })
        }
        .width('100%')

        if (!this.accepted) {
          Column({ space: 12 }) {
            Text('使用前请确认')
              .fontSize(20)
              .fontWeight(FontWeight.Bold)
              .width('100%')
            Text(LIGHT_DISCLAIMER)
              .fontSize(18)
              .fontColor(Palette.TEXT)
              .width('100%')
            Button('我知道了')
              .width('100%')
              .height(64)
              .fontSize(22)
              .backgroundColor(Palette.PRIMARY)
              .accessibilityText('我知道了，确认使用红绿灯辅助')
              .onClick(() => {
                this.accept();
              })
          }
          .width('100%')
          .padding(16)
          .backgroundColor(Palette.SURFACE)
          .border({ width: { left: 6 }, color: Palette.ATTENTION, radius: 16 })
        }

        Column({ space: 6 }) {
          Text(this.running ? shownLabel(this.shown) : '还没开始')
            .fontSize(30)
            .fontWeight(FontWeight.Bold)
            .fontColor(this.running ? shownColor(this.shown) : Palette.TEXT)
            .width('100%')
          if (this.lastText.length > 0) {
            Text(`最近一次提醒：${this.lastText}`)
              .fontSize(18)
              .width('100%')
          }
        }
        .width('100%')
        .padding(16)
        .borderRadius(16)
        .backgroundColor(Palette.SURFACE)
        .accessibilityGroup(true)

        Button(this.running ? '结束' : '开始红绿灯辅助')
          .width('100%')
          .height(96)
          .fontSize(28)
          .fontWeight(FontWeight.Bold)
          .borderRadius(20)
          .enabled(this.accepted && (this.running || this.modelAvailable))
          .backgroundColor(this.running ? Palette.DANGER : Palette.LIGHT_ASSIST)
          .accessibilityText(this.running ? '结束红绿灯辅助' : '开始红绿灯辅助')
          .onClick(() => {
            if (this.running) {
              this.stop(true);
            } else {
              this.start();
            }
          })

        if (!this.modelAvailable) {
          Text('还没有红绿灯检测模型（traffic_det.ms），暂时不能使用：模型转换好后放进 rawfile/models/ 再编译')
            .fontSize(15)
            .fontColor(Palette.ERROR)
            .width('100%')
        }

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
        Text('只在灯色变化时提醒，永远不会说“可以通行”。黄灯、闪烁或看不准时不提醒；识别可能出错，过马路前请自己确认。'
          + '画面只在手机上处理，不上传、不保存')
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
