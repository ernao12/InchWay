// 呼叫志愿者（FR-H04、FR-H05，规划 §7.5）：防误触倒计时“3 秒后发出求助，再按一次取消”，然后发起求助；
// 志愿者接单、靠近、到达、结束都用语音播报（读屏开着走无障碍播报）并配振动；接单后每 5 秒共享一次位置。
// 离开本页求助不会取消，回来时按“我进行中的求助”恢复。
// 求助进行中和无人接单（ESCALATED）时可以一键拨打紧急联系人（FR-H12），号码只在本机。
import { abilityAccessCtrl, Permissions } from '@kit.AbilityKit';
import { geoLocationManager } from '@kit.LocationKit';
import { PATTERN_ACCEPTED, PATTERN_CONFIRM, PATTERN_NEAR } from '../alert/Phrases';
import { appContext } from '../common/AppContext';
import { AppSettings } from '../common/AppSettings';
import { spellDigits } from '../common/UserPrefs';
import { ChoiceButton } from '../components/ChoiceButton';
import { Palette } from '../components/Palette';
import { DialResult, dialOrCopy } from '../feedback/Dialer';
import { Haptics } from '../feedback/Haptics';
import { Speaker } from '../feedback/Speaker';
import { ApiError, cancelHelp, createHelp, CreatedHelp, currentHelp, finishHelp, grantConsent, HelpInfo,
  shareHelpLocation } from '../net/ApiClient';
import { HelpSocket, PushMessage } from '../net/HelpSocket';
import { ConsentDialog } from '../privacy/ConsentDialog';
import { ConsentView, formatConsentSpeech, isConsentRequiredCode } from '../privacy/ConsentFormat';
import { cacheConsentItem, fetchConsentItem } from '../privacy/ConsentStore';
import { loadTrack } from '../sensors/LocationSource';
import { TrackPoint } from '../sensors/Track';

const COUNTDOWN_S: number = 3;
const SHARE_MS: number = 5000;
const DEMO_TRACK: string = 'replay/demo-track.json';
const HELP_CONSENT_DENIED_MSG: string = '没有同意求助与位置共享，不能发起求助';
/** 志愿者靠近时按这些距离各播一次。 */
const DISTANCE_MARKS: number[] = [200, 100, 50, 20];
const LOCATION_PERMISSIONS: Permissions[] = ['ohos.permission.APPROXIMATELY_LOCATION', 'ohos.permission.LOCATION'];

type Phase = 'IDLE' | 'COUNTDOWN' | 'SENDING' | 'BROADCASTING' | 'MATCHED' | 'IN_SERVICE';

interface NeedOption {
  code: string;
  label: string;
}

const NEEDS: NeedOption[] = [
  { code: 'GUIDE_CROSSING', label: '引导过街' },
  { code: 'FIND_ENTRANCE', label: '找出入口' },
  { code: 'CARRY', label: '搬抬' }
];

interface RouteParams {
  autoStart?: boolean;
}

class LngLatFix {
  lng: number;
  lat: number;

  constructor(lng: number, lat: number) {
    this.lng = lng;
    this.lat = lat;
  }
}

@Entry
@Component
struct HelpCall {
  @State phase: Phase = 'IDLE';
  @State remaining: number = 0;
  @State needType: string = 'GUIDE_CROSSING';
  @State stateText: string = '选好需要的帮助，按下大按钮后 3 秒发出求助，期间再按一次可以取消';
  @State volunteerName: string = '';
  @State distanceM: number = -1;
  @State errorText: string = '';
  /** 这次求助无人接单、已经结束（FR-H04 的 ESCALATED）：显示拨打紧急联系人。 */
  @State escalated: boolean = false;
  @State contactName: string = '';
  @State hasContact: boolean = false;
  @State callNote: string = '';

