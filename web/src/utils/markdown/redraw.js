// @ts-check
// 主题切换后重画全部图表（从 utils/markdown.js 抽出）。
//
// 抽出理由：它同时要动 mermaid 与 echarts 两套缓存，是「两者之间的协调」；
// 放在任一绘制层里都会让那一层反向依赖另一层。

import { resetMermaidTheme, invalidateChartCache, hasMermaid, hasEcharts } from './runtime'
import { enhanceDiagrams, mermaidCache } from './diagrams'

/**
 * 主题切换后重画已渲染的图表（mermaid 配色烘进 svg，改 CSS 变量没用，必须重画）。
 * 容器上的 data-code/data-done 就是重画依据：清掉 done 即触发 enhanceDiagrams 再画一遍。
 * 由汇总出口的 themeState 监听自动调用；也可由页面在容器就绪后手动调（首帧兜底）。
 */
export const redrawDiagrams = root => {
  resetMermaidTheme()
  // echarts 配色同样烘死在 canvas 里：主题变量值变了，重注册主题后再统一重画。
  // 节点缓存里的位图全是旧配色，必须整体作废（dispose 实例）后按新主题重画。
  if (hasEcharts()) invalidateChartCache()
  root.querySelectorAll('.md-diagram[data-md-diagram][data-done]').forEach(el => { delete el.dataset.done })
  mermaidCache.clear()
  enhanceDiagrams(root)
}

export { hasMermaid, hasEcharts }
