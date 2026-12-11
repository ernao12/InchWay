// 振动（规划 §7.5 振动词汇表）。模式是毫秒数组：偶数位振动、奇数位停顿；强度按设置页的弱、标准、强换算（FR-H06）。
// 模拟器上振动接口不可用（W0 实测），调用失败时记下来，界面改用振动波形条提示。
import { vibrator } from '@kit.SensorServiceKit';
import { parseVibrationLevel, scalePattern, VIBRATION_LEVEL_KEY } from '../common/UserPrefs';

function sleep(ms: number): Promise<void> {
  return new Promise<void>((resolve) => {
    setTimeout(resolve, ms);
  });
}

export class Haptics {
  /** 最近一次振动是否真的调用成功。 */
  available: boolean = true;
  private playing: boolean = false;

  /** 按设置页的振动强度（FR-H06）换算后的模式：界面的波形条和真实振动都用它。 */
  static scaled(pattern: number[]): number[] {
    return scalePattern(pattern, parseVibrationLevel(AppStorage.get<string>(VIBRATION_LEVEL_KEY) ?? 'NORMAL'));
  }

  /** 播放振动模式；传入的是没换算过的模式，这里按振动强度换算。 */
  async play(raw: number[]): Promise<void> {
    if (this.playing) {
      return;
    }
    this.playing = true;
    const pattern: number[] = Haptics.scaled(raw);
    try {
      for (let i = 0; i < pattern.length; i++) {
        if (i % 2 === 0) {
          try {
            const effect: vibrator.VibrateTime = { type: 'time', duration: pattern[i] };
            const attr: vibrator.VibrateAttribute = { id: 0, usage: 'notification' };
            await vibrator.startVibration(effect, attr);
            this.available = true;
          } catch (e) {
            this.available = false;
          }
        }
        await sleep(pattern[i]);
      }
    } finally {
      this.playing = false;
    }
  }
}

/** 振动模式的读屏说明，如“长振 1 次”“短振 3 次”。 */
export function describePattern(pattern: number[]): string {
  const pulses: number[] = pattern.filter((v: number, i: number) => i % 2 === 0);
  if (pulses.length === 0) {
    return '无振动';
  }
  const longest: number = Math.max(...pulses);
  const kind: string = longest >= 500 ? '强振' : longest >= 250 ? '长振' : '短振';
  return `${kind} ${pulses.length} 次`;
}
