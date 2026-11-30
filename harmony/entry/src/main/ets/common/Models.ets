// 鸿蒙端共用的数据结构。坐标一律 WGS-84（定位服务给的就是 WGS-84，请求后端时声明 crs=WGS84）。

/** 出行画像：视障预警距离 30 米，轮椅 50 米（规划 §7.5 预警引擎）。 */
export type TravelProfile = 'VI' | 'WC';

/** 一次定位。 */
export interface Fix {
  lng: number;
  lat: number;
  /** 行进方向（度，正北为 0，顺时针）。 */
  headingDeg: number;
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
