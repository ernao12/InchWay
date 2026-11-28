import 'vue-router'

declare module 'vue-router' {
  interface RouteMeta {
    /** 不登录也能访问 */
    public?: boolean
    /** 页面标题，显示在顶栏和浏览器标签上 */
    title?: string
  }
}
