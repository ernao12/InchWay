/**
 * 高德地图 JS API 2.0（规划 §7.3）。按需加载官方脚本，Key 和安全密钥来自 deploy/.env。
 * 高德底图是 GCJ-02 坐标，所以请求后端时声明 crs=GCJ02，坐标转换由后端在 API 边界完成，前端不做换算（铁律 1）。
 * 管理端的地图（事件地图、蜂窝图、复核小地图、试点路网）都用这里的函数。
 * 正式对外部署前：给 Key 设域名白名单，安全密钥改为走服务端代理（_AMapSecurityConfig.serviceHost）。
 */
import type { Bbox } from '../api/admin'

export const AMAP_CRS = 'GCJ02' as const
/** 与后端一致：可视范围的经纬度跨度都不能超过 1 度。 */
export const MAX_SPAN_DEG = 1
/** 没有活事件、也没有上次的视野时的默认视野：北京市中心（公开示例点，与试点无关）。 */
export const FALLBACK_VIEW = { lng: 116.404, lat: 39.915, zoom: 13 }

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

export interface MapOptions {
  /** 初始中心 [lng, lat]（GCJ-02），不给就用默认视野 */
  center?: [number, number]
  zoom?: number
  /** 滚轮缩放；长页面里关掉，滚轮留给页面滚动 */
  scrollWheel?: boolean
  /** 方向键平移；页面有方向键快捷键时关掉 */
  keyboard?: boolean
}

/** 建一张带比例尺和缩放按钮的 2D 地图。 */
export async function createMap(
  el: HTMLElement,
  opts: MapOptions = {},
): Promise<{ AMap: AMapNamespace; map: AMapNamespace }> {
  const AMap = await loadAMap()
  const map = new AMap.Map(el, {
    viewMode: '2D',
    center: opts.center ?? [FALLBACK_VIEW.lng, FALLBACK_VIEW.lat],
    zoom: opts.zoom ?? FALLBACK_VIEW.zoom,
    scrollWheel: opts.scrollWheel ?? true,
    keyboardEnable: opts.keyboard ?? true,
  })
  map.addControl(new AMap.Scale())
  map.addControl(new AMap.ToolBar({ position: 'RT' }))
  return { AMap, map }
}

/** 等地图初始化完再定视野（太早调 setBounds、setFitView 不生效）；最多等 3 秒，免得 complete 事件没来就一直等。 */
export function whenReady(map: AMapNamespace, timeoutMs = 3000): Promise<void> {
  return new Promise((resolve) => {
    const timer = setTimeout(resolve, timeoutMs)
    map.on('complete', () => {
      clearTimeout(timer)
      resolve()
    })
  })
}

/** 当前视野的经纬度范围（地图坐标系，即 GCJ-02）。 */
export function viewBbox(map: AMapNamespace): Bbox {
  const b = map.getBounds()
  const sw = b.getSouthWest()
  const ne = b.getNorthEast()
  return { west: sw.getLng(), south: sw.getLat(), east: ne.getLng(), north: ne.getLat() }
}

/** 一组坐标的外包框；pad 是四周各外扩的比例（0.4 即外扩 40%）。 */
export function boxOf(points: number[][], pad = 0): Bbox {
  let west = Infinity
  let south = Infinity
  let east = -Infinity
  let north = -Infinity
  for (const [lng, lat] of points) {
    west = Math.min(west, lng)
    east = Math.max(east, lng)
    south = Math.min(south, lat)
    north = Math.max(north, lat)
  }
  const dx = (east - west) * pad
  const dy = (north - south) * pad
  return { west: west - dx, south: south - dy, east: east + dx, north: north + dy }
}

/**
 * 把地图移到这个范围，最多放大到 maxZoom。直接跳到位、不做动画：后台标签页里动画帧不走，带动画的定位会停在半路。
 * 范围退化成一个点时直接按 maxZoom 居中。
 */
export function fitBox(AMap: AMapNamespace, map: AMapNamespace, box: Bbox, padding: number, maxZoom: number): void {
  if (box.east - box.west < 1e-6 && box.north - box.south < 1e-6) {
    map.setZoomAndCenter(maxZoom, [box.west, box.south], true)
    return
  }
  map.setBounds(new AMap.Bounds([box.west, box.south], [box.east, box.north]), true, [padding, padding, padding, padding])
  if (map.getZoom() > maxZoom) {
    map.setZoom(maxZoom, true)
  }
}
