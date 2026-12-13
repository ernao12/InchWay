/// <reference types="vite/client" />

/** 高德 Web 端（JS API）Key 和安全密钥：vite.config.ts 从 deploy/.env 读取后在编译时替换，只在 H5 用。 */
declare const __AMAP_WEB_KEY__: string
declare const __AMAP_SECURITY_JS_CODE__: string

declare module '*.vue' {
  import { DefineComponent } from 'vue'
  // eslint-disable-next-line @typescript-eslint/no-explicit-any, @typescript-eslint/ban-types
  const component: DefineComponent<{}, {}, any>
  export default component
}
