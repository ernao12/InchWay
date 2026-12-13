// 出行模式（规划 §7.5 Travel）：定位（真机或轨迹回放）→ 拉附近事件 → 预警引擎 → 语音 + 振动 + 界面。
// 每移动 100 米或每 60 秒重新拉一次 500 米内的事件；断网时继续用上一次的结果。
import { abilityAccessCtrl, common, Permissions } from '@kit.AbilityKit';
import { window } from '@kit.ArkUI';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { appContext } from '../common/AppContext';
import { AlertEngine } from '../alert/AlertEngine';
import { distanceM } from '../alert/Geo';
import { HeadingTracker } from '../alert/HeadingTracker';
import { PATTERN_START } from '../alert/Phrases';
import { AppSettings } from '../common/AppSettings';
import { Alert, Fix, Hazard, profileKey } from '../common/Models';
import { GroupCard } from '../components/GroupCard';
import { Palette } from '../components/Palette';
import { Waveform } from '../components/Waveform';
import { Haptics } from '../feedback/Haptics';
import { Speaker } from '../feedback/Speaker';
import { ApiError, nearbyHazards, obstacleEffects } from '../net/ApiClient';
import { GnssLocationSource, loadTrack, LocationSource, ReplayLocationSource } from '../sensors/LocationSource';
import { TrackPoint } from '../sensors/Track';
import { AlertPresenter, choosePresenter, InAppPresenter } from '../presenter/AlertPresenter';
import { startLocationTask, stopLocationTask } from '../sensors/BackgroundTask';

const REFRESH_DISTANCE_M: number = 100;
const REFRESH_INTERVAL_MS: number = 60000;
const FETCH_RADIUS_M: number = 500;
const DEMO_TRACK: string = 'replay/demo-track.json';
const LOCATION_PERMISSIONS: Permissions[] = ['ohos.permission.APPROXIMATELY_LOCATION', 'ohos.permission.LOCATION'];
/** 锁屏提示最多每 5 秒更新一次（规划 §7.5 预警引擎第 6 条）。 */
const PRESENTER_MIN_INTERVAL_MS: number = 5000;
const PRESENTER_TITLE: string = '寸步无碍 · 出行中';
/** 后台定位申请失败时的语音提示（FR-H03）：这时只能在亮屏、本页在前台时提醒。 */
const NO_BACKGROUND_TIP: string = '后台定位没有开启，已为你保持屏幕常亮。请停留在本页，不要锁屏，否则收不到提醒';
/** 分类字典按画像缓存：取不到时用上一次的结果，从没取到过就不过滤（OI-15）。 */
const EFFECTS_CACHE: Map<string, Map<string, string>> = new Map<string, Map<string, string>>();

@Entry
@Component
struct Travel {
  @State running: boolean = false;
  @State sourceLabel: string = '';
  @State positionText: string = '还没有定位';
  @State hazardText: string = '附近事件：还没有加载';
  @State alertText: string = '';
  @State alertPattern: number[] = [];
  @State hapticNote: string = '';
  @State errorText: string = '';
  @State lockScreenText: string = '';
  /** 当前画像的提醒规则：第一次提醒距离、按画像过滤（FR-H06、OI-15）。 */
  @State modeText: string = '';

  private settings: AppSettings = new AppSettings();
  private engine: AlertEngine = new AlertEngine('VI');
  private speaker: Speaker = new Speaker();
  private haptics: Haptics = new Haptics();
  private source: LocationSource | undefined = undefined;
  private hazards: Hazard[] = [];
  private lastFetchFix: Fix | undefined = undefined;
  private lastFetchMs: number = 0;
  private fetching: boolean = false;
  private presenter: AlertPresenter = new InAppPresenter();
  private lastPresenterMs: number = 0;
  private tracker: HeadingTracker = new HeadingTracker();
  private screenKeptOn: boolean = false;

  aboutToAppear(): void {
    this.speaker.init();
  }

  aboutToDisappear(): void {
    this.stopTravel(false);
    this.speaker.shutdown();
  }

  private context(): common.UIAbilityContext {
    return appContext();
  }

