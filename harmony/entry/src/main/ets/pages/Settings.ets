// 设置：账号与服务器（FR-H11）、出行画像与定位方式、播报与振动偏好（FR-H06）、紧急联系人（FR-H12）。
// 密码只用来换令牌，不保存；紧急联系人只存在本机，不上传服务器。
import { FAR_M_MAX, FAR_M_MIN, NEAR_M } from '../alert/AlertEngine';
import { PATTERN_FAR, sampleText } from '../alert/Phrases';
import { appContext } from '../common/AppContext';
import { AppSettings, DEFAULT_BASE_URL } from '../common/AppSettings';
import { TravelProfile, VibrationLevel } from '../common/Models';
import {
  clampSpeechRate,
  normalizeContactName,
  normalizePhone,
  SPEECH_RATE_MAX,
  SPEECH_RATE_MIN,
  SPEECH_RATE_STEP,
  vibrationLabel
} from '../common/UserPrefs';
import { ChoiceButton } from '../components/ChoiceButton';
import { Palette } from '../components/Palette';
import { GroupCard } from '../components/GroupCard';
import { Waveform } from '../components/Waveform';
import { Haptics } from '../feedback/Haptics';
import { Speaker } from '../feedback/Speaker';
import { ApiError, grantConsent, login, revokeConsent } from '../net/ApiClient';
import { ConsentDialog, RevokeConsentDialog } from '../privacy/ConsentDialog';
import {
  ConsentView,
  formatConsentSpeech,
  formatConsentStatusText,
  formatDataItemsSummary,
  upsertConsentInList
} from '../privacy/ConsentFormat';
import { cacheConsentItem, clearConsentCache, fetchConsentList } from '../privacy/ConsentStore';

const FIRST_ALERT_STEP_M: number = 5;
const LEVELS: VibrationLevel[] = ['WEAK', 'NORMAL', 'STRONG'];

@Entry
@Component
struct Settings {
  @State baseUrl: string = DEFAULT_BASE_URL;
  @State username: string = '';
  @State password: string = '';
  @State profile: TravelProfile = 'VI';
  @State useReplay: boolean = true;
  @State loggedInAs: string = '';
  @State busy: boolean = false;
  @State message: string = '';
  @State speechRate: number = 1;
  @State vibration: VibrationLevel = 'NORMAL';
  @State firstAlert: number = 30;
  @State samplePattern: number[] = [];
  @State prefMessage: string = '';
  @State contactName: string = '';
  @State contactPhone: string = '';
  @State contactMessage: string = '';
  @State contactSaved: boolean = false;
  @State consents: ConsentView[] = [];
  @State consentLoading: boolean = false;
  @State consentBusy: boolean = false;
  @State consentMessage: string = '';
  @State consentError: boolean = false;

  private settings: AppSettings = new AppSettings();
  private speaker: Speaker = new Speaker();
  private haptics: Haptics = new Haptics();
  private consentDialog: CustomDialogController | undefined = undefined;
  private revokeDialog: CustomDialogController | undefined = undefined;

  async aboutToAppear(): Promise<void> {
    this.speaker.init();
    this.settings = await AppSettings.load(appContext());
    this.baseUrl = this.settings.baseUrl;
    this.username = this.settings.username;
    this.profile = this.settings.profile;
    this.useReplay = this.settings.useReplay;
    this.loggedInAs = this.settings.token.length > 0 ? this.settings.username : '';
    this.speechRate = this.settings.speechRate;
    this.vibration = this.settings.vibration;
    this.firstAlert = this.settings.firstAlertM();
    this.contactName = this.settings.emergencyName;
    this.contactPhone = this.settings.emergencyPhone;
    this.contactSaved = this.settings.hasEmergencyContact();
    if (this.settings.token.length > 0) {
      void this.loadConsents(true);
    }
  }

  onPageShow(): void {
    if (this.settings.token.length > 0) {
      void this.loadConsents(true);
    }
  }

  aboutToDisappear(): void {
    this.consentDialog?.close();
    this.consentDialog = undefined;
    this.revokeDialog?.close();
    this.revokeDialog = undefined;
    this.speaker.shutdown();
  }

  private async save(): Promise<boolean> {
    this.settings.baseUrl = this.baseUrl.trim();
    this.settings.profile = this.profile;
    this.settings.useReplay = this.useReplay;
    return await this.settings.save();
  }

