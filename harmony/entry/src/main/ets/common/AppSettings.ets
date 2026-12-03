// 应用设置（存在 preferences 里）：服务器地址、登录令牌、出行画像、是否用轨迹回放。
import { common } from '@kit.AbilityKit';
import { preferences } from '@kit.ArkData';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { TravelProfile } from './Models';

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

  private store: preferences.Preferences | undefined = undefined;

  /** 读设置；存储打不开或读失败时用默认值。 */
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
    } catch (e) {
      hilog.warn(0x0001, 'INCHWAY', 'load settings failed: %{public}s', JSON.stringify(e));
    }
    return s;
  }

  /** 保存设置；失败返回 false。 */
  async save(): Promise<boolean> {
    if (this.store === undefined) {
      return false;
    }
    try {
      this.store.putSync('baseUrl', this.baseUrl);
      this.store.putSync('token', this.token);
      this.store.putSync('username', this.username);
      this.store.putSync('profile', this.profile);
      this.store.putSync('useReplay', this.useReplay);
      await this.store.flush();
      return true;
    } catch (e) {
      hilog.warn(0x0001, 'INCHWAY', 'save settings failed: %{public}s', JSON.stringify(e));
      return false;
    }
  }
}