  private async startTravel(): Promise<void> {
    this.errorText = '';
    this.settings = await AppSettings.load(this.context());
    if (this.settings.token.length === 0) {
      this.errorText = '还没登录：请先回首页进入设置登录，才能拉取附近的障碍';
      return;
    }
    const key: string = profileKey(this.settings.profile);
    this.engine = new AlertEngine(this.settings.profile, {
      farRangeM: this.settings.firstAlertM(),
      effects: EFFECTS_CACHE.get(key) ?? new Map<string, string>()
    });
    this.loadEffects(key, this.engine);
    const who: string = this.settings.profile === 'VI' ? '视障' : '轮椅';
    this.modeText = `${who}画像：前方 ${this.engine.farRange()} 米提醒一次，10 米内再提醒一次；只提醒对${who}出行有影响的障碍`;
    this.tracker.reset();
    this.hazards = [];
    this.lastFetchFix = undefined;
    if (this.settings.useReplay) {
      try {
        const points: TrackPoint[] = await loadTrack(this.context(), DEMO_TRACK);
        this.source = new ReplayLocationSource(points, 1);
      } catch (e) {
        this.errorText = '读取回放轨迹失败';
        return;
      }
    } else {
      const granted: boolean = await this.requestLocation();
      if (!granted) {
        this.errorText = '没有定位权限，可以在设置里改用轨迹回放';
        return;
      }
      this.source = new GnssLocationSource();
    }
    this.sourceLabel = this.source.label();
    this.running = true;
    this.presenter = await choosePresenter(this.context());
    await this.presenter.show(PRESENTER_TITLE, '前方暂无障碍提醒');
    this.lastPresenterMs = Date.now();
    const background: boolean = await startLocationTask(this.context());
    if (background) {
      this.lockScreenText = `锁屏提示：${this.presenter.label()}；后台定位：已开启`;
      this.speaker.speak('开始出行');
    } else {
      // FR-H03：后台定位申请失败，锁屏后收不到提醒：保持屏幕常亮，并用语音告诉用户
      this.screenKeptOn = await this.keepScreenOn(true);
      this.lockScreenText = `锁屏提示：${this.presenter.label()}；后台定位：不可用，`
        + `${this.screenKeptOn ? '已保持屏幕常亮，' : ''}请停留在本页、不要锁屏`;
      this.speaker.speak(this.screenKeptOn ? `开始出行。${NO_BACKGROUND_TIP}`
        : '开始出行。后台定位没有开启，请保持屏幕亮着、停留在本页，否则收不到提醒');
    }
    this.showPattern(PATTERN_START);
    this.source.start((fix: Fix) => this.onFix(fix), () => this.stopTravel(true));
  }

  private stopTravel(announce: boolean): void {
    this.source?.stop();
    this.source = undefined;
    this.presenter.clear();
    stopLocationTask(this.context());
    if (this.screenKeptOn) {
      this.keepScreenOn(false);
      this.screenKeptOn = false;
    }
    this.lockScreenText = '';
    if (this.running && announce) {
      this.speaker.speak('结束出行');
    }
    this.running = false;
  }

  private async requestLocation(): Promise<boolean> {
    try {
      const atManager: abilityAccessCtrl.AtManager = abilityAccessCtrl.createAtManager();
      const result = await atManager.requestPermissionsFromUser(this.context(), LOCATION_PERMISSIONS);
      return result.authResults.every((r: number) => r === 0);
    } catch (e) {
      return false;
    }
  }

  /** 保持屏幕常亮或取消（FR-H03）；失败返回 false。 */
  private async keepScreenOn(on: boolean): Promise<boolean> {
    try {
      const win: window.Window = await window.getLastWindow(this.context());
      await win.setWindowKeepScreenOn(on);
      return true;
    } catch (e) {
      const err: BusinessError = e as BusinessError;
      hilog.warn(0x0001, 'INCHWAY', 'keep screen on failed: %{public}d %{public}s', err.code, err.message);
      return false;
    }
  }

  /** 取分类字典里本画像的影响，取到后换进预警引擎（OI-15）；取不到就沿用缓存或不过滤。 */
  private loadEffects(key: string, engine: AlertEngine): void {
    obstacleEffects(this.settings.baseUrl, key)
      .then((effects: Map<string, string>) => {
        EFFECTS_CACHE.set(key, effects);
        engine.setEffects(effects);
      })
      .catch((e: Error) => {
        hilog.warn(0x0001, 'INCHWAY', 'load obstacle effects failed: %{public}s', `${e}`);
      });
  }