  private async doLogin(): Promise<void> {
    if (this.username.trim().length === 0 || this.password.length === 0) {
      this.message = '请填写用户名和密码';
      return;
    }
    this.busy = true;
    this.message = '';
    try {
      const token: string = await login(this.baseUrl.trim(), this.username.trim(), this.password);
      this.settings.token = token;
      this.settings.username = this.username.trim();
      await this.save();
      this.password = '';
      this.loggedInAs = this.settings.username;
      this.message = '登录成功';
      clearConsentCache();
      void this.loadConsents(true);
      this.getUIContext().getPromptAction().showToast({ message: '登录成功' });
    } catch (e) {
      this.message = e instanceof ApiError ? `登录失败：${(e as ApiError).message}` : `登录失败：${e}`;
    } finally {
      this.busy = false;
    }
  }

  private selectProfile(p: TravelProfile): void {
    this.profile = p;
    this.settings.profile = p;
    this.firstAlert = this.settings.firstAlertM();
    this.save();
  }

  // ---------------------------------------------------------------- 播报与振动（FR-H06）

  /** 保存后用新设置试播一句，并按新的振动强度振动一次（模拟器上看波形条）。 */
  private async trySample(): Promise<void> {
    await this.save();
    this.speaker.stop();
    this.speaker.speak(sampleText(this.settings.firstAlertM()));
    this.samplePattern = Haptics.scaled(PATTERN_FAR);
    this.haptics.play(PATTERN_FAR);
  }

  /** 到边界时不再变，念出提示（超出范围的值存不进去）。 */
  private atLimit(text: string): void {
    this.prefMessage = text;
    this.speaker.stop();
    this.speaker.speak(text);
  }

  private changeRate(delta: number): void {
    const next: number = clampSpeechRate(this.speechRate + delta);
    if (next === this.speechRate) {
      this.atLimit(delta > 0 ? `已经是最快了，${SPEECH_RATE_MAX.toFixed(1)} 倍` : `已经是最慢了，${SPEECH_RATE_MIN.toFixed(1)} 倍`);
      return;
    }
    this.speechRate = next;
    this.settings.speechRate = next;
    this.prefMessage = '';
    this.trySample();
  }

  private selectVibration(level: VibrationLevel): void {
    this.vibration = level;
    this.settings.vibration = level;
    this.prefMessage = '';
    this.trySample();
  }

  private changeFirstAlert(delta: number): void {
    const before: number = this.settings.firstAlertM();
    const after: number = this.settings.setFirstAlertM(before + delta);
    if (after === before) {
      this.atLimit(delta > 0 ? `已经是最远了，${FAR_M_MAX} 米` : `已经是最近了，${FAR_M_MIN} 米`);
      return;
    }
    this.firstAlert = after;
    this.prefMessage = '';
    this.trySample();
  }

  // ---------------------------------------------------------------- 紧急联系人（FR-H12）

  private async saveContact(): Promise<void> {
    const name: string = normalizeContactName(this.contactName);
    const phone: string = normalizePhone(this.contactPhone);
    if (name.length === 0) {
      this.contactMessage = '请填写称呼，最多 20 个字';
      return;
    }
    if (phone.length === 0) {
      this.contactMessage = '电话号码格式不对：只能填数字，开头可以带加号，3 到 20 位';
      return;
    }
    this.settings.emergencyName = name;
    this.settings.emergencyPhone = phone;
    const ok: boolean = await this.save();
    this.contactName = name;
    this.contactPhone = phone;
    this.contactSaved = ok;
    this.contactMessage = ok ? `已保存紧急联系人：${name}` : '保存失败，请重试';
    this.speaker.speak(this.contactMessage);
  }

  private async clearContact(): Promise<void> {
    this.settings.emergencyName = '';
    this.settings.emergencyPhone = '';
    await this.save();
    this.contactName = '';
    this.contactPhone = '';
    this.contactSaved = false;
    this.contactMessage = '已清除紧急联系人';
  }

  // ---------------------------------------------------------------- 隐私与授权（SEC-05）

  private async loadConsents(forceRefresh: boolean): Promise<void> {
    if (this.settings.token.length === 0) {
      this.consents = [];
      return;
    }
    this.consentLoading = true;
    try {
      this.consents = await fetchConsentList(this.settings.baseUrl, this.settings.token, forceRefresh);
    } catch (e) {
      this.consentError = true;
      this.consentMessage = e instanceof ApiError ? (e as ApiError).message : `读取隐私授权失败：${e}`;
    } finally {
      this.consentLoading = false;
    }
  }

