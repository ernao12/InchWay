import type { Fix } from '../api/help'

/** 一次定位的结果：坐标 + 精度（米，拿不到时为 undefined）。 */
export interface LocatedFix extends Fix {
  accuracy?: number
}

/** 取一次 WGS-84 定位（小程序高精度最多等 8 秒；H5 浏览器定位同样 8 秒超时）。 */
export function locateOnce(): Promise<Fix> {
  return new Promise((resolve, reject) => {
    uni.getLocation({
      type: 'wgs84',
      isHighAccuracy: true,
      highAccuracyExpireTime: 8000,
      success: (res) => resolve({ lng: res.longitude, lat: res.latitude }),
      fail: (err) =>
        reject(
          new Error(
            /auth|permission|denied/i.test(err.errMsg)
              ? '没有定位权限：请在设置里允许使用位置信息'
              : '定位失败：请到开阔的地方重试',
          ),
        ),
    })
  })
}

/**
 * 取一次 GCJ-02 定位：地图（小程序腾讯地图、H5 高德地图）、附近障碍和“还在吗？”都用 GCJ-02。
 *
 * 小程序直接要 gcj02。H5 的浏览器只给 WGS-84，uni-app 要在 manifest 里配地图服务商的 Key 才能转换
 * （Key 不能写进入库的 manifest），否则定位直接失败；所以 H5 改用高德 JS API 的定位插件，它直接返回 GCJ-02。
 * 两端都由平台给出 GCJ-02，前端自己不做坐标换算（铁律 1）。
 */
export function locateGcj(): Promise<LocatedFix> {
  // #ifdef H5
  if (typeof window !== 'undefined') {
    return locateWithAMap()
  }
  // #endif
  return new Promise((resolve, reject) => {
    uni.getLocation({
      type: 'gcj02',
      isHighAccuracy: true,
      highAccuracyExpireTime: 8000,
      success: (res) => resolve({ lng: res.longitude, lat: res.latitude, accuracy: res.accuracy }),
      fail: (err) =>
        reject(
          new Error(
            /auth|permission|denied/i.test(err.errMsg)
              ? '没有定位权限：请在设置里允许使用位置信息'
              : '定位失败：请到开阔的地方重试，或在地图上点选',
          ),
        ),
    })
  })
}

// #ifdef H5
/** H5：高德定位插件（浏览器定位 + 高德换算）。不用 IP 定位兜底：城市级的位置会误导附近查询和反馈。 */
async function locateWithAMap(): Promise<LocatedFix> {
  const { loadAMap } = await import('./amap')
  const AMap = await loadAMap()
  return new Promise((resolve, reject) => {
    const geolocation = new AMap.Geolocation({ enableHighAccuracy: true, timeout: 8000, noIpLocate: 3, convert: true })
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    geolocation.getCurrentPosition((status: string, result: any) => {
      if (status === 'complete' && result?.position) {
        resolve({ lng: result.position.getLng(), lat: result.position.getLat(), accuracy: result.accuracy ?? undefined })
        return
      }
      const message = String(result?.message ?? '')
      reject(
        new Error(
          /permission|denied/i.test(message)
            ? '没有定位权限：请在浏览器里允许使用位置信息'
            : '定位失败：请到开阔的地方重试，或在地图上点选',
        ),
      )
    })
  })
}
// #endif
