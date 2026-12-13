import { describe, it, expect } from '@ohos/hypium';
import {
  AlertEngine,
  clampFarRange,
  FAR_M_MAX,
  FAR_M_MIN,
  FAR_M_VI,
  FAR_M_WC,
  MIN_INTERVAL_MS,
  relevantTo
} from '../main/ets/alert/AlertEngine';
import { angleDiff, bearingDeg, distanceM } from '../main/ets/alert/Geo';
import { PATTERN_DANGER, PATTERN_FAR, PATTERN_NEAR, sampleText } from '../main/ets/alert/Phrases';
import { Alert, Fix, Hazard, profileKey } from '../main/ets/common/Models';

// 测试坐标是北京市中心附近的公开示例点（与试点无关）。纬度 1 度约 111 千米，经度 1 度约 85 千米。
const LAT: number = 39.914;
const LNG: number = 116.398;
const DEG_PER_M_LNG: number = 1 / 85300;

function fixAt(metersWestOfHazard: number, timeMs: number): Fix {
  const f: Fix = { lng: LNG - metersWestOfHazard * DEG_PER_M_LNG, lat: LAT, headingDeg: 90, speedMps: 1.2, timeMs: timeMs };
  return f;
}

function hazard(id: number, severity: number, typeName: string, lng: number, lat: number,
  status: string = 'ACTIVE'): Hazard {
  const h: Hazard = { id: id, typeCode: 'A01', typeName: typeName, severity: severity, status: status, lng: lng, lat: lat };
  return h;
}

/** 指定分类编码的生效事件，位置固定在测试点。 */
function typed(id: number, typeCode: string, severity: number, typeName: string): Hazard {
  const h: Hazard = { id: id, typeCode: typeCode, typeName: typeName, severity: severity, status: 'ACTIVE', lng: LNG, lat: LAT };
  return h;
}

/** 航向未知的定位（静止或刚起步，OI-15）。 */
function unknownAt(metersWestOfHazard: number, timeMs: number): Fix {
  const f: Fix = {
    lng: LNG - metersWestOfHazard * DEG_PER_M_LNG, lat: LAT, headingDeg: 0, headingKnown: false, speedMps: 0,
    timeMs: timeMs
  };
  return f;
}

/** 分类字典里手动轮椅（WC_M）的影响（V3 种子数据）：A05 盲道导向错误 1、B01 缘石坡道缺失 BLOCK、A01 1.5。 */
function wheelchairEffects(): Map<string, string> {
  const m: Map<string, string> = new Map<string, string>();
  m.set('A05', '1');
  m.set('B01', 'BLOCK');
  m.set('A01', '1.5');
  return m;
}

