/**
 * H5 的高德地图 JS API 2.0（只在 H5 用；小程序用微信自带的地图组件）。
 * Key 和安全密钥由 vite.config.ts 从 deploy/.env 读取，在编译时替换（只进 H5 包，小程序包里没有）。
 * 高德底图是 GCJ-02，后端按 crs=GCJ02 返回坐标。
 * 正式对外部署前：给 Key 设域名白名单，安全密钥改为走服务端代理（_AMapSecurityConfig.serviceHost），和 web-admin 一样。
 */

// 高德 JS API 没有随包的类型声明，用到的类按 any 处理
// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type AMapNamespace = any

declare global {
  interface Window {
    AMap?: AMapNamespace
    _AMapSecurityConfig?: { securityJsCode?: string }
  }
}

let loading: Promise<AMapNamespace> | null = null

export function loadAMap(): Promise<AMapNamespace> {
  if (window.AMap) {
    return Promise.resolve(window.AMap)
  }
  if (loading) {
    return loading
  }
  const key = __AMAP_WEB_KEY__
  if (!key) {
    return Promise.reject(new Error('没有配置高德 Key（deploy/.env 的 AMAP_WEB_KEY），H5 地图不可用'))
  }
  window._AMapSecurityConfig = { securityJsCode: __AMAP_SECURITY_JS_CODE__ }
  loading = new Promise((resolve, reject) => {
    const script = document.createElement('script')
    script.src = `https://webapi.amap.com/maps?v=2.0&key=${encodeURIComponent(key)}&plugin=AMap.Scale,AMap.ToolBar,AMap.Geolocation`
    script.async = true
    script.onload = () => (window.AMap ? resolve(window.AMap) : reject(new Error('高德地图加载失败')))
    script.onerror = () => {
      loading = null
      script.remove()
      reject(new Error('高德地图脚本加载失败，检查网络'))
    }
    document.head.appendChild(script)
  })
  return loading
}
