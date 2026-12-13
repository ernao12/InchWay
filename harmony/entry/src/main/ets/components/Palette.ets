// 鸿蒙端统一配色（规划 §7.5 无障碍规范）：正文和背景对比度都在 7:1 以上，按钮文字在 4.5:1 以上；
// 颜色不单独表达含义，状态同时用文字说明。
export class Palette {
  /** 主色：主要操作按钮。 */
  static readonly PRIMARY: string = '#1C5CAB';
  /** 危险：取消、结束、危险提醒。 */
  static readonly DANGER: string = '#D03B3B';
  /** 成功：已到达、已保存。 */
  static readonly SUCCESS: string = '#006300';
  /** 错误提示文字。 */
  static readonly ERROR: string = '#B42318';
  static readonly TEXT: string = '#0B0B0B';
  static readonly TEXT_SECONDARY: string = '#52514E';
  /** 分区卡片底色。 */
  static readonly SURFACE: string = '#F2F3F5';
  /** 次要按钮底色（放在分区卡片上时和卡片区分开）。 */
  static readonly BUTTON_SECONDARY: string = '#E1E4EA';
  static readonly PAGE: string = '#FFFFFF';
  static readonly ON_PRIMARY: string = '#FFFFFF';
  /** 呼叫志愿者（白字 6.6:1）。 */
  static readonly HELP: string = '#B3261E';
  /** 盲道引导（白字 6.3:1）。 */
  static readonly TACTILE: string = '#0B6E4F';
  /** 倒计时等需要注意的状态（白字 5.9:1）。 */
  static readonly ATTENTION: string = '#A44A00';
  /** 深灰：重复播报、可以取消的等待状态（白字 10.7:1）。 */
  static readonly NEUTRAL_DARK: string = '#3F3E3B';
  /** 红绿灯辅助（白字 8.2:1）：不用红或绿，免得和灯色混淆。 */
  static readonly LIGHT_ASSIST: string = '#5B3E96';
}
