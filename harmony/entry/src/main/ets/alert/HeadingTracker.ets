// 航向判定（OI-15，纯逻辑，单测覆盖）。定位给出的运动方向只在走动时可靠，静止或刚起步时会乱跳：
//   1. 速度 ≥ 0.5 米每秒：用定位给出的方向；
//   2. 速度不够，但离上一个可靠点已经走出 5 米：用这段位移的方向；
//   3. 都不满足，最后一次可靠航向在 10 秒内：沿用它（比如路口停一下）；
//   4. 否则标记为航向未知。预警引擎这时分不出前后，只提醒 10 米内的障碍，不说“前方”，也不给左右建议。
import { Fix } from '../common/Models';
import { bearingDeg, distanceM } from './Geo';

export const MIN_HEADING_SPEED_MPS: number = 0.5;
export const MIN_DISPLACEMENT_M: number = 5;
export const HEADING_HOLD_MS: number = 10000;

export class HeadingTracker {
  private anchorLng: number = Number.NaN;
  private anchorLat: number = Number.NaN;
  private lastHeading: number = 0;
  private lastHeadingMs: number = Number.NEGATIVE_INFINITY;

  /** 重新开始一次出行。 */
  reset(): void {
    this.anchorLng = Number.NaN;
    this.anchorLat = Number.NaN;
    this.lastHeading = 0;
    this.lastHeadingMs = Number.NEGATIVE_INFINITY;
  }

  /** 返回带上可靠航向和 headingKnown 的定位（不改传入的对象）。 */
  track(fix: Fix): Fix {
    if (Number.isNaN(this.anchorLng)) {
      this.anchorLng = fix.lng;
      this.anchorLat = fix.lat;
    }
    let heading: number = fix.headingDeg;
    let known: boolean = false;
    if (fix.speedMps >= MIN_HEADING_SPEED_MPS && Number.isFinite(fix.headingDeg)) {
      known = true;
      this.remember(heading, fix);
    } else if (distanceM(this.anchorLng, this.anchorLat, fix.lng, fix.lat) >= MIN_DISPLACEMENT_M) {
      heading = bearingDeg(this.anchorLng, this.anchorLat, fix.lng, fix.lat);
      known = true;
      this.remember(heading, fix);
    } else if (fix.timeMs - this.lastHeadingMs <= HEADING_HOLD_MS) {
      heading = this.lastHeading;
      known = true;
    }
    const out: Fix = {
      lng: fix.lng,
      lat: fix.lat,
      headingDeg: known ? heading : 0,
      headingKnown: known,
      speedMps: fix.speedMps,
      timeMs: fix.timeMs
    };
    return out;
  }

  /** 记下可靠航向，并把位移的起点挪到当前位置。沿用旧航向时不更新时间，所以最多沿用 10 秒。 */
  private remember(heading: number, fix: Fix): void {
    this.lastHeading = heading;
    this.lastHeadingMs = fix.timeMs;
    this.anchorLng = fix.lng;
    this.anchorLat = fix.lat;
  }
}
