/**
 * wot-design-uni 发布的是 .ts/.vue 源码而不是声明文件，skipLibCheck 管不到它；让 vue-tsc 直接检查会把它内部
 * 与本工程编译选项不兼容的地方（隐式 any、importsNotUsedAsValues 等）一起报错。
 * 所以 tsconfig 的 paths 把 'wot-design-uni' 指到这个文件，只声明本工程用到的 API；打包时 Vite 仍然用真正的包。
 * 代价：模板里的 wd-* 组件不做属性类型检查（开发时 Vue 会在控制台警告错误的属性）。用到新的 API 时在这里补声明。
 */
type ToastOptions = string | Record<string, unknown>

export interface Toast {
  show(options: ToastOptions): void
  success(options: ToastOptions): void
  error(options: ToastOptions): void
  info(options: ToastOptions): void
  warning(options: ToastOptions): void
  loading(options: ToastOptions): void
  close(): void
}

/** 页面里要放一个 <wd-toast />。 */
export function useToast(selector?: string): Toast
