import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

// 开发时把 /api 转发到本机后端，前端代码里只写相对路径。两套端口可以同时开：
// - 默认（npm run dev）：负责人演示用，后端 18080（开发库 inchway），本页 15173；
// - npm run dev:test（--mode test，读本目录的 .env.test）：Claude Code 测试用，后端 18090（测试库 inchway_test），本页 15183。
// 端口不用 Vite 默认的 5173：这台机器重启后 Windows 会重新保留一批端口（netsh interface ipv4 show
// excludedportrange protocol=tcp），5173 曾落在保留段里。与其他本机端口一样放在 1xxxx 段。
//
// 高德 Key 从 deploy/.env 读（不入库，铁律 5）。envPrefix 精确列出要给前端的两项：Web 端（JS API）的 Key 和安全密钥；
// Web服务 Key（AMAP_SERVICE_KEY）只给后端用，和数据库密码、大模型 Key 一样不会进前端代码。
export default defineConfig(({ mode }) => {
  const ports = loadEnv(mode, process.cwd(), 'INCHWAY_')
  const api = Number(ports.INCHWAY_API_PORT ?? 18080)
  const port = Number(ports.INCHWAY_DEV_PORT ?? 15173)
  return {
    plugins: [vue()],
    envDir: '../deploy',
    envPrefix: ['VITE_', 'AMAP_WEB_KEY', 'AMAP_SECURITY_JS_CODE'],
    server: {
      port,
      strictPort: true,
      proxy: {
        '/api': `http://localhost:${api}`,
      },
    },
    preview: {
      port,
      strictPort: true,
    },
  }
})