  private openGrantDialog(item: ConsentView): void {
    this.consentDialog?.close();
    const dialog: CustomDialogController = new CustomDialogController({
      builder: ConsentDialog({
        item: item,
        onAgree: () => {
          void this.doGrantConsent(item);
        },
        onDisagree: () => {}
      }),
      autoCancel: false
    });
    this.consentDialog = dialog;
    dialog.open();
    if (!this.speaker.screenReaderOn()) {
      this.speaker.speak(formatConsentSpeech(item));
    }
  }

  private openRevokeDialog(item: ConsentView): void {
    this.revokeDialog?.close();
    const dialog: CustomDialogController = new CustomDialogController({
      builder: RevokeConsentDialog({
        item: item,
        onConfirm: () => {
          void this.doRevokeConsent(item);
        },
        onCancel: () => {}
      }),
      autoCancel: false
    });
    this.revokeDialog = dialog;
    dialog.open();
  }

  private async doGrantConsent(item: ConsentView): Promise<void> {
    this.consentBusy = true;
    this.consentMessage = '';
    this.consentError = false;
    try {
      const updated: ConsentView = await grantConsent(this.settings.baseUrl, this.settings.token, item.scope);
      this.consents = upsertConsentInList(this.consents, updated);
      cacheConsentItem(this.settings.baseUrl, this.settings.token, updated);
      this.consentMessage = `已同意“${item.title}”`;
      this.speaker.speak(this.consentMessage);
    } catch (e) {
      this.consentError = true;
      this.consentMessage = e instanceof ApiError ? (e as ApiError).message : `提交同意失败：${e}`;
      this.speaker.speak(this.consentMessage);
    } finally {
      this.consentBusy = false;
    }
  }

  private async doRevokeConsent(item: ConsentView): Promise<void> {
    this.consentBusy = true;
    this.consentMessage = '';
    this.consentError = false;
    try {
      const updated: ConsentView = await revokeConsent(this.settings.baseUrl, this.settings.token, item.scope);
      this.consents = upsertConsentInList(this.consents, updated);
      cacheConsentItem(this.settings.baseUrl, this.settings.token, updated);
      this.consentMessage = `已撤回“${item.title}”`;
      this.speaker.speak(this.consentMessage);
    } catch (e) {
      this.consentError = true;
      this.consentMessage = e instanceof ApiError ? (e as ApiError).message : `撤回失败：${e}`;
      this.speaker.speak(this.consentMessage);
    } finally {
      this.consentBusy = false;
    }
  }

  // ---------------------------------------------------------------- 界面

  @Builder
  label(text: string) {
    Text(text)
      .fontSize(16)
      .fontColor(Palette.TEXT_SECONDARY)
      .width('100%')
  }

  @Builder
  stepper(minusText: string, plusText: string, what: string, onMinus: () => void, onPlus: () => void) {
    Row({ space: 12 }) {
      Button(minusText)
        .layoutWeight(1)
        .height(56)
        .fontSize(20)
        .backgroundColor(Palette.BUTTON_SECONDARY)
        .fontColor(Palette.TEXT)
        .accessibilityText(`${what}${minusText}`)
        .onClick(onMinus)
      Button(plusText)
        .layoutWeight(1)
        .height(56)
        .fontSize(20)
        .backgroundColor(Palette.BUTTON_SECONDARY)
        .fontColor(Palette.TEXT)
        .accessibilityText(`${what}${plusText}`)
        .onClick(onPlus)
    }
    .width('100%')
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
            .onClick(async () => {
              await this.save();
              this.getUIContext().getRouter().back();
            })
          Text('设置')
            .fontSize(24)
            .fontWeight(FontWeight.Bold)
            .margin({ left: 12 })
        }
        .width('100%')

        GroupCard({ title: '账号与服务器', note: this.loggedInAs.length > 0 ? `当前账号：${this.loggedInAs}` : '还没登录' }) {
          this.label('服务器地址')
          TextInput({ text: this.baseUrl, placeholder: DEFAULT_BASE_URL })
            .height(56)
            .fontSize(16)
            .backgroundColor(Palette.PAGE)
            .accessibilityText('服务器地址')
            .onChange((v: string) => {
              this.baseUrl = v;
            })
          this.label('用户名')
          TextInput({ text: this.username, placeholder: '用户名' })
            .height(56)
            .fontSize(18)
            .backgroundColor(Palette.PAGE)
            .accessibilityText('用户名')
            .onChange((v: string) => {
              this.username = v;
            })
          this.label('密码')
          TextInput({ text: this.password, placeholder: '密码' })
            .type(InputType.Password)
            .height(56)
            .fontSize(18)
            .backgroundColor(Palette.PAGE)
            .accessibilityText('密码')
            .onChange((v: string) => {
              this.password = v;
            })
          Button(this.busy ? '登录中…' : '登录')
            .width('100%')
            .height(64)
            .fontSize(22)
            .backgroundColor(Palette.PRIMARY)
            .enabled(!this.busy)
            .accessibilityText('登录')
            .onClick(() => {
              this.doLogin();
            })
          if (this.message.length > 0) {
            Text(this.message)
              .fontSize(16)
              .fontColor(this.message === '登录成功' ? Palette.SUCCESS : Palette.ERROR)
              .width('100%')
          }
        }

