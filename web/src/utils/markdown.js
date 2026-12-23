// @ts-check
// ==================== Markdown 渲染公共模块（汇总出口） ====================
// 问答页（Chat.vue）与文档管理（Documents.vue）共用同一渲染管线：
// markdown-it + DOMPurify + highlight.js，图文交错、引用角标、代码复制按钮、富渲染。
// 纯函数设计：不依赖任何组件状态/消息上下文，产物 HTML 由调用方决定交互语义
// （Chat：角标→来源弹窗、图片→灯箱；Documents：仅展示）。
//
// 2026-12 按职责拆到 ./markdown/ 下（本文件只做转出 + 主题监听），各子模块分工：
//   media.js        图片兜底占位与 URL 前缀转出
//   icons.js        动作图标与按钮构造
//   render.js       同步渲染管线（markdown-it / DOMPurify / 围栏骨架 / 后处理 / LRU）
//   runtime.js      mermaid / echarts 懒加载单例、主题注册、实例清扫
//   diagrams.js     enhanceDiagrams 调度 + mermaid 补画
//   echartsPaint.js ECharts 围栏绘制（半截 JSON 探测、坐标轴补齐、节点复用）
//   chartCard.js    图表卡头 / 放大·下载·数据 / KPI 指标卡 / 导出快照
//   chartTips.js    图表「准备中」占位
//   diagramParts.js 图表源码折叠区与错误卡
//   reattach.js     流式期间把画好的 canvas 搬回新容器
//   interact.js     代码预览弹层 / 沙盒运行 / 动作入口与全局委托
//   redraw.js       主题切换后重画全部图表

import { watch } from 'vue'
import { themeState } from './theme'
import { hasMermaid, hasEcharts } from './markdown/runtime'
import { redrawDiagrams } from './markdown/redraw'

export { resolveImg, FALLBACK_IMG, onImgError } from './markdown/media'
export { copyCode, prepKnowledgeContent, renderMd } from './markdown/render'
export { enhanceDiagrams } from './markdown/diagrams'
export { reattachCharts } from './markdown/reattach'
export { snapshotEChart } from './markdown/chartCard'
export { handleMdAction } from './markdown/interact'
export { redrawDiagrams }

/** 主题切换自动重画：图表可能挂在任意消费方的容器里（本模块拿不到那些 ref），
 *  所以监听全局主题状态后扫描 document——图表容器数量是消息级的小量，扫一遍可接受。
 *  由入口显式安装，不在模块 import 时产生全局 watch。 */
export function installMarkdownThemeSync () {
  watch(() => themeState.value, () => {
    if (!hasMermaid() && !hasEcharts()) return   // 本次会话还没画过图，无需处理
    redrawDiagrams(document.body)
  })
}
