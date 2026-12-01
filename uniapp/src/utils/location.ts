import type { Fix } from '../api/help'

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
