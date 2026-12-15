// 调后端接口：统一响应 { code, message, data, traceId } 拆包，code 不是 "00000" 时抛 ApiError。
// 模拟器访问电脑上的后端：先执行 hdc rport tcp:8080 tcp:18080，应用里用 http://127.0.0.1:8080（见 harmony/README.md）。
import { http } from '@kit.NetworkKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { Hazard } from '../common/Models';
import { CONSENT_POLICY_VERSION, ConsentScope, ConsentView } from '../privacy/ConsentFormat';

export class ApiError extends Error {
  code: string;

  constructor(code: string, message: string) {
    super(message);
    this.code = code;
  }
}

interface Envelope {
  code: string;
  message: string;
  data: Object | null;
}

interface LoginBody {
  username: string;
  password: string;
}

interface LoginData {
  token: string;
}

interface NearbyItem {
  id: number;
  typeCode: string;
  typeName: string;
  severity: number;
  status: string;
  lng: number;
  lat: number;
}

const TIMEOUT_MS: number = 8000;

async function call(baseUrl: string, path: string, method: http.RequestMethod, token: string,
  body: string | undefined, extraHeader?: Record<string, string>): Promise<Object | null> {
  const req: http.HttpRequest = http.createHttp();
  try {
    const header: Record<string, string> = { 'Content-Type': 'application/json' };
    if (token.length > 0) {
      header['Authorization'] = `Bearer ${token}`;
    }
    if (extraHeader !== undefined) {
      Object.keys(extraHeader).forEach((k: string) => {
        header[k] = extraHeader[k];
      });
    }
    const opts: http.HttpRequestOptions = {
      method: method,
      header: header,
      extraData: body,
      connectTimeout: TIMEOUT_MS,
      readTimeout: TIMEOUT_MS,
      expectDataType: http.HttpDataType.STRING
    };
    let resp: http.HttpResponse;
    try {
      resp = await req.request(baseUrl + path, opts);
    } catch (e) {
      const err: BusinessError = e as BusinessError;
      throw new ApiError('NETWORK', `连不上服务器（${err.code}）：${err.message}`);
    }
    let env: Envelope;
    try {
      env = JSON.parse(resp.result as string) as Envelope;
    } catch (e) {
      throw new ApiError('BAD_RESPONSE', `服务器返回的不是预期格式（HTTP ${resp.responseCode}）`);
    }
    if (env.code !== '00000') {
      throw new ApiError(env.code, env.message);
    }
    return env.data;
  } finally {
    req.destroy();
  }
}

/** 登录，返回令牌。 */
export async function login(baseUrl: string, username: string, password: string): Promise<string> {
  const body: LoginBody = { username: username, password: password };
  const data: Object | null = await call(baseUrl, '/auth/login', http.RequestMethod.POST, '', JSON.stringify(body));
  return (data as LoginData).token;
}

/** 附近的活事件（WGS-84）。 */
export async function nearbyHazards(baseUrl: string, token: string, lng: number, lat: number,
  radiusM: number): Promise<Hazard[]> {
  const path: string = `/events/nearby?lng=${lng.toFixed(7)}&lat=${lat.toFixed(7)}&radius=${radiusM}&crs=WGS84`;
  const data: Object | null = await call(baseUrl, path, http.RequestMethod.GET, token, undefined);
  const items: NearbyItem[] = (data ?? []) as NearbyItem[];
  return items.map((it: NearbyItem) => {
    const h: Hazard = {
      id: it.id,
      typeCode: it.typeCode,
      typeName: it.typeName,
      severity: it.severity,
      status: it.status,
      lng: it.lng,
      lat: it.lat
    };
    return h;
  });
}

interface ObstacleTypeItem {
  code: string;
  profileEffect: Record<string, Object> | null;
}

/**
 * 分类字典里各障碍类型对某一画像的影响（公开接口 /obstacle-types，不用登录）：编码 → "BLOCK"、"SLOPE_RULE"
 * 或代价倍率（如 "1.5"）。预警引擎用它过滤和本画像无关的障碍（OI-15）。
 */
