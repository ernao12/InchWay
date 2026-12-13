// 盲道偏离提示的时间平滑（FR-H07，规划 §6.4.2 第 6 步）。纯逻辑，单测覆盖；和 ml/tactile/tactile_cv.py 的 DriftSmoother 一致：
//   - 偏左、偏右、居中连续 5 帧（每秒 5 帧时 1 秒）才切换；丢失要连续 15 帧（3 秒），盲道被行人、落叶挡一下不报；
//   - 切到偏左、偏右时提示，一直偏着每 6 秒再提示一次；切到丢失时提示一次，两次丢失提示至少隔 10 秒；
//   - 任意两次提示至少隔 3 秒，冷却中切换的状态等冷却结束再提示；回到居中不提示（页面用轻振确认）。
import { DriftState } from './TactileCv';

export const CONFIRM_FRAMES: number = 5;
export const LOST_CONFIRM_FRAMES: number = 15;
export const COOLDOWN_MS: number = 3000;
export const REPEAT_MS: number = 6000;
export const LOST_GAP_MS: number = 10000;

export class DriftSmoother {
  /** 确认后的状态。 */
  state: DriftState = 'CENTER';
  private candidate: DriftState = 'CENTER';
  private count: number = 0;
  private pending: boolean = false;
  private lastPromptMs: number = Number.NEGATIVE_INFINITY;
  private lastLostMs: number = Number.NEGATIVE_INFINITY;

  reset(): void {
    this.state = 'CENTER';
    this.candidate = 'CENTER';
    this.count = 0;
    this.pending = false;
    this.lastPromptMs = Number.NEGATIVE_INFINITY;
    this.lastLostMs = Number.NEGATIVE_INFINITY;
  }

  /** 输入一帧的判定（timeMs 是帧的时间），需要提示时返回要提示的状态，否则返回 null。 */
  update(timeMs: number, observed: DriftState): DriftState | null {
    if (observed === this.candidate) {
      this.count++;
    } else {
      this.candidate = observed;
      this.count = 1;
    }
    const needed: number = observed === 'LOST' ? LOST_CONFIRM_FRAMES : CONFIRM_FRAMES;
    if (this.count >= needed && observed !== this.state) {
      this.state = observed;
      this.pending = observed === 'LEFT' || observed === 'RIGHT'
        || (observed === 'LOST' && timeMs - this.lastLostMs >= LOST_GAP_MS);
    }
    const drifting: boolean = this.state === 'LEFT' || this.state === 'RIGHT';
    const due: boolean = this.pending || (drifting && timeMs - this.lastPromptMs >= REPEAT_MS);
    if (!due || timeMs - this.lastPromptMs < COOLDOWN_MS) {
      return null;
    }
    this.pending = false;
    this.lastPromptMs = timeMs;
    if (this.state === 'LOST') {
      this.lastLostMs = timeMs;
    }
    return this.state;
  }
}
