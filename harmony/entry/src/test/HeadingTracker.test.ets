import { describe, it, expect } from '@ohos/hypium';
import { HEADING_HOLD_MS, HeadingTracker } from '../main/ets/alert/HeadingTracker';
import { Fix } from '../main/ets/common/Models';

// 测试坐标同 AlertEngine.test：北京市中心附近的公开示例点。纬度 1 度约 111 千米，经度 1 度约 85 千米。
const LAT: number = 39.914;
const LNG: number = 116.398;

/** 以测试点为原点，向东 east 米、向北 north 米的定位。 */
function at(east: number, north: number, headingDeg: number, speedMps: number, timeMs: number): Fix {
  const f: Fix = {
    lng: LNG + east / 85300, lat: LAT + north / 111000, headingDeg: headingDeg, speedMps: speedMps, timeMs: timeMs
  };
  return f;
}

export default function headingTrackerTest() {
  describe('HeadingTracker', () => {
    it('movingUsesFixHeading', 0, () => {
      const t: HeadingTracker = new HeadingTracker();
      const f: Fix = t.track(at(0, 0, 90, 1.2, 0));
      expect(f.headingKnown).assertTrue();
      expect(f.headingDeg).assertEqual(90);
    });

    it('holdsHeadingBrieflyAfterStopping', 0, () => {
      // 路口停下：10 秒内沿用停下前的航向，之后算未知（定位在静止时给的方向不可信）
      const t: HeadingTracker = new HeadingTracker();
      t.track(at(0, 0, 90, 1.2, 0));
      const stopped: Fix = t.track(at(0, 0, 0, 0, HEADING_HOLD_MS));
      expect(stopped.headingKnown).assertTrue();
      expect(stopped.headingDeg).assertEqual(90);
      const later: Fix = t.track(at(0, 0, 0, 0, HEADING_HOLD_MS + 1));
      expect(later.headingKnown).assertFalse();
    });

    it('displacementGivesHeadingWhenSlow', 0, () => {
      // 刚起步、速度不到 0.5 米每秒：走出 5 米以后用位移方向
      const t: HeadingTracker = new HeadingTracker();
      expect(t.track(at(0, 0, 0, 0, 0)).headingKnown).assertFalse();
      expect(t.track(at(3, 0, 0, 0.2, 2000)).headingKnown).assertFalse();
      const f: Fix = t.track(at(6, 0, 0, 0.2, 4000));
      expect(f.headingKnown).assertTrue();
      expect(Math.abs(f.headingDeg - 90) < 1).assertTrue();
      // 往北再走 6 米：航向跟着变成正北
      const north: Fix = t.track(at(6, 6, 0, 0.2, 8000));
      expect(Math.abs(north.headingDeg) < 1).assertTrue();
    });

    it('resetForgetsHeading', 0, () => {
      const t: HeadingTracker = new HeadingTracker();
      t.track(at(0, 0, 90, 1.2, 0));
      t.reset();
      expect(t.track(at(0, 0, 0, 0, 1000)).headingKnown).assertFalse();
    });

    it('doesNotChangeInput', 0, () => {
      const t: HeadingTracker = new HeadingTracker();
      const raw: Fix = at(0, 0, 45, 0, 0);
      t.track(raw);
      expect(raw.headingKnown === undefined).assertTrue();
      expect(raw.headingDeg).assertEqual(45);
    });
  });
}