export async function obstacleEffects(baseUrl: string, profileKey: string): Promise<Map<string, string>> {
  const data: Object | null = await call(baseUrl, '/obstacle-types', http.RequestMethod.GET, '', undefined);
  const items: ObstacleTypeItem[] = (data ?? []) as ObstacleTypeItem[];
  const effects: Map<string, string> = new Map<string, string>();
  items.forEach((it: ObstacleTypeItem) => {
    if (it.profileEffect === null || it.profileEffect === undefined) {
      return;
    }
    const v: Object | undefined = it.profileEffect[profileKey];
    if (v !== undefined && v !== null) {
      effects.set(it.code, `${v}`);
    }
  });
  return effects;
}

// ---------------------------------------------------------------- 求助（FR-H04、FR-H05）

/** 求助的状态和对方信息（后端 HelpView 的子集）。 */
export interface HelpInfo {
  id: number;
  status: string;
  needType: string;
  needLabel: string;
  volunteerName: string | null;
  distanceM: number | null;
}

interface CreateHelpBody {
  lng: number;
  lat: number;
  crs: string;
  needType: string;
}

interface CreateHelpData {
  help: HelpInfo;
  notified: number;
}

interface LocationBody {
  lng: number;
  lat: number;
  crs: string;
}

export interface CreatedHelp {
  help: HelpInfo;
  notified: number;
}

/** 发起求助；同一个 idempotencyKey 重试返回同一个求助。 */
export async function createHelp(baseUrl: string, token: string, lng: number, lat: number, needType: string,
  idempotencyKey: string): Promise<CreatedHelp> {
  const body: CreateHelpBody = { lng: lng, lat: lat, crs: 'WGS84', needType: needType };
  const header: Record<string, string> = { 'Idempotency-Key': idempotencyKey };
  const data: Object | null = await call(baseUrl, '/help-requests', http.RequestMethod.POST, token,
    JSON.stringify(body), header);
  const d: CreateHelpData = data as CreateHelpData;
  const result: CreatedHelp = { help: d.help, notified: d.notified };
  return result;
}

/** 我进行中的求助；没有时为 null。 */
export async function currentHelp(baseUrl: string, token: string): Promise<HelpInfo | null> {
  const data: Object | null = await call(baseUrl, '/help-requests/current?crs=WGS84', http.RequestMethod.GET, token,
    undefined);
  return data === null ? null : data as HelpInfo;
}

export async function shareHelpLocation(baseUrl: string, token: string, id: number, lng: number,
  lat: number): Promise<HelpInfo> {
  const body: LocationBody = { lng: lng, lat: lat, crs: 'WGS84' };
  const data: Object | null = await call(baseUrl, `/help-requests/${id}/location`, http.RequestMethod.POST, token,
    JSON.stringify(body));
  return data as HelpInfo;
}

export async function cancelHelp(baseUrl: string, token: string, id: number): Promise<HelpInfo> {
  const data: Object | null = await call(baseUrl, `/help-requests/${id}/cancel?crs=WGS84`, http.RequestMethod.POST,
    token, undefined);
  return data as HelpInfo;
}

export async function finishHelp(baseUrl: string, token: string, id: number): Promise<HelpInfo> {
  const data: Object | null = await call(baseUrl, `/help-requests/${id}/finish?crs=WGS84`, http.RequestMethod.POST,
    token, undefined);
  return data as HelpInfo;
}

// ---------------------------------------------------------------- 隐私与单独同意（SEC-05）

interface GrantConsentBody {
  policyVersion: string;
}

/** 查询当前用户的两项敏感个人信息单独同意状态（顺序：HELP、PROFILE）。 */
export async function listConsents(baseUrl: string, token: string): Promise<ConsentView[]> {
  const data: Object | null = await call(baseUrl, '/me/consents', http.RequestMethod.GET, token, undefined);
  return (data ?? []) as ConsentView[];
}

/** 同意一项敏感个人信息授权。 */
export async function grantConsent(baseUrl: string, token: string, scope: ConsentScope,
  policyVersion: string = CONSENT_POLICY_VERSION): Promise<ConsentView> {
  const body: GrantConsentBody = { policyVersion: policyVersion };
  const data: Object | null = await call(baseUrl, `/me/consents/${scope}`, http.RequestMethod.PUT, token,
    JSON.stringify(body));
  return data as ConsentView;
}

/** 撤回一项敏感个人信息授权。 */
export async function revokeConsent(baseUrl: string, token: string, scope: ConsentScope): Promise<ConsentView> {
  const data: Object | null = await call(baseUrl, `/me/consents/${scope}`, http.RequestMethod.DELETE, token, undefined);
  return data as ConsentView;
}
