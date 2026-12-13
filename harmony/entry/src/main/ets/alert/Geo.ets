// 球面距离和方位角（纯函数，单测覆盖）。

const EARTH_RADIUS_M: number = 6371008.8;

function rad(deg: number): number {
  return deg * Math.PI / 180;
}

/** 两点间的大圆距离（米）。 */
export function distanceM(lng1: number, lat1: number, lng2: number, lat2: number): number {
  const dLat: number = rad(lat2 - lat1);
  const dLng: number = rad(lng2 - lng1);
  const a: number = Math.sin(dLat / 2) * Math.sin(dLat / 2)
    + Math.cos(rad(lat1)) * Math.cos(rad(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
  return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(a)));
}

/** 从点 1 看点 2 的方位角（度，正北为 0，顺时针，0–360）。 */
export function bearingDeg(lng1: number, lat1: number, lng2: number, lat2: number): number {
  const y: number = Math.sin(rad(lng2 - lng1)) * Math.cos(rad(lat2));
  const x: number = Math.cos(rad(lat1)) * Math.sin(rad(lat2))
    - Math.sin(rad(lat1)) * Math.cos(rad(lat2)) * Math.cos(rad(lng2 - lng1));
  const deg: number = Math.atan2(y, x) * 180 / Math.PI;
  return (deg + 360) % 360;
}

/** 方位差 a − b，归一到 (−180, 180]：正数表示目标在右侧。 */
export function angleDiff(a: number, b: number): number {
  let d: number = (a - b) % 360;
  if (d > 180) {
    d -= 360;
  } else if (d <= -180) {
    d += 360;
  }
  return d;
}
