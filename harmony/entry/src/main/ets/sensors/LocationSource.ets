// 定位来源（规划 §7.5 sensors/）：真机用定位服务，模拟器用轨迹回放。两种实现对预警引擎完全一样。
import { common } from '@kit.AbilityKit';
import { geoLocationManager } from '@kit.LocationKit';
import { util } from '@kit.ArkTS';
import { bearingDeg, distanceM } from '../alert/Geo';
import { Fix } from '../common/Models';

export type FixListener = (fix: Fix) => void;

export interface LocationSource {
  /** 给界面看的名字。 */
  label(): string;
  start(onFix: FixListener, onEnd: () => void): void;
  stop(): void;
}

/** 回放轨迹里的一个点：t 为相对起点的秒数。 */
export interface TrackPoint {
  lng: number;
  lat: number;
  t: number;
}

interface TrackFile {
  name: string;
  points: TrackPoint[];
}

/** 从 rawfile 读回放轨迹（JSON：{ name, points: [{ lng, lat, t }] }）。 */
export async function loadTrack(context: common.Context, path: string): Promise<TrackPoint[]> {
  try {
    const raw: Uint8Array = await context.resourceManager.getRawFileContent(path);
    const text: string = util.TextDecoder.create('utf-8').decodeToString(raw);
    const file: TrackFile = JSON.parse(text) as TrackFile;
    return file.points;
  } catch (e) {
    throw new Error('读取回放轨迹失败：' + path);
  }
}

/** 按时间线性插值出 t 秒时的位置；航向取所在线段的方位角。超出轨迹末尾时返回 null。 */
export function interpolate(points: TrackPoint[], t: number): Fix | null {
  if (points.length < 2 || t > points[points.length - 1].t) {
    return null;
  }
  let i: number = 0;
  while (i < points.length - 2 && points[i + 1].t < t) {
    i++;
  }
  const a: TrackPoint = points[i];
  const b: TrackPoint = points[i + 1];
  const span: number = Math.max(1e-6, b.t - a.t);
  const k: number = Math.min(1, Math.max(0, (t - a.t) / span));
  const fix: Fix = {
    lng: a.lng + (b.lng - a.lng) * k,
    lat: a.lat + (b.lat - a.lat) * k,
    headingDeg: bearingDeg(a.lng, a.lat, b.lng, b.lat),
    speedMps: distanceM(a.lng, a.lat, b.lng, b.lat) / span,
    timeMs: Math.round(t * 1000)
  };
  return fix;
}

/** 轨迹回放：每秒给一个点（可以加速），播完调用 onEnd。 */
export class ReplayLocationSource implements LocationSource {
  private points: TrackPoint[];
  private speedup: number;
  private timer: number = -1;
  private t: number = 0;

  constructor(points: TrackPoint[], speedup: number) {
    this.points = points;
    this.speedup = speedup;
  }

  label(): string {
    return this.speedup === 1 ? '轨迹回放' : `轨迹回放 ×${this.speedup}`;
  }

  start(onFix: FixListener, onEnd: () => void): void {
    this.stop();
    this.t = 0;
    const first: Fix | null = interpolate(this.points, 0);
    if (first !== null) {
      onFix(first);
    }
    this.timer = setInterval(() => {
      this.t += this.speedup;
      const fix: Fix | null = interpolate(this.points, this.t);
      if (fix === null) {
        this.stop();
        onEnd();
        return;
      }
      onFix(fix);
    }, 1000);
  }

  stop(): void {
    if (this.timer >= 0) {
      clearInterval(this.timer);
      this.timer = -1;
    }
  }
}

/** 定位服务（真机）。要先在系统里打开位置开关并授权。 */
export class GnssLocationSource implements LocationSource {
  private listening: boolean = false;
  private callback: (loc: geoLocationManager.Location) => void = () => {
  };

  label(): string {
    return '实时定位';
  }

  start(onFix: FixListener, onEnd: () => void): void {
    this.stop();
    const request: geoLocationManager.LocationRequest = {
      priority: geoLocationManager.LocationRequestPriority.ACCURACY,
      scenario: geoLocationManager.LocationRequestScenario.NAVIGATION,
      timeInterval: 1,
      distanceInterval: 0,
      maxAccuracy: 0
    };
    this.callback = (loc: geoLocationManager.Location) => {
      const fix: Fix = {
        lng: loc.longitude,
        lat: loc.latitude,
        headingDeg: loc.direction,
        speedMps: loc.speed,
        timeMs: loc.timeStamp
      };
      onFix(fix);
    };
    try {
      geoLocationManager.on('locationChange', request, this.callback);
      this.listening = true;
    } catch (e) {
      // 位置开关没开或没有权限：结束这次出行，由界面提示
      onEnd();
    }
  }

  stop(): void {
    if (this.listening) {
      try {
        geoLocationManager.off('locationChange', this.callback);
      } catch (e) {
        // 已经取消订阅
      }
      this.listening = false;
    }
  }
}
