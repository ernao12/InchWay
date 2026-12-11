// 鸿蒙端共用的数据结构。坐标一律 WGS-84（定位服务给的就是 WGS-84，请求后端时声明 crs=WGS84）。

/** 出行画像：视障预警距离默认 30 米，轮椅 50 米（规划 §7.5 预警引擎），可在设置里调整（FR-H06）。 */
export type TravelProfile = 'VI' | 'WC';

/** 鸿蒙端画像对应分类字典里的画像键：轮椅按手动轮椅（要求更严）判断（OI-15）。 */
export function profileKey(p: TravelProfile): string {
  return p === 'VI' ? 'VI' : 'WC_M';
}

/** 振动强度（FR-H06）。 */
export type VibrationLevel = 'WEAK' | 'NORMAL' | 'STRONG';

/** 一次定位。 */
export interface Fix {
  lng: number;
  lat: number;
  /** 行进方向（度，正北为 0，顺时针）。 */
  headingDeg: number;
  /** 航向是否可靠：静止或刚起步时定位给不出可靠的航向，由 HeadingTracker 判定（OI-15）。不填按可靠处理。 */
  headingKnown?: boolean;
  speedMps: number;
  timeMs: number;
}

/** 附近的障碍事件（后端 /events/nearby 的子集）。 */
export interface Hazard {
  id: number;
  typeCode: string;
  typeName: string;
  severity: number;
  status: string;
  lng: number;
  lat: number;
}

/** FAR：约 30 米（轮椅 50 米）播一次；NEAR：10 米内再播一次。 */
export type AlertStage = 'FAR' | 'NEAR';

/** 一条要播出的预警：语音文案 + 振动模式（毫秒：振-停-振…）。 */
export interface Alert {
  eventId: number;
  stage: AlertStage;
  severity: number;
  distanceM: number;
  text: string;
  pattern: number[];
  createdMs: number;
}
