// 出行模式（规划 §7.5 Travel）：定位（真机或轨迹回放）→ 拉附近事件 → 预警引擎 → 语音 + 振动 + 界面。
// 每移动 100 米或每 60 秒重新拉一次 500 米内的事件；断网时继续用上一次的结果。
import { abilityAccessCtrl, common, Permissions } from '@kit.AbilityKit';
import { appContext } from '../common/AppContext';
import { AlertEngine } from '../alert/AlertEngine';
import { distanceM } from '../alert/Geo';
import { PATTERN_START } from '../alert/Phrases';
import { AppSettings } from '../common/AppSettings';
import { Alert, Fix, Hazard } from '../common/Models';
import { Waveform } from '../components/Waveform';
import { Haptics } from '../feedback/Haptics';
import { Speaker } from '../feedback/Speaker';
import { ApiError, nearbyHazards } from '../net/ApiClient';
import { GnssLocationSource, loadTrack, LocationSource, ReplayLocationSource, TrackPoint } from '../sensors/LocationSource';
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
    this.engine = new AlertEngine(this.settings.profile);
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
    this.lockScreenText = `锁屏提示：${this.presenter.label()}；后台定位：${background ? '已开启' : '不可用，请保持本页在前台'}`;
    this.speaker.speak('开始出行');
    this.showPattern(PATTERN_START);
    this.source.start((fix: Fix) => this.onFix(fix), () => this.stopTravel(true));
  }

  private stopTravel(announce: boolean): void {
    this.source?.stop();
    this.source = undefined;
    this.presenter.clear();
    stopLocationTask(this.context());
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

  private onFix(fix: Fix): void {
    this.positionText = `位置 ${fix.lat.toFixed(5)}, ${fix.lng.toFixed(5)}；朝向 ${Math.round(fix.headingDeg)} 度；`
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
    this.alertPattern = pattern;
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
    Column({ space: 16 }) {
      Row() {
        Button('返回')
          .height(48)
          .fontSize(18)
          .backgroundColor('#F2F3F5')
          .fontColor('#0B0B0B')
          .accessibilityText('返回首页')
          .onClick(() => {
            this.getUIContext().getRouter().back();
          })
        Text(this.running ? `出行中 · ${this.sourceLabel}` : '出行模式')
          .fontSize(22)
          .fontWeight(FontWeight.Bold)
          .margin({ left: 12 })
      }
      .width('90%')

      Button(this.running ? '结束出行' : '开始出行')
        .width('90%')
        .height(120)
        .fontSize(32)
        .fontWeight(FontWeight.Bold)
        .backgroundColor(this.running ? '#D03B3B' : '#1C5CAB')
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
          .fontColor('#52514E')
          .width('100%')
        Text(this.alertText.length > 0 ? this.alertText : '暂无')
          .fontSize(28)
          .fontWeight(FontWeight.Medium)
          .width('100%')
        Waveform({ pattern: this.alertPattern })
        if (this.hapticNote.length > 0) {
          Text(this.hapticNote)
            .fontSize(14)
            .fontColor('#52514E')
            .width('100%')
        }
      }
      .width('90%')
      .padding(16)
      .borderRadius(12)
      .backgroundColor('#F2F3F5')
      .accessibilityGroup(true)
      .accessibilityText(`最近一次提醒：${this.alertText.length > 0 ? this.alertText : '暂无'}`)

      if (this.lockScreenText.length > 0) {
        Text(this.lockScreenText)
          .fontSize(15)
          .fontColor('#52514E')
          .width('90%')
      }

      Column({ space: 6 }) {
        Text(this.hazardText)
          .fontSize(18)
          .width('100%')
        Text(this.positionText)
          .fontSize(15)
          .fontColor('#52514E')
          .width('100%')
      }
      .width('90%')
      .accessibilityGroup(true)

      if (this.errorText.length > 0) {
        Text(this.errorText)
          .fontSize(16)
          .fontColor('#B42318')
          .width('90%')
      }
    }
    .width('100%')
    .height('100%')
    .padding({ top: 16 })
  }
}
