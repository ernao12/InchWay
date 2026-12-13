// TC-M11-14 预警首次播报的距离（KPI-10：≥ 20 米）的回放驱动测试。
// 轨迹按出行模式同样的方式回放：Track.interpolate 每秒给一个点，HeadingTracker 判航向，交给 AlertEngine，
// 记下每个障碍第一次播报时离它多远。没有录制真实轨迹（不实地采集），用两条合成轨迹：
//   ① 演示轨迹（rawfile/replay/demo-track.json 的 9 个点：北京市中心的公开示例点，向东走约 340 米，1.2 米每秒）；
//   ② 先向东 120 米、再向北 120 米的转弯轨迹，检验转弯后航向更新时的首次播报距离。
// 出行模式开始时就按 500 米半径取到附近事件，这里假定障碍一开始就已知，不模拟拉取的时机。
import { describe, it, expect } from '@ohos/hypium';
import { AlertEngine, FAR_M_VI, FAR_M_WC } from '../main/ets/alert/AlertEngine';
import { HeadingTracker } from '../main/ets/alert/HeadingTracker';
import { Alert, Fix, Hazard, TravelProfile } from '../main/ets/common/Models';
import { interpolate, TrackPoint } from '../main/ets/sensors/Track';

const LNG0: number = 116.3965;
const LAT0: number = 39.91405;
const M_PER_DEG_LAT: number = 111320;
const M_PER_DEG_LNG: number = 111320 * Math.cos(LAT0 * Math.PI / 180);
/** KPI-10 的下限（米）。 */
const KPI_10_M: number = 20;
/** 回放每秒一个点、1.2 米每秒：第一次进入提醒距离时最多已经走进 1.2 米。 */
const STEP_M: number = 1.2;

function point(eastM: number, northM: number, t: number): TrackPoint {
  const p: TrackPoint = { lng: LNG0 + eastM / M_PER_DEG_LNG, lat: LAT0 + northM / M_PER_DEG_LAT, t: t };
  return p;
}

/** 和 rawfile/replay/demo-track.json 相同的 9 个点。 */
function demoTrack(): TrackPoint[] {
  const points: TrackPoint[] = [];
  for (let i: number = 0; i <= 8; i++) {
    const p: TrackPoint = { lng: LNG0 + 0.0005 * i, lat: LAT0, t: Math.round(356 * i) / 10 };
    points.push(p);
  }
  return points;
}

/** 向东 120 米、再向北 120 米，1.2 米每秒。 */
function turnTrack(): TrackPoint[] {
  return [point(0, 0, 0), point(120, 0, 100), point(120, 120, 200)];
}

function hazard(id: number, typeCode: string, typeName: string, severity: number, status: string, eastM: number,
  northM: number): Hazard {
  const h: Hazard = {
    id: id, typeCode: typeCode, typeName: typeName, severity: severity, status: status,
    lng: LNG0 + eastM / M_PER_DEG_LNG, lat: LAT0 + northM / M_PER_DEG_LAT
  };
  return h;
}

/** 分类字典（V3 种子数据）里视障画像的影响，只列用到的类型。 */
function viEffects(): Map<string, string> {
  const m: Map<string, string> = new Map<string, string>();
  m.set('A01', '3');
  m.set('A05', '4');
  m.set('B01', '1');
  m.set('C02', 'BLOCK');
  m.set('C03', '3');
  return m;
}

/** 分类字典里手动轮椅（WC_M）的影响。 */
function wheelchairEffects(): Map<string, string> {
  const m: Map<string, string> = new Map<string, string>();
  m.set('A01', '1.5');
  m.set('A05', '1');
  m.set('B01', 'BLOCK');
  m.set('C02', 'BLOCK');
  m.set('C03', '3');
  return m;
}

/** 演示轨迹沿线的障碍：前方的、相隔 3 米的两个、和视障无关的、在路边不在前方的、危险的。 */
function demoHazards(): Hazard[] {
  return [
    hazard(1, 'A01', '盲道被车辆占压', 3, 'ACTIVE', 60, 0),
    hazard(2, 'C02', '施工围挡或临时封闭', 4, 'ACTIVE', 150, 0),
    hazard(3, 'C03', '路面坑洼', 4, 'PENDING', 153, 0),
    hazard(4, 'B01', '缘石坡道缺失', 3, 'ACTIVE', 220, 0),
    hazard(5, 'A05', '盲道导向错误', 2, 'ACTIVE', 200, 25),
    hazard(6, 'C03', '井盖缺失', 5, 'ACTIVE', 300, 0)
  ];
}