  private timer: number = -1;
  private shareTimer: number = -1;
  private helpId: number = -1;
  private nextMark: number = 0;
  private settings: AppSettings = new AppSettings();
  private speaker: Speaker = new Speaker();
  private haptics: Haptics = new Haptics();
  private socket: HelpSocket = new HelpSocket();
  private consentDialog: CustomDialogController | undefined = undefined;

  async aboutToAppear(): Promise<void> {
    this.speaker.init();
    this.settings = await AppSettings.load(appContext());
    this.showContact(this.settings);
    if (this.settings.token.length === 0) {
      this.errorText = '还没登录：请先到设置里登录';
      return;
    }
    await this.resume();
    const params: RouteParams | undefined = this.getUIContext().getRouter().getParams() as RouteParams | undefined;
    if (params !== undefined && params.autoStart === true && this.phase === 'IDLE') {
      void this.requestStartHelp();
    }
  }

  aboutToDisappear(): void {
    this.consentDialog?.close();
    this.consentDialog = undefined;
    this.clearCountdown();
    this.stopSharing();
    this.socket.close();
    this.speaker.shutdown();
  }

  /** 从设置页添加紧急联系人后回到本页：重新读一次联系人。 */
  async onPageShow(): Promise<void> {
    const s: AppSettings = await AppSettings.load(appContext());
    this.settings.emergencyName = s.emergencyName;
    this.settings.emergencyPhone = s.emergencyPhone;
    this.showContact(s);
  }

  private showContact(s: AppSettings): void {
    this.contactName = s.emergencyName;
    this.hasContact = s.hasEmergencyContact();
  }

  /** 有进行中的求助就恢复界面和推送。 */
  private async resume(): Promise<void> {
    try {
      const h: HelpInfo | null = await currentHelp(this.settings.baseUrl, this.settings.token);
      if (h === null) {
        return;
      }
      this.helpId = h.id;
      this.volunteerName = h.volunteerName ?? '';
      this.distanceM = h.distanceM ?? -1;
      this.applyStatus(h.status);
      this.openSocket();
      if (this.phase === 'MATCHED' || this.phase === 'IN_SERVICE') {
        this.startSharing();
      }
    } catch (e) {
      this.errorText = this.describe(e);
    }
  }

  private applyStatus(status: string): void {
    if (status === 'BROADCASTING') {
      this.phase = 'BROADCASTING';
      this.stateText = '正在等待附近志愿者接单';
    } else if (status === 'MATCHED') {
      this.phase = 'MATCHED';
      this.stateText = `${this.volunteerName}已接单，正在赶来`;
    } else if (status === 'IN_SERVICE') {
      this.phase = 'IN_SERVICE';
      this.stateText = `${this.volunteerName}已到达`;
    }
  }

  // ---------------------------------------------------------------- 单独同意（SEC-05）

  /** 发起求助前先确保有 HELP 同意；未同意时弹同意框，不同意则语音提示并停在本页。 */
  private async requestStartHelp(): Promise<void> {
    if (this.settings.token.length === 0) {
      this.errorText = '还没登录：请先到设置里登录';
      this.speaker.speak(this.errorText);
      return;
    }
    this.errorText = '';
    try {
      const item: ConsentView | null = await fetchConsentItem(this.settings.baseUrl, this.settings.token, 'HELP', false);
      if (item !== null && !item.granted) {
        this.openHelpConsentDialog(item, false);
        return;
      }
      this.startCountdown();
    } catch (e) {
      this.errorText = this.describe(e);
      this.speaker.speak(this.errorText);
    }
  }

  private openHelpConsentDialog(item: ConsentView, retrySend: boolean): void {
    this.consentDialog?.close();
    const dialog: CustomDialogController = new CustomDialogController({
      builder: ConsentDialog({
        item: item,
        onAgree: () => {
          void this.handleHelpConsentAgree(retrySend);
        },
        onDisagree: () => {
          this.handleHelpConsentDisagree();
        }
      }),
      autoCancel: false,
      cancel: () => {
        this.handleHelpConsentDisagree();
      }
    });
    this.consentDialog = dialog;
    dialog.open();
    if (!this.speaker.screenReaderOn()) {
      this.speaker.speak(formatConsentSpeech(item));
    }
  }