  private onFix(raw: Fix): void {
    const fix: Fix = this.tracker.track(raw);
    const heading: string = fix.headingKnown === false ? '朝向未知（只提醒 10 米内的障碍）'
      : `朝向 ${Math.round(fix.headingDeg)} 度`;
    this.positionText = `位置 ${fix.lat.toFixed(5)}, ${fix.lng.toFixed(5)}；${heading}；`
      + `速度 ${fix.speedMps.toFixed(1)} 米每秒`;
    this.maybeRefresh(fix);
    const alert: Alert | null = this.engine.onFix(fix, this.hazards);
    if (alert !== null) {
      this.alertText = alert.text;
      this.speaker.speak(alert.text);
      this.showPattern(alert.pattern);
      if (Date.now() - this.lastPresenterMs >= PRESENTER_MIN_INTERVAL_MS) {
        this.lastPresenterMs = Date.now();
        this.presenter.update(PRESENTER_TITLE, alert.text);
      }
    }
  }

  private showPattern(pattern: number[]): void {
    this.alertPattern = Haptics.scaled(pattern);
    this.haptics.play(pattern).then(() => {
      this.hapticNote = this.haptics.available ? '' : '这台设备不支持振动，用上面的波形条表示振动';
    });
  }

  private maybeRefresh(fix: Fix): void {
    const moved: number = this.lastFetchFix === undefined ? Number.POSITIVE_INFINITY
      : distanceM(this.lastFetchFix.lng, this.lastFetchFix.lat, fix.lng, fix.lat);
    if (this.fetching || (moved < REFRESH_DISTANCE_M && Date.now() - this.lastFetchMs < REFRESH_INTERVAL_MS)) {
      return;
    }
    this.fetching = true;
    this.lastFetchFix = fix;
    this.lastFetchMs = Date.now();
    nearbyHazards(this.settings.baseUrl, this.settings.token, fix.lng, fix.lat, FETCH_RADIUS_M)
      .then((list: Hazard[]) => {
        this.hazards = list;
        const pending: number = list.filter((h: Hazard) => h.status === 'PENDING').length;
        this.hazardText = pending > 0
          ? `附近 500 米内有 ${list.length} 个障碍事件，其中 ${pending} 个待确认`
          : `附近 500 米内有 ${list.length} 个障碍事件`;
        this.errorText = '';
      })
      .catch((e: Error) => {
        const msg: string = e instanceof ApiError ? e.message : `${e}`;
        this.errorText = `拉取附近事件失败：${msg}（继续用上一次的结果）`;
      })
      .finally(() => {
        this.fetching = false;
      });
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
          Text(this.running ? `出行中 · ${this.sourceLabel}` : '出行模式')
            .fontSize(22)
            .fontWeight(FontWeight.Bold)
            .layoutWeight(1)
            .maxLines(1)
            .textOverflow({ overflow: TextOverflow.Ellipsis })
            .margin({ left: 12 })
        }
        .width('100%')

        Button(this.running ? '结束出行' : '开始出行')
          .width('100%')
          .height(112)
          .fontSize(32)
          .fontWeight(FontWeight.Bold)
          .borderRadius(20)
          .backgroundColor(this.running ? Palette.DANGER : Palette.PRIMARY)
          .accessibilityText(this.running ? '结束出行' : '开始出行')
          .onClick(() => {
            if (this.running) {
              this.stopTravel(true);
            } else {
              this.startTravel();
            }
          })

        Column({ space: 8 }) {
          Text('最近一次提醒')
            .fontSize(16)
            .fontColor(Palette.TEXT_SECONDARY)
            .width('100%')
          Text(this.alertText.length > 0 ? this.alertText : '暂无')
            .fontSize(28)
            .fontWeight(FontWeight.Medium)
            .fontColor(Palette.TEXT)
            .width('100%')
          Waveform({ pattern: this.alertPattern })
          if (this.hapticNote.length > 0) {
            Text(this.hapticNote)
              .fontSize(14)
              .fontColor(Palette.TEXT_SECONDARY)
              .width('100%')
          }
        }
        .width('100%')
        .padding(16)
        .backgroundColor(Palette.SURFACE)
        .border({
          width: { left: 6 },
          color: this.alertText.length > 0 ? Palette.DANGER : Palette.BUTTON_SECONDARY,
          radius: 16
        })
        .accessibilityGroup(true)
        .accessibilityText(`最近一次提醒：${this.alertText.length > 0 ? this.alertText : '暂无'}`)

        GroupCard({ title: '附近和定位', note: this.modeText }) {
          Text(this.hazardText)
            .fontSize(18)
            .fontColor(Palette.TEXT)
            .width('100%')
          Text(this.positionText)
            .fontSize(15)
            .fontColor(Palette.TEXT_SECONDARY)
            .width('100%')
          if (this.lockScreenText.length > 0) {
            Text(this.lockScreenText)
              .fontSize(15)
              .fontColor(Palette.TEXT_SECONDARY)
              .width('100%')
          }
        }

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
