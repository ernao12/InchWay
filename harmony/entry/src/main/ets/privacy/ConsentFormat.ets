// 敏感个人信息单独同意（SEC-05）的纯函数工具与模型。不依赖系统 Kit，可直接由 Hypium 本地单测覆盖。

export type ConsentScope = 'HELP' | 'PROFILE';

/** 当前同意文本版本号（与后端 ConsentService.POLICY_VERSION 一致）。 */
export const CONSENT_POLICY_VERSION: string = 'v1';

/** 后端错误码：需要同意“求助与位置共享”。 */
export const ERROR_CONSENT_HELP: string = 'A0313';
/** 后端错误码：需要同意“残障状况与出行画像”。 */
export const ERROR_CONSENT_PROFILE: string = 'A0314';
/** 后端错误码：求助进行中，结束后才能撤回同意。 */
export const ERROR_CONSENT_IN_USE: string = 'A0507';

export interface ConsentView {
  scope: ConsentScope;
  title: string;
  purpose: string;
  dataItems: string[];
  revokeEffect: string;
  granted: boolean;
  policyVersion: string | null;
  grantedAt: string | null;
  revokedAt: string | null;
}

function pad2(n: number): string {
  return n < 10 ? `0${n}` : `${n}`;
}

/** ISO 时间按北京时间（UTC+8）格式化为 MM-DD HH:mm；空或无法解析返回空串。 */
export function formatConsentTime(iso: string | null): string {
  if (iso === null || iso.trim().length === 0) {
    return '';
  }
  const ms: number = Date.parse(iso);
  if (Number.isNaN(ms)) {
    return '';
  }
  const d: Date = new Date(ms + 8 * 3600 * 1000);
  return `${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())} ${pad2(d.getUTCHours())}:${pad2(d.getUTCMinutes())}`;
}

/** 列表卡片上显示的状态与时间文字。 */
export function formatConsentStatusText(view: ConsentView): string {
  if (view.granted) {
    const t: string = formatConsentTime(view.grantedAt);
    return t.length > 0 ? `已同意（${t}）` : '已同意';
  }
  if (view.revokedAt !== null && view.revokedAt.trim().length > 0) {
    const t: string = formatConsentTime(view.revokedAt);
    return t.length > 0 ? `已撤回（${t}）` : '已撤回';
  }
  return '未同意';
}

/** 把涉及的信息数组拼成便于读屏朗读的摘要。 */
export function formatDataItemsSummary(items: string[]): string {
  const cleaned: string[] = items
    .map((s: string) => s.trim())
    .filter((s: string) => s.length > 0);
  return cleaned.length > 0 ? cleaned.join('；') : '无';
}

function ensureSentenceEnd(text: string): string {
  const t: string = text.trim();
  if (t.length === 0) {
    return '';
  }
  const last: string = t.charAt(t.length - 1);
  if (last === '。' || last === '！' || last === '？') {
    return t;
  }
  return `${t}。`;
}

/** 把一项 ConsentView 拼成读屏和语音播报用的完整朗读文字。 */
export function formatConsentSpeech(view: ConsentView): string {
  const parts: string[] = [];
  parts.push(`单独同意：${ensureSentenceEnd(view.title)}`);
  parts.push(`用途：${ensureSentenceEnd(view.purpose)}`);
  parts.push(`涉及的敏感个人信息：${ensureSentenceEnd(formatDataItemsSummary(view.dataItems))}`);
  parts.push(`撤回方式：可在设置页的隐私与授权中撤回。${ensureSentenceEnd(view.revokeEffect)}`);
  return parts.join('');
}

/** 撤回前确认框的提示文字。 */
export function formatRevokeConfirmText(view: ConsentView): string {
  return `撤回“${view.title}”的后果：${ensureSentenceEnd(view.revokeEffect)}`;
}

/** 从列表中按 scope 查找对应授权项。 */
export function findConsentByScope(items: ConsentView[], scope: ConsentScope): ConsentView | null {
  for (let i = 0; i < items.length; i++) {
    if (items[i].scope === scope) {
      return items[i];
    }
  }
  return null;
}

/** 判断后端错误码是否是指定范围的未同意拦截码。 */
export function isConsentRequiredCode(code: string, scope: ConsentScope): boolean {
  if (scope === 'HELP') {
    return code === ERROR_CONSENT_HELP;
  }
  return code === ERROR_CONSENT_PROFILE;
}

/** 用更新后的单项替换列表中的旧项（不修改原数组）。 */
export function upsertConsentInList(items: ConsentView[], updated: ConsentView): ConsentView[] {
  const next: ConsentView[] = [];
  let replaced: boolean = false;
  for (let i = 0; i < items.length; i++) {
    if (items[i].scope === updated.scope) {
      next.push(updated);
      replaced = true;
    } else {
      next.push(items[i]);
    }
  }
  if (!replaced) {
    next.push(updated);
  }
  return next;
}
