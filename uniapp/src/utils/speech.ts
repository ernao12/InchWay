/*
 * 语音播报（路线规划包括视障画像，播报是视障用户的主要信息通道）：
 * - H5：用浏览器自带的语音合成（Web Speech API，zh-CN），在本机合成，不联网、不上传文字；
 * - 微信小程序：没有内置的语音合成（同声传译插件要 AppID 和插件授权，见 OI-03），
 *   这时只振动提示，文字放在 aria-live 区域里交给系统读屏（iOS 旁白、安卓 TalkBack）朗读。
 * 开关和语速存在本地：没设置过时，视障画像默认打开，其他画像默认关闭。
 */

const ENABLED_KEY = 'inchway.speech.enabled'
const RATE_KEY = 'inchway.speech.rate'
export const RATE_MIN = 0.5
export const RATE_MAX = 2

function synth(): SpeechSynthesis | null {
  if (typeof window === 'undefined' || !('speechSynthesis' in window) || typeof SpeechSynthesisUtterance === 'undefined') {
    return null
  }
  return window.speechSynthesis
}

/** 当前环境能不能语音合成（H5 的大多数浏览器可以，小程序不行）。 */
export function speechSupported(): boolean {
  return synth() !== null
}

/** 有没有中文语音：没有时浏览器会用默认语音念中文，可能读不准。语音列表异步加载，刚打开页面时可能还是空的。 */
export function hasChineseVoice(): boolean {
  const s = synth()
  return s !== null && s.getVoices().some((v) => v.lang.toLowerCase().startsWith('zh'))
}

export function speechEnabled(profile?: string): boolean {
  const v = uni.getStorageSync(ENABLED_KEY)
  if (v === 'on') return true
  if (v === 'off') return false
  return profile === 'VI'
}

export function setSpeechEnabled(on: boolean): void {
  uni.setStorageSync(ENABLED_KEY, on ? 'on' : 'off')
  if (!on) stopSpeaking()
}

export function speechRate(): number {
  const r = Number(uni.getStorageSync(RATE_KEY))
  return Number.isFinite(r) && r >= RATE_MIN && r <= RATE_MAX ? r : 1
}

/** 语速夹到 0.5–2.0、保留一位小数后保存，返回实际保存的值。 */
export function setSpeechRate(rate: number): number {
  const r = Math.min(RATE_MAX, Math.max(RATE_MIN, Math.round(rate * 10) / 10))
  uni.setStorageSync(RATE_KEY, String(r))
  return r
}

function chineseVoice(s: SpeechSynthesis): SpeechSynthesisVoice | undefined {
  const voices = s.getVoices()
  return voices.find((v) => v.lang === 'zh-CN') ?? voices.find((v) => v.lang.toLowerCase().startsWith('zh'))
}

/**
 * 念一段话。queue 为 false（默认）时先停掉正在念的，新的提醒不排在旧的后面；为 true 时排队（逐段念路线）。
 * 不支持语音合成时短振一下，提示读屏用户去听 aria-live 区域。
 */
export function speak(text: string, queue = false): void {
  const s = synth()
  if (!s) {
    uni.vibrateShort({ type: 'medium' } as UniApp.VibrateShortOptions)
    return
  }
  if (!queue) s.cancel()
  const u = new SpeechSynthesisUtterance(text)
  u.lang = 'zh-CN'
  u.rate = speechRate()
  const voice = chineseVoice(s)
  if (voice) u.voice = voice
  s.speak(u)
}

/** 按顺序念多句（逐段说明）。 */
export function speakAll(lines: string[]): void {
  stopSpeaking()
  lines.forEach((line) => speak(line, true))
}

export function stopSpeaking(): void {
  synth()?.cancel()
}