        GroupCard({ title: '出行画像与定位' }) {
          Row({ space: 12 }) {
            ChoiceButton({
              text: '视障', selected: this.profile === 'VI', onTap: () => {
                this.selectProfile('VI');
              }
            })
              .layoutWeight(1)
            ChoiceButton({
              text: '轮椅', selected: this.profile === 'WC', onTap: () => {
                this.selectProfile('WC');
              }
            })
              .layoutWeight(1)
          }
          .width('100%')
          Row() {
            Text('用轨迹回放代替实时定位（模拟器用）')
              .fontSize(18)
              .layoutWeight(1)
            Toggle({ type: ToggleType.Switch, isOn: this.useReplay })
              .accessibilityText('用轨迹回放代替实时定位')
              .onChange((on: boolean) => {
                this.useReplay = on;
                this.save();
              })
          }
          .width('100%')
          .height(64)
        }

        GroupCard({
          title: '播报与振动',
          note: '每次调整都会用新设置试播一句。读屏开着时，语音由读屏朗读，语速跟随读屏自己的设置'
        }) {
          Text(`语速：${this.speechRate.toFixed(1)} 倍`)
            .fontSize(20)
            .width('100%')
          this.stepper('慢一点', '快一点', '语速', () => {
            this.changeRate(-SPEECH_RATE_STEP);
          }, () => {
            this.changeRate(SPEECH_RATE_STEP);
          })

          Text(`振动强度：${vibrationLabel(this.vibration)}`)
            .fontSize(20)
            .width('100%')
          Row({ space: 8 }) {
            ForEach(LEVELS, (level: VibrationLevel) => {
              ChoiceButton({
                text: vibrationLabel(level), selected: this.vibration === level, buttonHeight: 56, onTap: () => {
                  this.selectVibration(level);
                }
              })
                .layoutWeight(1)
            }, (level: VibrationLevel) => level)
          }
          .width('100%')

          Text(`第一次提醒距离：${this.firstAlert} 米（${this.profile === 'VI' ? '视障' : '轮椅'}）`)
            .fontSize(20)
            .width('100%')
          this.stepper('近一点', '远一点', '第一次提醒距离', () => {
            this.changeFirstAlert(-FIRST_ALERT_STEP_M);
          }, () => {
            this.changeFirstAlert(FIRST_ALERT_STEP_M);
          })
          Text(`可调 ${FAR_M_MIN}–${FAR_M_MAX} 米；离障碍 ${NEAR_M} 米时还会再提醒一次`)
            .fontSize(15)
            .fontColor(Palette.TEXT_SECONDARY)
            .width('100%')

          if (this.samplePattern.length > 0) {
            Waveform({ pattern: this.samplePattern })
          }
          Button('再试播一次')
            .width('100%')
            .height(56)
            .fontSize(20)
            .backgroundColor(Palette.BUTTON_SECONDARY)
            .fontColor(Palette.TEXT)
            .accessibilityText('用当前设置再试播一次')
            .onClick(() => {
              this.trySample();
            })
          if (this.prefMessage.length > 0) {
            Text(this.prefMessage)
              .fontSize(16)
              .fontColor(Palette.ERROR)
              .width('100%')
          }
        }

