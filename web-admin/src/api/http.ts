import axios, { AxiosError, type AxiosRequestConfig } from 'axios'

/** 后端统一响应 {code, message, data, traceId}（规划 §4.6）。 */
interface Envelope<T> {
  code: string
  message: string
  data: T
  traceId?: string | null
}

const SUCCESS = '00000'
/** 未登录或登录已过期（后端 ErrorCode.UNAUTHORIZED）。 */
export const CODE_UNAUTHORIZED = 'A0301'
/** 请求被新的请求取代（例如地图又挪动了），调用方忽略即可。 */
export const CODE_CANCELED = 'CANCELED'

/** 接口错误：code 是后端错误码（A/B/C 开头）或前端自定的 NETWORK、TIMEOUT、CANCELED。 */
export class ApiError extends Error {
  readonly code: string
  readonly traceId: string | null
  readonly httpStatus: number | null

  constructor(code: string, message: string, traceId: string | null = null, httpStatus: number | null = null) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.traceId = traceId
    this.httpStatus = httpStatus
  }
}

const TOKEN_KEY = 'inchway.admin.token'

export const tokenStorage = {
  get: (): string | null => localStorage.getItem(TOKEN_KEY),
  set: (token: string): void => localStorage.setItem(TOKEN_KEY, token),
  clear: (): void => localStorage.removeItem(TOKEN_KEY),
}

// 开发时 Vite 把 /api 转发到 http://localhost:18080（vite.config.ts）
const http = axios.create({ baseURL: '/api/v1', timeout: 15_000 })

http.interceptors.request.use((config) => {
  const token = tokenStorage.get()
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

let unauthorizedHandler: (() => void) | null = null

/** 令牌失效时的处理（main.ts 里设为：清掉登录状态并回到登录页）。 */
export function onUnauthorized(handler: () => void): void {
  unauthorizedHandler = handler
}

function toApiError(e: unknown): ApiError {
  if (e instanceof ApiError) {
    return e
  }
  if (axios.isCancel(e)) {
    return new ApiError(CODE_CANCELED, '请求已取消')
  }
  if (e instanceof AxiosError) {
    const status = e.response?.status ?? null
    const body = e.response?.data as Partial<Envelope<unknown>> | undefined
    if (body && typeof body.code === 'string') {
      return new ApiError(body.code, body.message || '请求失败', body.traceId ?? null, status)
    }
    if (e.code === AxiosError.ECONNABORTED || e.code === AxiosError.ETIMEDOUT) {
      return new ApiError('TIMEOUT', '请求超时，请稍后再试')
    }
    if (status === null || status >= 500) {
      return new ApiError('NETWORK', '连不上后端服务，请确认它已启动', null, status)
    }
    return new ApiError(`HTTP_${status}`, `请求失败（HTTP ${status}）`, null, status)
  }
  return new ApiError('UNKNOWN', e instanceof Error ? e.message : String(e))
}

/** 发请求并拆开统一响应：成功返回 data，失败抛 ApiError。 */
export async function request<T>(config: AxiosRequestConfig): Promise<T> {
  try {
    const res = await http.request<Envelope<T>>(config)
    const body = res.data
    if (body.code !== SUCCESS) {
      throw new ApiError(body.code, body.message, body.traceId ?? null, res.status)
    }
    return body.data
  } catch (e) {
    const err = toApiError(e)
    if (err.code === CODE_UNAUTHORIZED) {
      unauthorizedHandler?.()
    }
    throw err
  }
}
