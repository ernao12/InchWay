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
  return 'http://localhost:8080/api/v1'
  // #endif
}

export const API_BASE: string = (import.meta.env.VITE_API_BASE as string | undefined) || defaultBase()
