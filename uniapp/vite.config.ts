import { defineConfig } from 'vite'
import uni from '@dcloudio/vite-plugin-uni'

// H5 开发时把 /api 和求助推送的 WebSocket /ws 转发到本机后端（http://localhost:18080）。
// 端口放在 1xxxx 段：这台机器重启后 Windows 会重新保留一批端口，Vite 默认的 5173 曾落在保留段里。
export default defineConfig({
  plugins: [uni()],
  server: {
    port: 15174,
    strictPort: true,
    proxy: {
      '/api': 'http://localhost:18080',
      '/ws': { target: 'ws://localhost:18080', ws: true },
    },
  },
})
