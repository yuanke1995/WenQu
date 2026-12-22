// 全局类型 shim（类型检查棘轮 P5）：
// 1) Vue 单文件组件在 TS 里按「默认导出组件对象」声明，解决 router.js / main.js 的 Cannot find module '*.vue'
declare module '*.vue' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<Record<string, unknown>, Record<string, unknown>, any>
  export default component
}

// 2) 应用自定义窗口事件的负载类型（main.js 等处通过 addEventListener 消费）
interface WindowEventMap {
  'app:forbidden': CustomEvent<string | undefined>
  'app:unauthorized': Event
}
