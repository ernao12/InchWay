// 播报文案和振动词汇表（规划 §7.5）。文案先说结论，再说距离，最后说建议；只用模板，不在运行时调用大模型。

/** 振动模式（毫秒：振-停-振…）。 */
export const PATTERN_START: number[] = [50];
export const PATTERN_FAR: number[] = [300];
export const PATTERN_NEAR: number[] = [200, 100, 200, 100, 200];
export const PATTERN_DANGER: number[] = [600, 100, 600, 100, 600];
export const PATTERN_CONFIRM: number[] = [30];
/** 志愿者已接单：100-200-100，重复 2 次。 */
export const PATTERN_ACCEPTED: number[] = [100, 200, 100, 400, 100, 200, 100];

/** 远处的距离按 5 米取整，说“约 30 米”。 */
export function roundFar(distanceM: number): number {
  return Math.max(5, Math.round(distanceM / 5) * 5);
}

/** 障碍在右侧就建议靠左，在左侧建议靠右；几乎正前方时不给左右建议。 */
export function sideAdvice(relativeDeg: number): string {
  if (relativeDeg >= 8) {
    return '，建议靠左';
  }
  if (relativeDeg <= -8) {
    return '，建议靠右';
  }
  return '';
}

/** 疑似事件说“可能有……（待确认）”，不把没确认的信息说成确定的（规划 §6.2.4）。 */
function subject(typeName: string, pending: boolean): string {
  return pending ? `可能有${typeName}（待确认）` : typeName;
}

export function farText(typeName: string, distanceM: number, relativeDeg: number, pending: boolean = false): string {
  return `${subject(typeName, pending)}，前方约 ${roundFar(distanceM)} 米${sideAdvice(relativeDeg)}`;
}

export function nearText(typeName: string, distanceM: number, relativeDeg: number, pending: boolean = false): string {
  return `注意，${subject(typeName, pending)}，${Math.max(1, Math.round(distanceM))} 米${sideAdvice(relativeDeg)}`;
}

/** 严重度 5：疑似的也让用户先停下，宁可多停一次。航向未知时说“附近”，不说“前方”（OI-15）。 */
export function dangerText(typeName: string, distanceM: number, pending: boolean = false,
  ahead: boolean = true): string {
  const where: string = ahead ? '前方' : '附近';
  return `危险：${where}${subject(typeName, pending)}，${Math.max(1, Math.round(distanceM))} 米，请停下`;
}

/** 盲道偏离（FR-H07）：两短振表示偏了，一长振表示没看到盲道；回到盲道上用确认轻振。 */
export const PATTERN_DRIFT: number[] = [120, 100, 120];
export const PATTERN_LOST: number[] = [500];

/** 盲道偏离提示：先说偏向，再说怎么走。参数是 DriftState（LEFT、RIGHT、LOST）。 */
export function driftText(state: string): string {
  if (state === 'LEFT') {
    return '偏左了，向右一点';
  }
  if (state === 'RIGHT') {
    return '偏右了，向左一点';
  }
  return '没看到盲道';
}

/** 第一次开始盲道引导时念的提醒。 */
export const TACTILE_DISCLAIMER: string = '盲道引导开始。提示只是辅助，请继续使用盲杖，注意行人和车辆';

/**
 * 红绿灯辅助（FR-H08）只有这几句固定的话，永远不说“可以通行”或任何通行建议（SRS SAF-01），单元测试检查。
 * 绿灯也要提醒注意来车：识别可能出错，右转车辆也不受行人绿灯约束。
 */
export const LIGHT_RED_TEXT: string = '检测到红灯（仅供参考）';
export const LIGHT_GREEN_TEXT: string = '检测到绿灯（仅供参考），请注意来车';
export const LIGHT_LOST_TEXT: string = '看不清信号灯了';
export const LIGHT_DISCLAIMER: string = '红绿灯辅助只是参考，可能认错，也可能认不出来。过马路前请自己确认，注意来车，'
  + '需要时请别人帮忙。确认使用请按“我知道了”';
/** 灯色变化：红灯一长振，绿灯两短振，看不清三短振。 */
export const PATTERN_LIGHT_RED: number[] = [500];
export const PATTERN_LIGHT_GREEN: number[] = [120, 120, 120];
export const PATTERN_LIGHT_LOST: number[] = [80, 80, 80, 80, 80];

export function lightText(announce: string): string {
  if (announce === 'RED') {
    return LIGHT_RED_TEXT;
  }
  return announce === 'GREEN' ? LIGHT_GREEN_TEXT : LIGHT_LOST_TEXT;
}

/** 设置页调整语速、振动强度、提醒距离后试播的一句（FR-H06）。 */
export function sampleText(farRangeM: number): string {
  return `盲道被车辆占压，前方约 ${roundFar(farRangeM)} 米，建议靠左`;
}
