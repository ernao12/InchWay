import { defineConfig, loadEnv } from 'vite'
import uni from '@dcloudio/vite-plugin-uni'

// H5 开发时把 /api 和求助推送的 WebSocket /ws 转发到本机后端。两套端口可以同时开：
// - 默认（npm run dev:h5）：负责人演示用，后端 18080（开发库 inchway），H5 15174；
// - npm run dev:h5:test（--mode test，读本目录的 .env.test）：Claude Code 测试用，后端 18090（测试库），H5 15184。
// 端口放在 1xxxx 段：这台机器重启后 Windows 会重新保留一批端口，Vite 默认的 5173 曾落在保留段里。
//
// 高德 Web 端（JS API）的 Key 和安全密钥从 deploy/.env 读（不入库，铁律 5），只给 H5 的路线页地图用：
// loadEnv 只取这两个变量名，在编译时替换进代码；用到它们的代码都在 #ifdef H5 里，小程序包里没有。
// 小程序的地图组件是微信自带的（腾讯地图），不需要 Key。
export default defineConfig(({ mode }) => {
  const deploy = loadEnv(mode, '../deploy', ['AMAP_WEB_KEY', 'AMAP_SECURITY_JS_CODE'])
  const ports = loadEnv(mode, process.cwd(), 'INCHWAY_')
  const api = Number(ports.INCHWAY_API_PORT ?? 18080)
  const port = Number(ports.INCHWAY_DEV_PORT ?? 15174)
  return {
    plugins: [uni()],
    define: {
      __AMAP_WEB_KEY__: JSON.stringify(deploy.AMAP_WEB_KEY ?? ''),
      __AMAP_SECURITY_JS_CODE__: JSON.stringify(deploy.AMAP_SECURITY_JS_CODE ?? ''),
    },
    server: {
      port,
      strictPort: true,
      proxy: {
        '/api': `http://localhost:${api}`,
        '/ws': { target: `ws://localhost:${api}`, ws: true },
      },
    },
  }
})
