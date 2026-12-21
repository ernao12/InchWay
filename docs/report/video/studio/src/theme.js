// 配色：清晨阳光——米白到淡天蓝的背景，盲道黄和青绿做点缀；卡片浅底深字
import { Easing, interpolate } from 'remotion';

export const C = {
  ink: '#1F2933', // 正文
  gray: '#52606D', // 次要文字
  muted: '#7B8794', // 注释
  line: 'rgba(31,41,51,0.12)', // 细边框
  track: 'rgba(31,41,51,0.08)', // 进度条底槽
  yellow: '#F2B705', // 盲道黄：填充
  amber: '#E2A300', // 盲道黄：浅底上的线条
  gold: '#B07F00', // 盲道黄：浅底上的文字
  teal: '#127C71', // 青：数据、AI
  tealLight: '#3FB3A6',
  red: '#B83A2E', // 红：问题、失效
  redLight: '#E0675B',
  green: '#3B7A1E', // 绿：生效、通过
  greenLight: '#6DB33F',
  orange: '#D98E04',
  orangeDeep: '#A86500',
  light: '#9AA5B1',
  white: '#FFFFFF',
};

// 背景：左上角一团暖阳，米白渐变到淡天蓝
export const BG = 'radial-gradient(1000px 700px at 12% 6%, rgba(255,210,105,0.40), rgba(255,210,105,0) 70%), linear-gradient(155deg, #FFF8EA 0%, #FCF4E6 36%, #EAF4FA 72%, #D8ECF8 100%)';
export const SH = '0 12px 34px rgba(31,41,51,0.12), 0 2px 8px rgba(31,41,51,0.06)';
export const SH_LG = '0 24px 60px rgba(31,41,51,0.20), 0 4px 12px rgba(31,41,51,0.08)';

/** 浅色底上做文字用的深色版本 */
const DEEP = { [C.yellow]: C.gold, [C.amber]: C.gold, [C.tealLight]: C.teal, [C.greenLight]: C.green, [C.redLight]: C.red, [C.orange]: C.orangeDeep };
export const deep = (c) => DEEP[c] ?? c;

export const FONT = '"Noto Sans SC", "Microsoft YaHei", sans-serif';
export const MONO = '"Cascadia Mono", "Consolas", monospace';

// 角色的颜色：管理端用户 / 公众用户 / 志愿者 / 受助者
export const TONES = {
  admin: { bg: C.teal, fg: C.white, label: '管理端用户' },
  public: { bg: C.yellow, fg: C.ink, label: '公众用户' },
  volunteer: { bg: C.orange, fg: C.white, label: '公众用户 · 志愿者' },
  assisted: { bg: C.green, fg: C.white, label: '受助者' },
};

// 语气：提示气泡、聚光框（c 是边框和填充，ink 是浅底上的文字）
export const MOOD = {
  info: { c: C.tealLight, ink: C.teal, bg: 'rgba(18,124,113,0.14)' },
  ok: { c: C.greenLight, ink: C.green, bg: 'rgba(59,122,30,0.14)' },
  warn: { c: C.yellow, ink: C.gold, bg: 'rgba(242,183,5,0.22)' },
  danger: { c: C.redLight, ink: C.red, bg: 'rgba(184,58,46,0.14)' },
  bad: { c: C.redLight, ink: C.red, bg: 'rgba(184,58,46,0.14)' },
};

export const easeOut = Easing.bezier(0.22, 1, 0.36, 1);
export const easeInOut = Easing.bezier(0.65, 0, 0.35, 1);
export const clamp = (x, a = 0, b = 1) => Math.min(b, Math.max(a, x));

/** 0→1 的进度：从 a 开始，持续 d 秒，带缓动 */
export const prog = (t, a, d = 0.45, ease = easeOut) => ease(clamp((t - a) / d));

/** 出现—停留—消失的不透明度 */
export function appear(t, at, until, fin = 0.35, fout = 0.3) {
  if (t < at || (until != null && t > until + fout)) return 0;
  const i = clamp((t - at) / fin);
  const o = until == null ? 1 : 1 - clamp((t - until) / fout);
  return easeOut(Math.min(i, o));
}

export const lerp = (a, b, k) => a + (b - a) * k;

export const interp = (t, ins, outs, ease = easeInOut) =>
  interpolate(t, ins, outs, { extrapolateLeft: 'clamp', extrapolateRight: 'clamp', easing: ease });

/** 一组（时刻，值）的分段插值，时刻之间按 dur 秒缓动过渡 */
export function stepped(t, steps, dur = 0.8) {
  let v = steps[0].value;
  for (const s of steps) {
    if (t < s.at) break;
    const k = prog(t, s.at, dur, easeInOut);
    v = lerp(v, s.value, k);
  }
  return v;
}
