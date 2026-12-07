// @ts-check
// 图表/指标卡的「准备中」与错误卡（从 utils/markdown.js 抽出）：两处（mermaid / echarts / KPI）
// 共用的占位与失败提示节点。
//
// 抽出理由：这几个构造函数被绘制层与调度层同时使用，独立成小模块避免绘制层与调度层互相 import。

export const chartPendingTip = text => {
  const tip = document.createElement('div')
  tip.className = 'md-diagram-pending'
  tip.textContent = text
  return tip
}

/** 流式占位：mermaid 半截源码画必失败（且无完整性判据），先落个明确的「准备中」提示，流结束由调用方补画。
 *  文案与 md.css 的 :not([data-state])::after 初始占位一致——两拍之间容器重建由 CSS 兜住，不闪变 */
export const markDiagramPending = el => {
  el.dataset.state = 'pending'
  el.textContent = ''
  el.appendChild(chartPendingTip('图表准备中…'))
}