  private async handleHelpConsentAgree(retrySend: boolean): Promise<void> {
    try {
      const updated: ConsentView = await grantConsent(this.settings.baseUrl, this.settings.token, 'HELP');
      cacheConsentItem(this.settings.baseUrl, this.settings.token, updated);
      if (retrySend) {
        void this.send(true);
      } else {
        this.startCountdown();
      }
    } catch (e) {
      this.phase = 'IDLE';
      this.errorText = this.describe(e);
      this.stateText = '求助没有发出';
      this.speaker.speak(`求助没有发出：${this.errorText}`);
    }
  }

  private handleHelpConsentDisagree(): void {
    this.phase = 'IDLE';
    this.errorText = HELP_CONSENT_DENIED_MSG;
    this.stateText = HELP_CONSENT_DENIED_MSG;
    this.speaker.speak(HELP_CONSENT_DENIED_MSG);
  }

  // ---------------------------------------------------------------- 倒计时与发起

  private startCountdown(): void {
    this.errorText = '';
    this.escalated = false;
    this.callNote = '';
    this.phase = 'COUNTDOWN';
    this.remaining = COUNTDOWN_S;
    this.stateText = `${this.remaining} 秒后发出求助，再按一次取消`;
    this.speaker.speak(this.stateText);
    this.haptics.play(PATTERN_CONFIRM);
    this.timer = setInterval(() => {
      this.remaining--;
      if (this.remaining > 0) {
        this.stateText = `${this.remaining} 秒后发出求助，再按一次取消`;
        return;
      }
      this.clearCountdown();
      this.send();
    }, 1000);
  }

  private clearCountdown(): void {
    if (this.timer >= 0) {
      clearInterval(this.timer);
      this.timer = -1;
    }
  }

  private async send(retried: boolean = false): Promise<void> {
    this.phase = 'SENDING';
    this.stateText = '正在发出求助…';
    try {
      const fix: LngLatFix = await this.locate();
      const key: string = `help-${Date.now()}-${Math.floor(Math.random() * 1000000)}`;
      const created: CreatedHelp = await createHelp(this.settings.baseUrl, this.settings.token, fix.lng, fix.lat,
        this.needType, key);
      this.helpId = created.help.id;
      this.phase = 'BROADCASTING';
      this.stateText = created.notified > 0 ? `已通知附近 ${created.notified} 位志愿者，等待接单`
        : '附近 1 公里内暂时没有在线志愿者，1 分钟后扩大到 3 公里';
      this.speaker.speak(this.stateText);
      this.openSocket();
    } catch (e) {
      if (!retried && e instanceof ApiError && isConsentRequiredCode((e as ApiError).code, 'HELP')) {
        this.phase = 'IDLE';
        try {
          const item: ConsentView | null = await fetchConsentItem(this.settings.baseUrl, this.settings.token, 'HELP', true);
          if (item !== null) {
            this.openHelpConsentDialog(item, true);
            return;
          }
        } catch (loadErr) {
          this.errorText = this.describe(loadErr);
          this.stateText = '求助没有发出';
          this.speaker.speak(`求助没有发出：${this.errorText}`);
          return;
        }
      }
      this.phase = 'IDLE';
      this.errorText = this.describe(e);
      this.stateText = '求助没有发出';
      this.speaker.speak(`求助没有发出：${this.errorText}`);
    }
  }

  // ---------------------------------------------------------------- 推送

  private openSocket(): void {
    this.socket.open(this.settings.baseUrl, this.settings.token, (m: PushMessage) => this.onPush(m));
  }

