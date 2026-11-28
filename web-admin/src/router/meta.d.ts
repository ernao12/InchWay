import 'vue-router'

declare module 'vue-router' {
  interface RouteMeta {
    /** 不登录也能访问 */
    public?: boolean
    /** 页面标题，显示在顶栏和浏览器标签上 */
    title?: string
    /** 只有这些角色能进；不填表示所有管理端角色都能进 */
    roles?: string[]
  }
}