export default function alertEngineTest() {
  describe('Geo', () => {
    it('distanceAndBearing', 0, () => {
      const d: number = distanceM(LNG, LAT, LNG + 100 * DEG_PER_M_LNG, LAT);
      expect(Math.abs(d - 100) < 1).assertTrue();
      expect(Math.abs(bearingDeg(LNG, LAT, LNG + 0.001, LAT) - 90) < 0.1).assertTrue();
      expect(Math.abs(bearingDeg(LNG, LAT, LNG, LAT + 0.001)) < 0.1).assertTrue();
      expect(angleDiff(10, 350)).assertEqual(20);
      expect(angleDiff(350, 10)).assertEqual(-20);
    });
  });

  describe('AlertEngine', () => {
    it('farThenNearOnce', 0, () => {
      const engine: AlertEngine = new AlertEngine('VI');
      const hs: Hazard[] = [hazard(1, 3, '盲道被车辆占压', LNG, LAT)];
      expect(engine.onFix(fixAt(40, 0), hs)).assertNull();
      const far: Alert | null = engine.onFix(fixAt(28, 10000), hs);
      expect(far !== null).assertTrue();
      expect((far as Alert).stage).assertEqual('FAR');
      expect((far as Alert).text).assertEqual('盲道被车辆占压，前方约 30 米');
      expect((far as Alert).pattern).assertDeepEquals(PATTERN_FAR);
      expect(engine.onFix(fixAt(20, 20000), hs)).assertNull();
      const near: Alert | null = engine.onFix(fixAt(8, 30000), hs);
      expect((near as Alert).stage).assertEqual('NEAR');
      expect((near as Alert).text).assertEqual('注意，盲道被车辆占压，8 米');
      expect((near as Alert).pattern).assertDeepEquals(PATTERN_NEAR);
      expect(engine.onFix(fixAt(5, 40000), hs)).assertNull();
    });

    it('behindIsIgnored', 0, () => {
      const engine: AlertEngine = new AlertEngine('VI');
      const hs: Hazard[] = [hazard(1, 3, '盲道被车辆占压', LNG, LAT)];
      // 已经走过去了：障碍在身后 20 米
      expect(engine.onFix(fixAt(-20, 0), hs)).assertNull();
    });

    it('wheelchairRangeIsLonger', 0, () => {
      const vi: AlertEngine = new AlertEngine('VI');
      const wc: AlertEngine = new AlertEngine('WC');
      const hs: Hazard[] = [hazard(1, 3, '坡道被阻挡', LNG, LAT)];
      expect(vi.onFix(fixAt(45, 0), hs)).assertNull();
      expect(wc.onFix(fixAt(45, 0), hs) !== null).assertTrue();
    });

    it('dangerFirstAndRateLimited', 0, () => {
      const engine: AlertEngine = new AlertEngine('VI');
      const hs: Hazard[] = [
        hazard(1, 3, '盲道被车辆占压', LNG, LAT),
        hazard(2, 5, '井盖缺失', LNG + 2 * DEG_PER_M_LNG, LAT)
      ];
      const first: Alert | null = engine.onFix(fixAt(25, 0), hs);
      expect((first as Alert).eventId).assertEqual(2);
      expect((first as Alert).text).assertEqual('危险：前方井盖缺失，27 米，请停下');
      expect((first as Alert).pattern).assertDeepEquals(PATTERN_DANGER);
      expect(engine.onFix(fixAt(24, MIN_INTERVAL_MS - 1), hs)).assertNull();
      const second: Alert | null = engine.onFix(fixAt(23, MIN_INTERVAL_MS), hs);
      expect((second as Alert).eventId).assertEqual(1);
    });

    it('sideAdvice', 0, () => {
      const engine: AlertEngine = new AlertEngine('VI');
      // 障碍在行进方向右前方（南侧 5 米、前方 20 米）：建议靠左
      const hs: Hazard[] = [hazard(1, 3, '盲道被车辆占压', LNG, LAT - 5 / 111000)];
      const a: Alert | null = engine.onFix(fixAt(20, 0), hs);
      expect((a as Alert).text).assertEqual('盲道被车辆占压，前方约 20 米，建议靠左');
    });

    it('pendingNeedsSeverity4', 0, () => {
      // 疑似事件：严重度 3 不播；严重度 4 播，并说“可能有……（待确认）”
      const minor: AlertEngine = new AlertEngine('VI');
      expect(minor.onFix(fixAt(28, 0), [hazard(1, 3, '盲道被车辆占压', LNG, LAT, 'PENDING')])).assertNull();
      const major: AlertEngine = new AlertEngine('VI');
      const hs: Hazard[] = [hazard(2, 4, '施工围挡或临时封闭', LNG, LAT, 'PENDING')];
      const far: Alert | null = major.onFix(fixAt(28, 0), hs);
      expect((far as Alert).text).assertEqual('可能有施工围挡或临时封闭（待确认），前方约 30 米');
      expect((far as Alert).pattern).assertDeepEquals(PATTERN_FAR);
      const near: Alert | null = major.onFix(fixAt(8, 10000), hs);
      expect((near as Alert).text).assertEqual('注意，可能有施工围挡或临时封闭（待确认），8 米');
    });

    it('pendingDangerStillSaysStop', 0, () => {
      const engine: AlertEngine = new AlertEngine('VI');
      const hs: Hazard[] = [hazard(1, 5, '井盖缺失', LNG, LAT, 'PENDING')];
      const a: Alert | null = engine.onFix(fixAt(25, 0), hs);
      expect((a as Alert).text).assertEqual('危险：前方可能有井盖缺失（待确认），25 米，请停下');
      expect((a as Alert).pattern).assertDeepEquals(PATTERN_DANGER);
    });

    it('activeOutranksIgnoredPendingAndOtherStatuses', 0, () => {
      const engine: AlertEngine = new AlertEngine('VI');
      const hs: Hazard[] = [
        hazard(1, 3, '盲道被车辆占压', LNG, LAT, 'PENDING'),
        hazard(2, 4, '坡道被阻挡', LNG, LAT, 'EXPIRED'),
        hazard(3, 3, '人行道被占、净宽不足', LNG + 2 * DEG_PER_M_LNG, LAT)
      ];
      const a: Alert | null = engine.onFix(fixAt(25, 0), hs);
      expect((a as Alert).eventId).assertEqual(3);
      // 只剩被忽略的两个：再等一个间隔也不会播
      expect(engine.onFix(fixAt(24, MIN_INTERVAL_MS), hs)).assertNull();
    });

    it('firstAlertDistanceIsAdjustable', 0, () => {
      // FR-H06：第一次提醒距离可调，超出 20–60 米的夹到边界，没设置或不是数字时按画像默认
      const hs: Hazard[] = [hazard(1, 3, '盲道被车辆占压', LNG, LAT)];
      const far: AlertEngine = new AlertEngine('VI', { farRangeM: 50 });
      expect(far.farRange()).assertEqual(50);
      expect(far.onFix(fixAt(45, 0), hs) !== null).assertTrue();
      expect(new AlertEngine('VI', { farRangeM: 100 }).farRange()).assertEqual(FAR_M_MAX);
      const near: AlertEngine = new AlertEngine('WC', { farRangeM: 5 });
      expect(near.farRange()).assertEqual(FAR_M_MIN);
      expect(near.onFix(fixAt(25, 0), hs)).assertNull();
      expect(near.onFix(fixAt(18, 1000), hs) !== null).assertTrue();
      expect(new AlertEngine('WC').farRange()).assertEqual(FAR_M_WC);
      expect(new AlertEngine('VI', { farRangeM: Number.NaN }).farRange()).assertEqual(FAR_M_VI);
      expect(clampFarRange(32.4)).assertEqual(32);
      expect(Number.isNaN(clampFarRange(Number.POSITIVE_INFINITY))).assertTrue();
      expect(sampleText(32)).assertEqual('盲道被车辆占压，前方约 30 米，建议靠左');
    });

    it('relevantTo', 0, () => {
      expect(relevantTo(undefined)).assertTrue();
      expect(relevantTo('')).assertTrue();
      expect(relevantTo('BLOCK')).assertTrue();
      expect(relevantTo('SLOPE_RULE')).assertTrue();
      expect(relevantTo('1.5')).assertTrue();
      expect(relevantTo('1')).assertFalse();
      expect(relevantTo('1.0')).assertFalse();
      expect(relevantTo('unexpected')).assertTrue();
      expect(profileKey('VI')).assertEqual('VI');
      expect(profileKey('WC')).assertEqual('WC_M');
    });

    it('profileFilter', 0, () => {
      // OI-15：对轮椅没有影响的盲道问题不播；不可通行的要播
      const wc: AlertEngine = new AlertEngine('WC', { effects: wheelchairEffects() });
      expect(wc.onFix(fixAt(28, 0), [typed(1, 'A05', 3, '盲道导向错误')])).assertNull();
      const blocked: Alert | null = wc.onFix(fixAt(28, 10000), [typed(2, 'B01', 4, '缘石坡道缺失')]);
      expect((blocked as Alert).eventId).assertEqual(2);
      // 严重度 5 不论画像都播
      const danger: Alert | null = new AlertEngine('WC', { effects: wheelchairEffects() })
        .onFix(fixAt(28, 0), [typed(3, 'A05', 5, '盲道导向错误')]);
      expect((danger as Alert).eventId).assertEqual(3);
      // 字典里没有的分类照常播；字典换上之前不过滤
      const unknown: Alert | null = new AlertEngine('WC', { effects: wheelchairEffects() })
        .onFix(fixAt(28, 0), [typed(4, 'E42', 3, '其他障碍')]);
      expect(unknown !== null).assertTrue();
      const late: AlertEngine = new AlertEngine('WC');
      expect(late.onFix(fixAt(28, 0), [typed(5, 'A05', 3, '盲道导向错误')]) !== null).assertTrue();
      late.setEffects(wheelchairEffects());
      expect(late.onFix(fixAt(27, 10000), [typed(6, 'A05', 3, '盲道导向错误')])).assertNull();
    });

    it('unknownHeadingOnlyNearWithoutDirection', 0, () => {
      // OI-15：航向未知时分不出前后，只提醒 10 米内的，不说“前方”，不给左右建议
      const engine: AlertEngine = new AlertEngine('VI');
      const hs: Hazard[] = [hazard(1, 3, '盲道被车辆占压', LNG, LAT - 3 / 111000)];
      expect(engine.onFix(unknownAt(20, 0), hs)).assertNull();
      const near: Alert | null = engine.onFix(unknownAt(-8, 1000), hs);
      expect((near as Alert).stage).assertEqual('NEAR');
      expect((near as Alert).text).assertEqual('注意，盲道被车辆占压，9 米');
      const danger: Alert | null = new AlertEngine('VI').onFix(unknownAt(6, 0), [hazard(2, 5, '井盖缺失', LNG, LAT)]);
      expect((danger as Alert).text).assertEqual('危险：附近井盖缺失，6 米，请停下');
    });
  });
}