  private onPush(m: PushMessage): void {
    if (m.payload.helpId !== undefined && m.payload.helpId !== this.helpId) {
      return;
    }
    if (m.type === 'HELP_ACCEPTED') {
      this.volunteerName = m.payload.volunteerName ?? '志愿者';
      this.distanceM = m.payload.distanceM ?? -1;
      this.nextMark = DISTANCE_MARKS.findIndex((d: number) => this.distanceM < 0 || d < this.distanceM);
      this.phase = 'MATCHED';
      this.stateText = this.distanceM >= 0 ? `${this.volunteerName}已接单，距离约 ${Math.round(this.distanceM)} 米`
        : `${this.volunteerName}已接单`;
      this.speaker.speak(this.stateText);
      this.haptics.play(PATTERN_ACCEPTED);
      this.startSharing();
    } else if (m.type === 'LOC_UPDATE' && m.payload.from === 'VOLUNTEER') {
      const d: number | null | undefined = m.payload.distanceM;
      if (d !== null && d !== undefined) {
        this.onDistance(d);
      }
    } else if (m.type === 'HELP_ARRIVED') {
      this.phase = 'IN_SERVICE';
      this.stateText = `${this.volunteerName}已到达`;
      this.speaker.speak(this.stateText);
      this.haptics.play(PATTERN_NEAR);
    } else if (m.type === 'HELP_FINISHED') {
      this.reset('服务已结束，谢谢使用');
    } else if (m.type === 'HELP_CANCELLED') {
      this.reset('志愿者取消了这次帮助，可以重新呼叫');
    } else if (m.type === 'HELP_ESCALATED') {
      this.escalated = true;
      this.reset(this.settings.hasEmergencyContact()
        ? `附近暂时没有志愿者接单，可以按下方按钮拨打紧急联系人${this.settings.emergencyName}`
        : '附近暂时没有志愿者接单。还没有设置紧急联系人，可以按下方按钮去设置');
    }
  }

  // ---------------------------------------------------------------- 紧急联系人（FR-H12）

  private showEmergency(): boolean {
    return this.escalated || this.phase === 'BROADCASTING' || this.phase === 'MATCHED' || this.phase === 'IN_SERVICE';
  }

  /** 拉起拨号界面，由用户确认拨出；不能拨号时复制号码并一位一位念出来。没设置时打开设置页。 */
  private async callEmergency(): Promise<void> {
    if (!this.settings.hasEmergencyContact()) {
      this.speaker.speak('还没有设置紧急联系人，正在打开设置页');
      try {
        this.getUIContext().getRouter().pushUrl({ url: 'pages/Settings' });
      } catch (e) {
        this.callNote = '打不开设置页，请回首页进入设置添加紧急联系人';
      }
      return;
    }
    const name: string = this.settings.emergencyName;
    const phone: string = this.settings.emergencyPhone;
    const r: DialResult = await dialOrCopy(phone);
    if (r === 'DIALER') {
      this.callNote = `已打开拨号界面，确认后拨给${name}`;
    } else if (r === 'COPIED') {
      this.callNote = `这台设备不能打电话，${name}的号码已复制：${phone}`;
      this.speaker.speak(`这台设备不能打电话，${name}的号码已复制，号码是 ${spellDigits(phone)}`);
    } else {
      this.callNote = `拨号失败，请用别的电话拨打 ${phone}`;
      this.speaker.speak(`拨号失败，请用别的电话拨打 ${spellDigits(phone)}`);
    }
  }

  /** 志愿者靠近时，越过 200 / 100 / 50 / 20 米各播一次。 */
  private onDistance(d: number): void {
    this.distanceM = d;
    while (this.nextMark >= 0 && this.nextMark < DISTANCE_MARKS.length && d <= DISTANCE_MARKS[this.nextMark]) {
      this.speaker.speak(`志愿者距离约 ${Math.round(d)} 米`);
      this.nextMark++;
    }
  }

  // ---------------------------------------------------------------- 位置共享

  private startSharing(): void {
    this.stopSharing();
    this.shareTimer = setInterval(() => {
      this.share();
    }, SHARE_MS);
    this.share();
  }

