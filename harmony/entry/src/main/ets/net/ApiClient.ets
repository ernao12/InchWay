// 调后端接口：统一响应 { code, message, data, traceId } 拆包，code 不是 "00000" 时抛 ApiError。
// 模拟器访问电脑上的后端：先执行 hdc rport tcp:8080 tcp:8080，应用里用 http://127.0.0.1:8080（见 harmony/README.md）。
import { http } from '@kit.NetworkKit';
import { BusinessError } from '@kit.BasicServicesKit';
import { Hazard } from '../common/Models';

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
  body: string | undefined): Promise<Object | null> {
  const req: http.HttpRequest = http.createHttp();
  try {
    const header: Record<string, string> = { 'Content-Type': 'application/json' };
    if (token.length > 0) {
      header['Authorization'] = `Bearer ${token}`;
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
