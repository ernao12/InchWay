/**
 * 高德地图 JS API 2.0（规划 §7.3）。按需加载官方脚本，Key 和安全密钥来自 deploy/.env。
 * 高德底图是 GCJ-02 坐标，所以请求后端时声明 crs=GCJ02，坐标转换由后端在 API 边界完成，前端不做换算（铁律 1）。
 *
 * 目前只有“试点路网”页用高德；事件地图、蜂窝图、复核小地图仍是 Leaflet + OSM（见 basemap.ts），之后再迁。
 * 正式对外部署前：给 Key 设域名白名单，安全密钥改为走服务端代理（_AMapSecurityConfig.serviceHost）。
 */
export const AMAP_CRS = 'GCJ02' as const

/** 高德 JS API 没有随包的类型声明，这里不逐个声明，用到的类按 any 处理。 */
// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type AMapNamespace = any

declare global {
  interface Window {
    AMap?: AMapNamespace
    _AMapSecurityConfig?: { securityJsCode?: string; serviceHost?: string }
  }
}

let loading: Promise<AMapNamespace> | null = null

/** deploy/.env 里有没有填高德 Web 端 Key。 */
export function amapConfigured(): boolean {
  return Boolean(import.meta.env.AMAP_WEB_KEY)
}

/** 加载高德 JS API（只加载一次）；带上比例尺和缩放工具条插件。 */
export function loadAMap(): Promise<AMapNamespace> {
  if (window.AMap) {
    return Promise.resolve(window.AMap)
  }
  if (loading) {
    return loading
  }
  const key = import.meta.env.AMAP_WEB_KEY
  if (!key) {
    return Promise.reject(
      new Error('没有配置高德 Key：在 deploy/.env 里填 AMAP_WEB_KEY 和 AMAP_SECURITY_JS_CODE，再重启开发服务器'),
    )
  }
  window._AMapSecurityConfig = { securityJsCode: import.meta.env.AMAP_SECURITY_JS_CODE }
  loading = new Promise((resolve, reject) => {
    const script = document.createElement('script')
    script.src = `https://webapi.amap.com/maps?v=2.0&key=${encodeURIComponent(key)}&plugin=AMap.Scale,AMap.ToolBar`
    script.async = true
    script.onload = () => {
      if (window.AMap) {
        resolve(window.AMap)
      } else {
        loading = null
        reject(new Error('高德地图脚本加载了，但没有拿到 AMap 对象'))
      }
    }
    script.onerror = () => {
      loading = null
      script.remove()
      reject(new Error('高德地图脚本加载失败，检查网络'))
    }
    document.head.appendChild(script)
  })
  return loading
}
