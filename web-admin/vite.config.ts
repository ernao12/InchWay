import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 开发时把 /api 转发到本机后端（http://localhost:8080），前端代码里只写相对路径。
// 端口不用 Vite 默认的 5173：这台机器重启后 Windows 会重新保留一批端口（netsh interface ipv4 show
// excludedportrange protocol=tcp），5173 曾落在保留段里。与其他本机端口一样放在 1xxxx 段。
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 15173,
    strictPort: true,
    proxy: {
      '/api': 'http://localhost:8080',
    },
  },
  preview: {
    port: 15173,
    strictPort: true,
  },
})
