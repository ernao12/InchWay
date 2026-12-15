// 隐私单独同意状态查询与运行内缓存（按服务器地址和令牌隔离，切换账号自动失效）。
import { listConsents } from '../net/ApiClient';
import { ConsentScope, ConsentView, findConsentByScope, upsertConsentInList } from './ConsentFormat';

let cachedKey: string = '';
let cachedItems: ConsentView[] | null = null;

function cacheKey(baseUrl: string, token: string): string {
  return `${baseUrl}|${token}`;
}

export function clearConsentCache(): void {
  cachedKey = '';
  cachedItems = null;
}

export function cacheConsentItem(baseUrl: string, token: string, updated: ConsentView): void {
  const key: string = cacheKey(baseUrl, token);
  if (cachedKey !== key || cachedItems === null) {
    cachedKey = key;
    cachedItems = [updated];
    return;
  }
  cachedItems = upsertConsentInList(cachedItems, updated);
}

export async function fetchConsentList(baseUrl: string, token: string,
  forceRefresh: boolean = false): Promise<ConsentView[]> {
  const key: string = cacheKey(baseUrl, token);
  if (!forceRefresh && cachedKey === key && cachedItems !== null) {
    return cachedItems;
  }
  const items: ConsentView[] = await listConsents(baseUrl, token);
  cachedKey = key;
  cachedItems = items;
  return items;
}

export async function fetchConsentItem(baseUrl: string, token: string, scope: ConsentScope,
  forceRefresh: boolean = false): Promise<ConsentView | null> {
  const list: ConsentView[] = await fetchConsentList(baseUrl, token, forceRefresh);
  return findConsentByScope(list, scope);
}
