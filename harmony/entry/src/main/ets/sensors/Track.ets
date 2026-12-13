// 回放轨迹（纯逻辑）：轨迹点和按时间插值。从 LocationSource.ets 拆出来，不依赖系统能力，
// 本地单测（如 TC-M11-14 的回放驱动测试）可以直接用同一份插值。
import { bearingDeg, distanceM } from '../alert/Geo';
import { Fix } from '../common/Models';

/** 回放轨迹里的一个点：t 为相对起点的秒数。 */
export interface TrackPoint {
  lng: number;
  lat: number;
  t: number;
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
