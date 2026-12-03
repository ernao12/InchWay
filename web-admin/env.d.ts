/// <reference types="vite/client" />

declare module '*.vue' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<object, object, unknown>
  export default component
}

/** 从 deploy/.env 读的配置（vite.config.ts 的 envPrefix 只放行这几项）。 */
interface ImportMetaEnv {
  /** 高德 Web 端（JS API）Key */
  readonly AMAP_WEB_KEY?: string
  /** 高德 Web 端（JS API）安全密钥 */
  readonly AMAP_SECURITY_JS_CODE?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