/** 回放一遍，返回每个障碍第一次播报时的预警（事件编号 → 预警）。 */
function replay(points: TrackPoint[], hazards: Hazard[], profile: TravelProfile,
  effects: Map<string, string>): Map<number, Alert> {
  const engine: AlertEngine = new AlertEngine(profile, { effects: effects });
  const tracker: HeadingTracker = new HeadingTracker();
  const first: Map<number, Alert> = new Map<number, Alert>();
  for (let t: number = 0; ; t++) {
    const raw: Fix | null = interpolate(points, t);
    if (raw === null) {
      break;
    }
    const alert: Alert | null = engine.onFix(tracker.track(raw), hazards);
    if (alert !== null && !first.has(alert.eventId)) {
      first.set(alert.eventId, alert);
    }
  }
  return first;
}

function distanceOf(first: Map<number, Alert>, id: number): number {
  return (first.get(id) as Alert).distanceM;
}

export default function replayAlertTest() {
  describe('ReplayAlert', () => {
    it('demoTrackVisuallyImpaired', 0, () => {
      const first: Map<number, Alert> = replay(demoTrack(), demoHazards(), 'VI', viEffects());
      // 前方的 4 个都播了；和视障无关的 B01、在路边 25 米外不在前方的 A05 不播
      expect(Array.from(first.keys()).sort((a: number, b: number) => a - b)).assertDeepEquals([1, 2, 3, 6]);
      first.forEach((a: Alert) => {
        expect(a.stage).assertEqual('FAR');
        expect(a.distanceM >= KPI_10_M && a.distanceM <= FAR_M_VI).assertTrue();
      });
      // 刚进入 30 米就播：最多晚一个回放步长
      expect(distanceOf(first, 1) > FAR_M_VI - STEP_M).assertTrue();
      expect(distanceOf(first, 2) > FAR_M_VI - STEP_M).assertTrue();
      expect(distanceOf(first, 6) > FAR_M_VI - STEP_M).assertTrue();
      // 第 3 个离第 2 个只有 3 米，被 5 秒的最小间隔推迟，但仍在 20 米以外
      expect(distanceOf(first, 3) < FAR_M_VI - STEP_M).assertTrue();
    });

    it('demoTrackWheelchair', 0, () => {
      const first: Map<number, Alert> = replay(demoTrack(), demoHazards(), 'WC', wheelchairEffects());
      // 轮椅画像：B01 缘石坡道缺失要播；A05 对轮椅没影响，又不在前方
      expect(Array.from(first.keys()).sort((a: number, b: number) => a - b)).assertDeepEquals([1, 2, 3, 4, 6]);
      first.forEach((a: Alert) => {
        expect(a.distanceM >= KPI_10_M && a.distanceM <= FAR_M_WC).assertTrue();
      });
      expect(distanceOf(first, 4) > FAR_M_WC - STEP_M).assertTrue();
    });

    it('demoTrackMatchesEmulatorRun', 0, () => {
      // FR-H09 的验收“回放轨迹能驱动预警，结果与同轨迹的单元测试一致”，也是 TC-M11-15“改了第一次提醒距离，
      // 下一条播报就按新距离”：12-12 在模拟器上用同一条演示轨迹、测试库里东经 116.3972 处的 A01（严重度 3，ACTIVE）、
      // 第一次提醒距离 45 米回放，出行页先后显示下面两句。这里用同样的输入，逐字比对
      const h: Hazard = {
        id: 1, typeCode: 'A01', typeName: '盲道被车辆占压', severity: 3, status: 'ACTIVE', lng: 116.3972, lat: LAT0
      };
      const engine: AlertEngine = new AlertEngine('VI', { effects: viEffects(), farRangeM: 45 });
      const tracker: HeadingTracker = new HeadingTracker();
      const points: TrackPoint[] = demoTrack();
      const texts: string[] = [];
      for (let t: number = 0; ; t++) {
        const raw: Fix | null = interpolate(points, t);
        if (raw === null) {
          break;
        }
        const alert: Alert | null = engine.onFix(tracker.track(raw), [h]);
        if (alert !== null) {
          texts.push(alert.text);
        }
      }
      expect(texts.length).assertEqual(2);
      expect(texts[0]).assertEqual('盲道被车辆占压，前方约 45 米');
      expect(texts[1]).assertEqual('注意，盲道被车辆占压，9 米');
    });

    it('turnTrackVisuallyImpaired', 0, () => {
      const hazards: Hazard[] = [
        hazard(11, 'A01', '盲道被车辆占压', 3, 'ACTIVE', 120, 60),
        hazard(12, 'C02', '施工围挡或临时封闭', 4, 'ACTIVE', 120, 110)
      ];
      const first: Map<number, Alert> = replay(turnTrack(), hazards, 'VI', viEffects());
      // 转弯前障碍在左前方 45° 以外，转弯后航向一更新就在前方 30 米左右播
      expect(Array.from(first.keys()).sort((a: number, b: number) => a - b)).assertDeepEquals([11, 12]);
      first.forEach((a: Alert) => {
        expect(a.distanceM >= KPI_10_M && a.distanceM <= FAR_M_VI).assertTrue();
      });
    });
  });
}