  private stopSharing(): void {
    if (this.shareTimer >= 0) {
      clearInterval(this.shareTimer);
      this.shareTimer = -1;
    }
  }

  private async share(): Promise<void> {
    if (this.helpId < 0) {
      return;
    }
    try {
      const fix: LngLatFix = await this.locate();
      const h: HelpInfo = await shareHelpLocation(this.settings.baseUrl, this.settings.token, this.helpId, fix.lng,
        fix.lat);
      if (h.distanceM !== null) {
        this.onDistance(h.distanceM);
      }
      if (h.status === 'IN_SERVICE' && this.phase === 'MATCHED') {
        this.phase = 'IN_SERVICE';
        this.stateText = `${this.volunteerName}已到达`;
      }
    } catch (e) {
      this.errorText = `位置共享失败：${this.describe(e)}`;
    }
  }

  // ---------------------------------------------------------------- 取消与结束

  private async cancel(): Promise<void> {
    if (this.phase === 'COUNTDOWN') {
      this.clearCountdown();
      this.phase = 'IDLE';
      this.stateText = '已取消';
      this.speaker.speak('已取消');
      return;
    }
    try {
      await cancelHelp(this.settings.baseUrl, this.settings.token, this.helpId);
      this.reset('已取消求助');
    } catch (e) {
      this.errorText = this.describe(e);
    }
  }

  private async finish(): Promise<void> {
    try {
      await finishHelp(this.settings.baseUrl, this.settings.token, this.helpId);
      this.reset('服务已结束，谢谢使用');
    } catch (e) {
      this.errorText = this.describe(e);
    }
  }

  private reset(message: string): void {
    this.stopSharing();
    this.socket.close();
    this.helpId = -1;
    this.phase = 'IDLE';
    this.volunteerName = '';
    this.distanceM = -1;
    this.stateText = message;
    this.speaker.speak(message);
  }

  // ---------------------------------------------------------------- 辅助

  /** 当前位置：模拟器用回放轨迹的起点，真机用一次定位。 */
  private async locate(): Promise<LngLatFix> {
    if (this.settings.useReplay) {
      const points: TrackPoint[] = await loadTrack(appContext(), DEMO_TRACK);
      return new LngLatFix(points[0].lng, points[0].lat);
    }
    let allowed: boolean = false;
    try {
      const atManager: abilityAccessCtrl.AtManager = abilityAccessCtrl.createAtManager();
      const granted = await atManager.requestPermissionsFromUser(appContext(), LOCATION_PERMISSIONS);
      allowed = granted.authResults.every((r: number) => r === 0);
    } catch (e) {
      allowed = false;
    }
    if (!allowed) {
      throw new Error('没有定位权限');
    }
    try {
      const request: geoLocationManager.CurrentLocationRequest = {
        priority: geoLocationManager.LocationRequestPriority.FIRST_FIX,
        scenario: geoLocationManager.LocationRequestScenario.UNSET,
        maxAccuracy: 0
      };
      const loc: geoLocationManager.Location = await geoLocationManager.getCurrentLocation(request);
      return new LngLatFix(loc.longitude, loc.latitude);
    } catch (e) {
      throw new Error('定位失败：请打开系统位置开关后重试');
    }
  }

  private describe(e: Object): string {
    if (e instanceof ApiError) {
      return (e as ApiError).message;
    }
    if (e instanceof Error) {
      return (e as Error).message;
    }
    return `${e}`;
  }

  private mainLabel(): string {
    switch (this.phase) {
      case 'COUNTDOWN':
        return `取消（${this.remaining}）`;
      case 'SENDING':
        return '正在发出…';
      case 'BROADCASTING':
      case 'MATCHED':
        return '取消求助';
      case 'IN_SERVICE':
        return '结束求助';
      default:
        return '呼叫志愿者';
    }
  }

  private onMain(): void {
    if (this.phase === 'IDLE') {
      void this.requestStartHelp();
    } else if (this.phase === 'IN_SERVICE') {
      this.finish();
    } else if (this.phase !== 'SENDING') {
      this.cancel();
    }
  }