        GroupCard({
          title: '紧急联系人',
          note: '只存在这台手机上，不上传服务器。呼叫志愿者时，没人接单或求助进行中都可以一键拨打'
        }) {
          this.label('称呼')
          TextInput({ text: this.contactName, placeholder: '比如：妈妈' })
            .height(56)
            .fontSize(18)
            .maxLength(20)
            .backgroundColor(Palette.PAGE)
            .accessibilityText('紧急联系人称呼')
            .onChange((v: string) => {
              this.contactName = v;
            })
          this.label('电话号码')
          TextInput({ text: this.contactPhone, placeholder: '手机或座机号码' })
            .type(InputType.PhoneNumber)
            .height(56)
            .fontSize(18)
            .maxLength(24)
            .backgroundColor(Palette.PAGE)
            .accessibilityText('紧急联系人电话号码')
            .onChange((v: string) => {
              this.contactPhone = v;
            })
          Row({ space: 12 }) {
            Button('保存')
              .layoutWeight(1)
              .height(64)
              .fontSize(22)
              .backgroundColor(Palette.PRIMARY)
              .accessibilityText('保存紧急联系人')
              .onClick(() => {
                this.saveContact();
              })
            if (this.contactSaved) {
              Button('清除')
                .layoutWeight(1)
                .height(64)
                .fontSize(22)
                .backgroundColor(Palette.BUTTON_SECONDARY)
                .fontColor(Palette.TEXT)
                .accessibilityText('清除紧急联系人')
                .onClick(() => {
                  this.clearContact();
                })
            }
          }
          .width('100%')
          if (this.contactMessage.length > 0) {
            Text(this.contactMessage)
              .fontSize(16)
              .fontColor(this.contactMessage.startsWith('已') ? Palette.SUCCESS : Palette.ERROR)
              .width('100%')
          }
        }

        GroupCard({
          title: '隐私与授权',
          note: '残障状况、求助记录与位置共享属于敏感个人信息，需单独同意，可随时在此查看或撤回'
        }) {
          if (this.loggedInAs.length === 0) {
            Text('登录后可查看和管理隐私与授权')
              .fontSize(16)
              .fontColor(Palette.TEXT_SECONDARY)
              .width('100%')
              .accessibilityText('登录后可查看和管理隐私与授权')
          } else {
            if (this.consentLoading && this.consents.length === 0) {
              Text('正在读取隐私授权状态…')
                .fontSize(16)
                .fontColor(Palette.TEXT_SECONDARY)
                .width('100%')
            }
            ForEach(this.consents, (item: ConsentView) => {
              Column({ space: 8 }) {
                Text(item.title)
                  .fontSize(19)
                  .fontWeight(FontWeight.Bold)
                  .fontColor(Palette.TEXT)
                  .width('100%')
                  .accessibilityLevel('yes')
                  .accessibilityText(`授权项：${item.title}`)
                Text(formatConsentStatusText(item))
                  .fontSize(16)
                  .fontColor(item.granted ? Palette.SUCCESS : Palette.TEXT_SECONDARY)
                  .width('100%')
                  .accessibilityLevel('yes')
                  .accessibilityText(`${item.title}，当前状态：${formatConsentStatusText(item)}`)
                Text(`用途：${item.purpose}`)
                  .fontSize(15)
                  .fontColor(Palette.TEXT)
                  .width('100%')
                  .accessibilityLevel('yes')
                  .accessibilityText(`用途：${item.purpose}`)
                Text(`涉及信息：${formatDataItemsSummary(item.dataItems)}`)
                  .fontSize(14)
                  .fontColor(Palette.TEXT_SECONDARY)
                  .width('100%')
                  .accessibilityLevel('yes')
                  .accessibilityText(`涉及信息：${formatDataItemsSummary(item.dataItems)}`)
                Text(`撤回后果：${item.revokeEffect}`)
                  .fontSize(14)
                  .fontColor(Palette.TEXT_SECONDARY)
                  .width('100%')
                  .accessibilityLevel('yes')
                  .accessibilityText(`撤回后果：${item.revokeEffect}`)
                Button(item.granted ? '撤回' : '同意')
                  .width('100%')
                  .height(56)
                  .fontSize(20)
                  .backgroundColor(item.granted ? Palette.BUTTON_SECONDARY : Palette.PRIMARY)
                  .fontColor(item.granted ? Palette.ERROR : Palette.ON_PRIMARY)
                  .enabled(!this.consentBusy)
                  .accessibilityText(item.granted ? `撤回${item.title}` : `同意${item.title}`)
                  .onClick(() => {
                    if (item.granted) {
                      this.openRevokeDialog(item);
                    } else {
                      this.openGrantDialog(item);
                    }
                  })
              }
              .width('100%')
              .padding(12)
              .borderRadius(12)
              .backgroundColor(Palette.PAGE)
            }, (item: ConsentView) => `${item.scope}-${item.granted}-${item.grantedAt ?? ''}-${item.revokedAt ?? ''}`)

            if (this.consentMessage.length > 0) {
              Text(this.consentMessage)
                .fontSize(16)
                .fontColor(this.consentError ? Palette.ERROR : Palette.SUCCESS)
                .width('100%')
                .accessibilityLevel('yes')
                .accessibilityText(this.consentMessage)
            }
          }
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
