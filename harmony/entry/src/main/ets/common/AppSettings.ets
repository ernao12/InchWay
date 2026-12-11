// 应用设置（存在 preferences 里，只在本机）：服务器地址、登录令牌、出行画像、是否用轨迹回放，
// 播报与振动偏好（FR-H06），紧急联系人（FR-H12，不上传服务器）。
import { common } from '@kit.AbilityKit';
import { preferences } from '@kit.ArkData';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { clampFarRange, defaultFarRange } from '../alert/AlertEngine';
import { TravelProfile, VibrationLevel } from './Models';
import {
  clampSpeechRate,
  normalizeContactName,
  normalizePhone,
  parseVibrationLevel,
  SPEECH_RATE_DEFAULT,
  SPEECH_RATE_KEY,
  VIBRATION_LEVEL_KEY
} from './UserPrefs';

const STORE: string = 'inchway_settings';
/** 模拟器默认：配合 hdc rport tcp:8080 tcp:18080 访问电脑上的后端（电脑上后端默认 18080）。 */
export const DEFAULT_BASE_URL: string = 'http://127.0.0.1:8080/api/v1';

export class AppSettings {
  baseUrl: string = DEFAULT_BASE_URL;
  token: string = '';
  username: string = '';
  profile: TravelProfile = 'VI';
  /** 模拟器上默认用轨迹回放（规划 §6.4、§7.5 回放源）。 */
  useReplay: boolean = true;
  /** 语速 0.5–2.0 倍（FR-H06）。 */
  speechRate: number = SPEECH_RATE_DEFAULT;
  vibration: VibrationLevel = 'NORMAL';
  /** 两种画像各自的第一次提醒距离（米），20–60（FR-H06）。 */
  firstAlertVI: number = defaultFarRange('VI');
  firstAlertWC: number = defaultFarRange('WC');
  /** 紧急联系人（FR-H12）：只存在本机。 */
  emergencyName: string = '';
  emergencyPhone: string = '';
  /** 第一次使用红绿灯辅助时确认过免责声明（FR-H08）。 */
  lightDisclaimerAccepted: boolean = false;

  private store: preferences.Preferences | undefined = undefined;

  /** 读设置；存储打不开或读失败时用默认值。读出的偏好同时写进 AppStorage，播报时立即用上。 */
  static async load(context: common.Context): Promise<AppSettings> {
    const s: AppSettings = new AppSettings();
    try {
      const store: preferences.Preferences = await preferences.getPreferences(context, STORE);
      s.store = store;
      s.baseUrl = store.getSync('baseUrl', DEFAULT_BASE_URL) as string;
      s.token = store.getSync('token', '') as string;
      s.username = store.getSync('username', '') as string;
      s.profile = (store.getSync('profile', 'VI') as string) === 'WC' ? 'WC' : 'VI';
      s.useReplay = store.getSync('useReplay', true) as boolean;
      s.speechRate = clampSpeechRate(store.getSync('speechRate', SPEECH_RATE_DEFAULT) as number);
      s.vibration = parseVibrationLevel(store.getSync('vibration', 'NORMAL') as string);
      s.firstAlertVI = AppSettings.range(store.getSync('firstAlertVI', defaultFarRange('VI')) as number, 'VI');
      s.firstAlertWC = AppSettings.range(store.getSync('firstAlertWC', defaultFarRange('WC')) as number, 'WC');
      s.emergencyName = normalizeContactName(store.getSync('emergencyName', '') as string);
      s.emergencyPhone = normalizePhone(store.getSync('emergencyPhone', '') as string);
      s.lightDisclaimerAccepted = store.getSync('lightDisclaimerAccepted', false) as boolean;
    } catch (e) {
      hilog.warn(0x0001, 'INCHWAY', 'load settings failed: %{public}s', JSON.stringify(e));
    }
    s.publish();
    return s;
  }

  private static range(m: number, profile: TravelProfile): number {
    const r: number = clampFarRange(m);
    return Number.isNaN(r) ? defaultFarRange(profile) : r;
  }

  /** 当前画像的第一次提醒距离。 */
  firstAlertM(): number {
    return this.profile === 'VI' ? this.firstAlertVI : this.firstAlertWC;
  }

  /** 设置当前画像的第一次提醒距离，超出 20–60 米时夹到边界；返回实际存下的值。 */
  setFirstAlertM(m: number): number {
    const r: number = AppSettings.range(m, this.profile);
    if (this.profile === 'VI') {
      this.firstAlertVI = r;
    } else {
      this.firstAlertWC = r;
    }
    return r;
  }

  hasEmergencyContact(): boolean {
    return this.emergencyPhone.length > 0;
  }

  /** 保存设置；失败返回 false。超出范围的偏好先夹到范围内再存，存不进非法值（FR-H06 验收标准）。 */
  async save(): Promise<boolean> {
    this.speechRate = clampSpeechRate(this.speechRate);
    this.firstAlertVI = AppSettings.range(this.firstAlertVI, 'VI');
    this.firstAlertWC = AppSettings.range(this.firstAlertWC, 'WC');
    this.publish();
    if (this.store === undefined) {
      return false;
    }
    try {
      this.store.putSync('baseUrl', this.baseUrl);
      this.store.putSync('token', this.token);
      this.store.putSync('username', this.username);
      this.store.putSync('profile', this.profile);
      this.store.putSync('useReplay', this.useReplay);
      this.store.putSync('speechRate', this.speechRate);
      this.store.putSync('vibration', this.vibration);
      this.store.putSync('firstAlertVI', this.firstAlertVI);
      this.store.putSync('firstAlertWC', this.firstAlertWC);
      this.store.putSync('emergencyName', this.emergencyName);
      this.store.putSync('emergencyPhone', this.emergencyPhone);
      this.store.putSync('lightDisclaimerAccepted', this.lightDisclaimerAccepted);
      await this.store.flush();
      return true;
    } catch (e) {
      hilog.warn(0x0001, 'INCHWAY', 'save settings failed: %{public}s', JSON.stringify(e));
      return false;
    }
  }

  /** 把语速和振动强度写进 AppStorage，各页面的 Speaker、Haptics 下一次播报就用上。 */
  private publish(): void {
    AppStorage.setOrCreate<number>(SPEECH_RATE_KEY, this.speechRate);
    AppStorage.setOrCreate<string>(VIBRATION_LEVEL_KEY, this.vibration);
  }
}
