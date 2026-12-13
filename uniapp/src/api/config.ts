/**
 * 后端地址。
 * - H5：开发时走 Vite 代理（同源 /api，见 vite.config.ts）。
 * - 小程序：必须写完整地址。开发者工具里勾选“不校验合法域名”后可以用本机地址；真机预览要换成手机能访问到的地址
 *   （局域网 IP，或上线后的 HTTPS 域名）。
 * 都可以用环境变量 VITE_API_BASE 覆盖，写在 uniapp/.env.local（不入库）。
 */
function defaultBase(): string {
  // #ifdef H5
  return '/api/v1'
  // #endif
  // #ifndef H5
  return 'http://localhost:18080/api/v1'
  // #endif
}

export const API_BASE: string = (import.meta.env.VITE_API_BASE as string | undefined) || defaultBase()

/** 求助推送的 WebSocket 地址（H5 走 Vite 代理的同源 /ws；小程序写完整地址），可用 VITE_WS_BASE 覆盖。 */
function defaultWsBase(): string {
  // #ifdef H5
  return `${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws`
  // #endif
  // #ifndef H5
  return 'ws://localhost:18080/ws'
  // #endif
}

export const WS_BASE: string = (import.meta.env.VITE_WS_BASE as string | undefined) || defaultWsBase()
