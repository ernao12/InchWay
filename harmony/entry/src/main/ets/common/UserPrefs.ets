// 播报与振动偏好（FR-H06）、紧急联系人（FR-H12）的取值规则。纯逻辑，单测覆盖；读写在 AppSettings。
import { VibrationLevel } from './Models';

/** 语速（倍）：0.5–2.0，默认 1.0；设置页每按一次调 0.1。 */
export const SPEECH_RATE_MIN: number = 0.5;
export const SPEECH_RATE_MAX: number = 2.0;
export const SPEECH_RATE_DEFAULT: number = 1.0;
export const SPEECH_RATE_STEP: number = 0.1;

/**
 * AppStorage 里的键：读出或保存设置时写入，Speaker、Haptics 每次播报时读取，
 * 所以在设置页调整后下一条播报就用新设置（FR-H06 验收标准）。
 */
export const SPEECH_RATE_KEY: string = 'speechRate';
export const VIBRATION_LEVEL_KEY: string = 'vibrationLevel';

/** 语速夹到 0.5–2.0 并保留一位小数；不是有限数时用默认值。 */
export function clampSpeechRate(rate: number): number {
  if (!Number.isFinite(rate)) {
    return SPEECH_RATE_DEFAULT;
  }
  const r: number = Math.round(rate * 10) / 10;
  return Math.min(SPEECH_RATE_MAX, Math.max(SPEECH_RATE_MIN, r));
}

/** 存储里读出的振动强度：不认识的值按“标准”处理。 */
export function parseVibrationLevel(s: string): VibrationLevel {
  if (s === 'WEAK') {
    return 'WEAK';
  }
  if (s === 'STRONG') {
    return 'STRONG';
  }
  return 'NORMAL';
}

export function vibrationLabel(level: VibrationLevel): string {
  if (level === 'WEAK') {
    return '弱';
  }
  return level === 'STRONG' ? '强' : '标准';
}

/** 弱、强两档相对“标准”的振动时长倍数。 */
export const VIBRATION_SCALE_WEAK: number = 0.6;
export const VIBRATION_SCALE_STRONG: number = 1.5;
export const PULSE_MIN_MS: number = 20;
export const PULSE_MAX_MS: number = 1000;

/**
 * 按振动强度换算振动模式。兼容的最低版本（API 12）里按时长振动的接口没有强度参数，
 * 所以弱、强两档把每段振动的时长乘 0.6、1.5（限制在 20–1000 毫秒），停顿不变，振动的节奏和次数不变。
 */
export function scalePattern(pattern: number[], level: VibrationLevel): number[] {
  let k: number = 1;
  if (level === 'WEAK') {
    k = VIBRATION_SCALE_WEAK;
  } else if (level === 'STRONG') {
    k = VIBRATION_SCALE_STRONG;
  }
  return pattern.map((v: number, i: number) => {
    if (i % 2 !== 0) {
      return v;
    }
    return Math.min(PULSE_MAX_MS, Math.max(PULSE_MIN_MS, Math.round(v * k)));
  });
}

// ---------------------------------------------------------------- 紧急联系人（FR-H12）

export const CONTACT_NAME_MAX: number = 20;

/**
 * 电话号码：去掉空格、短横线和括号后，允许开头一个“+”，其余 3–20 位数字（3 位可以填 110、120 这类号码）。
 * 合法时返回整理后的号码，否则返回空串。
 */
export function normalizePhone(raw: string): string {
  const s: string = raw.replace(/[\s\-()（）]/g, '');
  return /^\+?\d{3,20}$/.test(s) ? s : '';
}

/** 称呼：去掉首尾空白后 1–20 个字符。合法时返回整理后的称呼，否则返回空串。 */
export function normalizeContactName(raw: string): string {
  const s: string = raw.trim();
  return s.length >= 1 && s.length <= CONTACT_NAME_MAX ? s : '';
}

/** 读屏念号码时一位一位地念，避免把 13800000000 念成“一百三十八亿”。 */
export function spellDigits(phone: string): string {
  return phone.split('').join(' ');
}