  /** 主按钮颜色随阶段变化（同时有文字说明）：呼叫红、倒计时橙、等待中可取消深灰、到达后绿。 */
  private mainColor(): string {
    switch (this.phase) {
      case 'IDLE':
        return Palette.HELP;
      case 'COUNTDOWN':
        return Palette.ATTENTION;
      case 'IN_SERVICE':
        return Palette.SUCCESS;
      default:
        return Palette.NEUTRAL_DARK;
    }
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
          Text('呼叫志愿者')
            .fontSize(24)
            .fontWeight(FontWeight.Bold)
            .margin({ left: 12 })
        }
        .width('100%')

        // 状态放在最前面：读屏进入本页先听到现在进行到哪一步
        Column({ space: 8 }) {
          Text(this.stateText)
            .fontSize(24)
            .fontWeight(FontWeight.Medium)
            .fontColor(Palette.TEXT)
            .width('100%')
          if (this.volunteerName.length > 0 && this.distanceM >= 0) {
            Text(`${this.volunteerName} · 距离约 ${Math.round(this.distanceM)} 米`)
              .fontSize(20)
              .fontColor(Palette.PRIMARY)
              .width('100%')
          }
        }
        .width('100%')
        .padding(16)
        .backgroundColor(Palette.SURFACE)
        .border({ width: { left: 6 }, color: this.mainColor(), radius: 16 })
        .accessibilityGroup(true)

        if (this.phase === 'IDLE') {
          // 单列排列（无障碍规范第 3 条）：三个并排时文字会被截断，读屏也更好按顺序找
          Column({ space: 8 }) {
            Text('需要什么帮助')
              .fontSize(16)
              .fontColor(Palette.TEXT_SECONDARY)
              .width('100%')
            ForEach(NEEDS, (n: NeedOption) => {
              ChoiceButton({
                text: n.label, selected: this.needType === n.code, onTap: () => {
                  this.needType = n.code;
                }
              })
            }, (n: NeedOption) => n.code)
          }
          .width('100%')
        }

        Button(this.mainLabel())
          .width('100%')
          .height(144)
          .fontSize(36)
          .fontWeight(FontWeight.Bold)
          .borderRadius(24)
          .enabled(this.phase !== 'SENDING')
          .backgroundColor(this.mainColor())
          .accessibilityText(this.phase === 'COUNTDOWN' ? `取消求助，还剩 ${this.remaining} 秒` : this.mainLabel())
          .accessibilityDescription(this.phase === 'IDLE' ? '双击后 3 秒内向附近志愿者发出求助，再次双击可以取消' : '')
          .onClick(() => {
            this.onMain();
          })

        if (this.phase === 'MATCHED') {
          Button('志愿者已在身边，结束求助')
            .width('100%')
            .height(72)
            .fontSize(22)
            .backgroundColor(Palette.SUCCESS)
            .accessibilityText('志愿者已在身边，结束求助')
            .onClick(() => {
              this.finish();
            })
        }

        if (this.showEmergency()) {
          Button(this.hasContact ? `拨打紧急联系人：${this.contactName}` : '设置紧急联系人')
            .width('100%')
            .height(72)
            .fontSize(22)
            .backgroundColor(this.hasContact ? Palette.TEXT : Palette.BUTTON_SECONDARY)
            .fontColor(this.hasContact ? Palette.ON_PRIMARY : Palette.TEXT)
            .accessibilityText(this.hasContact ? `拨打紧急联系人${this.contactName}` : '还没有设置紧急联系人，打开设置页添加')
            .accessibilityDescription(this.hasContact ? '打开拨号界面，由你确认后拨出' : '')
            .onClick(() => {
              this.callEmergency();
            })
          if (this.callNote.length > 0) {
            Text(this.callNote)
              .fontSize(18)
              .fontColor(Palette.TEXT)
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
