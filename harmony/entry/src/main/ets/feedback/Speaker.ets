// 语音输出（规划 §7.5 无障碍规范第 6 条）：读屏开着时走无障碍播报通道，关着时用语音合成，避免两路声音同时说话。
import { accessibility } from '@kit.AccessibilityKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { textToSpeech } from '@kit.CoreSpeechKit';
import { clampSpeechRate, SPEECH_RATE_DEFAULT, SPEECH_RATE_KEY } from '../common/UserPrefs';

const DOMAIN: number = 0x0001;
const BUNDLE: string = 'com.inchway.assist';
/** 最近一次播报的文字（AppStorage），首页“重复播报”读它。 */
export const LAST_SPOKEN_KEY: string = 'lastSpoken';

export class Speaker {
  private engine: textToSpeech.TextToSpeechEngine | undefined = undefined;
  private seq: number = 0;

  /** 创建语音合成引擎；失败时只用读屏播报和界面文字。 */
  async init(): Promise<boolean> {
    if (this.engine !== undefined) {
      return true;
    }
    try {
      const extra: Record<string, Object> = { 'style': 'interaction-broadcast', 'locate': 'CN', 'name': 'InchWay' };
      const params: textToSpeech.CreateEngineParams = { language: 'zh-CN', person: 0, online: 1, extraParams: extra };
      this.engine = await textToSpeech.createEngine(params);
      return true;
    } catch (e) {
      const err: BusinessError = e as BusinessError;
      hilog.warn(DOMAIN, 'INCHWAY', 'tts init failed: %{public}d %{public}s', err.code, err.message);
      return false;
    }
  }

  /** 读屏（触摸浏览）是否开着。 */
  screenReaderOn(): boolean {
    try {
      return accessibility.isOpenTouchGuideSync();
    } catch (e) {
      return false;
    }
  }

  speak(text: string): void {
    AppStorage.setOrCreate<string>(LAST_SPOKEN_KEY, text);
    if (this.screenReaderOn()) {
      this.announce(text);
      return;
    }
    if (this.engine === undefined) {
      return;
    }
    try {
      // 语速取设置页的值（FR-H06）；读屏开着时走上面的无障碍播报，语速跟随读屏自己的设置
      const rate: number = clampSpeechRate(AppStorage.get<number>(SPEECH_RATE_KEY) ?? SPEECH_RATE_DEFAULT);
      const extra: Record<string, Object> = {
        'queueMode': 0, 'speed': rate, 'volume': 2, 'pitch': 1, 'languageContext': 'zh-CN',
        'audioType': 'pcm', 'soundChannel': 3, 'playType': 1
      };
      this.seq++;
      const params: textToSpeech.SpeakParams = { requestId: `inchway-${Date.now()}-${this.seq}`, extraParams: extra };
      this.engine.speak(text, params);
    } catch (e) {
      const err: BusinessError = e as BusinessError;
      hilog.warn(DOMAIN, 'INCHWAY', 'tts speak failed: %{public}d %{public}s', err.code, err.message);
    }
  }

  stop(): void {
    try {
      this.engine?.stop();
    } catch (e) {
      // 没有正在播的内容时 stop 会报错，忽略
    }
  }

  shutdown(): void {
    try {
      this.engine?.shutdown();
    } catch (e) {
      // 关闭失败不影响退出
    }
    this.engine = undefined;
  }

  private announce(text: string): void {
    try {
      const info: accessibility.EventInfo = new accessibility.EventInfo('announceForAccessibility', BUNDLE, 'common');
      info.textAnnouncedForAccessibility = text;
      accessibility.sendAccessibilityEvent(info);
    } catch (e) {
      const err: BusinessError = e as BusinessError;
      hilog.warn(DOMAIN, 'INCHWAY', 'announce failed: %{public}d %{public}s', err.code, err.message);
    }
  }
}
