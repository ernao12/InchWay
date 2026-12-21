import { API_BASE } from './config'
import { clearSession, getToken } from '../utils/session'

/** 后端统一响应 {code, message, data, traceId}（规划 §4.6）。 */
interface Envelope<T> {
  code: string
  message: string
  data: T
  traceId?: string | null
}

const SUCCESS = '00000'
/** 未登录或登录已过期（后端 ErrorCode.UNAUTHORIZED）。 */
const UNAUTHORIZED = 'A0301'
/** 需要先同意“求助与位置共享”（后端 ErrorCode.CONSENT_REQUIRED_HELP）。 */
export const CONSENT_REQUIRED_HELP = 'A0313'
/** 需要先同意“残障状况与出行画像”（后端 ErrorCode.CONSENT_REQUIRED_PROFILE）。 */
export const CONSENT_REQUIRED_PROFILE = 'A0314'
/** 求助进行中，结束后才能撤回同意（后端 ErrorCode.CONSENT_IN_USE）。 */
export const CONSENT_IN_USE = 'A0507'

/** 接口错误：code 是后端错误码（A/B/C 开头），或前端自定的 NETWORK、HTTP_xxx。 */
export class ApiError extends Error {
  readonly code: string
  readonly httpStatus: number | null

  constructor(code: string, message: string, httpStatus: number | null = null) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.httpStatus = httpStatus
  }
}

export function errorMessage(e: unknown, fallback = '操作失败，请稍后再试'): string {
  return e instanceof ApiError ? e.message : fallback
}

function authHeader(): Record<string, string> {
  const token = getToken()
  return token ? { Authorization: `Bearer ${token}` } : {}
}

function onUnauthorized(): void {
  clearSession()
  uni.reLaunch({ url: '/pages/login/login?reason=expired' })
}

/** 拆开统一响应：成功返回 data，失败抛 ApiError。 */
function unwrap<T>(statusCode: number, body: unknown): T {
  const env = body as Partial<Envelope<T>> | null
  if (env && typeof env.code === 'string') {
    if (env.code === SUCCESS) {
      return env.data as T
    }
    if (env.code === UNAUTHORIZED) {
      onUnauthorized()
    }
    throw new ApiError(env.code, env.message || '请求失败', statusCode)
  }
  if (statusCode >= 500) {
    throw new ApiError('NETWORK', '服务器暂时不可用，请稍后再试', statusCode)
  }
  throw new ApiError(`HTTP_${statusCode}`, `请求失败（HTTP ${statusCode}）`, statusCode)
}

export interface RequestOptions {
  url: string
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE'
  /** GET 时拼到查询串，POST/PUT 时作为 JSON 请求体 */
  data?: object
  header?: Record<string, string>
}

export function request<T>(options: RequestOptions): Promise<T> {
  return new Promise((resolve, reject) => {
    uni.request({
      url: API_BASE + options.url,
      method: options.method ?? 'GET',
      data: options.data as UniApp.RequestOptions['data'],
      header: { ...authHeader(), ...options.header },
      timeout: 15000,
      success: (res) => {
        try {
          resolve(unwrap<T>(res.statusCode, res.data))
        } catch (e) {
          reject(e)
        }
      },
      fail: (err) => reject(new ApiError('NETWORK', `连不上服务器（${err.errMsg}）`)),
    })
  })
}

export interface UploadOptions {
  url: string
  filePath: string
  /** 文件字段名 */
  name: string
  formData: Record<string, string>
  header?: Record<string, string>
}

export function upload<T>(options: UploadOptions): Promise<T> {
  return new Promise((resolve, reject) => {
    uni.uploadFile({
      url: API_BASE + options.url,
      filePath: options.filePath,
      name: options.name,
      formData: options.formData,
      header: { ...authHeader(), ...options.header },
      timeout: 30000,
      success: (res) => {
        let body: unknown = null
        try {
          body = JSON.parse(res.data)
        } catch {
          // 不是 JSON（例如网关的错误页），按 HTTP 状态码处理
        }
        try {
          resolve(unwrap<T>(res.statusCode, body))
        } catch (e) {
          reject(e)
        }
      },
      fail: (err) => reject(new ApiError('NETWORK', `上传失败（${err.errMsg}）`)),
    })
  })
}
