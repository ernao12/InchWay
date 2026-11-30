// 振动（规划 §7.5 振动词汇表）。模式是毫秒数组：偶数位振动、奇数位停顿。
// 模拟器上振动接口不可用（W0 实测），调用失败时记下来，界面改用振动波形条提示。
import { vibrator } from '@kit.SensorServiceKit';

function sleep(ms: number): Promise<void> {
  return new Promise<void>((resolve) => {
    setTimeout(resolve, ms);
  });
}

export class Haptics {
  /** 最近一次振动是否真的调用成功。 */
  available: boolean = true;
  private playing: boolean = false;

  async play(pattern: number[]): Promise<void> {
    if (this.playing) {
      return;
    }
    this.playing = true;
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
