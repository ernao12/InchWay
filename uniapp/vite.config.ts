import { defineConfig, loadEnv } from 'vite'
import uni from '@dcloudio/vite-plugin-uni'

// H5 开发时把 /api 和求助推送的 WebSocket /ws 转发到本机后端（http://localhost:18080）。
// 端口放在 1xxxx 段：这台机器重启后 Windows 会重新保留一批端口，Vite 默认的 5173 曾落在保留段里。
//
// 高德 Web 端（JS API）的 Key 和安全密钥从 deploy/.env 读（不入库，铁律 5），只给 H5 的路线页地图用：
// loadEnv 只取这两个变量名，在编译时替换进代码；用到它们的代码都在 #ifdef H5 里，小程序包里没有。
// 小程序的地图组件是微信自带的（腾讯地图），不需要 Key。
export default defineConfig(({ mode }) => {
  const deploy = loadEnv(mode, '../deploy', ['AMAP_WEB_KEY', 'AMAP_SECURITY_JS_CODE'])
  return {
    plugins: [uni()],
    define: {
      __AMAP_WEB_KEY__: JSON.stringify(deploy.AMAP_WEB_KEY ?? ''),
      __AMAP_SECURITY_JS_CODE__: JSON.stringify(deploy.AMAP_SECURITY_JS_CODE ?? ''),
    },
    server: {
      port: 15174,
      strictPort: true,
      proxy: {
        '/api': 'http://localhost:18080',
        '/ws': { target: 'ws://localhost:18080', ws: true },
      },
    },
  }
})
