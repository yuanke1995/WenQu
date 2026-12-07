// @ts-check
// Markdown 富渲染的运行时状态（从 utils/markdown.js 抽出）：mermaid / echarts 的懒加载单例、
// 主题注册、图表实例清扫与窗口缩放。
//
// 抽出理由：这块是「重依赖只加载一次」的共享状态，被 mermaid 绘制、echarts 绘制、图表卡头
// 三处读取；留在渲染管线里会让那三块互相 import 成环。

import { fixChartHeader } from '../chartLayout'

// ==================== Mermaid 懒加载单例 ====================
// 首次遇到图表时才 import，避免首屏为用不到的 1MB 付出代价
let mermaidMod = null
// mermaid 把配色烘进 svg 的 fill/stroke 里（不读 CSS 变量），所以主题必须跟着 html[data-theme] 走，
// 否则暗色下是「白底黑字」浮在深色面板上。themeChanges 交给调用方在切换主题时重挂（见 watchTheme）。
export const isDark = () => {
  try { return document.documentElement.getAttribute('data-theme') === 'dark' } catch (e) { return false }
}
let mermaidTheme = null
const applyMermaidTheme = () => {
  if (!mermaidMod) return
  const want = isDark() ? 'dark' : 'default'
  if (want === mermaidTheme) return
  mermaidTheme = want
  mermaidMod.initialize({ startOnLoad: false, securityLevel: 'strict', theme: want, fontFamily: 'inherit' })
}
export const loadMermaid = async () => {
  if (!mermaidMod) {
    mermaidMod = (await import('mermaid')).default
    // strict：mermaid 自己消毒图上的标签文本（用户输入会进节点名），不给它往 DOM 塞任意 HTML 的口子
    applyMermaidTheme()
  }
  return mermaidMod
}
export const hasMermaid = () => !!mermaidMod
export const resetMermaidTheme = () => applyMermaidTheme()

// ==================== ECharts 懒加载单例 ====================
// 懒加载整包 echarts：回答里的图什么类型都可能出现（折线/柱/饼/散点…），按需分包省下的体积
// 远抵不上「模型用了没注册的图类型白画布」的排查成本；与 mermaid 同策略，首屏不为它付钱。
let echartsMod = null
let echartsThemeName = null
export const getEcharts = () => echartsMod
export const getEchartsThemeName = () => echartsThemeName
export const hasEcharts = () => !!echartsMod

// echarts 走 canvas，不解析 CSS 变量——配色必须从 CSS 变量读**实际值**烘进主题（与知识图谱弹窗同一铁律）。
// 色值本体全部住在 app.css 的 token 层（--app-chart-* 与基础面变量），这里只做读取，不写死 hex。
const cssVar = name => {
  try {
    return getComputedStyle(document.documentElement).getPropertyValue(name).trim() || ''
  } catch (e) { return '' }
}
// 依次取第一个非空变量值；全空返回 undefined（交给 echarts 默认值，不猜色）
export const pickVar = (...names) => {
  for (const n of names) {
    const v = cssVar(n)
    if (v) return v
  }
  return undefined
}
// hex → rgba：splitLine/网格线要半透明，直接用实色描边在浅色面板上会显脏
const withAlpha = (color, a) => {
  const m = /^#([0-9a-f]{6})$/i.exec(color || '')
  if (!m) return color
  const n = parseInt(m[1], 16)
  return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${a})`
}
const registerEchartsTheme = () => {
  if (!echartsMod) return
  const text = pickVar('--app-text', '--app-text2')
  const text2 = pickVar('--app-text2', '--app-text3')
  const border = pickVar('--app-border', '--app-border-strong')
  const panel = pickVar('--app-panel')
  const palette = ['--app-chart-1', '--app-chart-2', '--app-chart-3', '--app-chart-4',
    '--app-chart-5', '--app-chart-6', '--app-chart-7'].map(pickVar).filter(Boolean)
  echartsThemeName = 'wenqu-md'
  echartsMod.registerTheme(echartsThemeName, {
    backgroundColor: 'transparent',
    color: palette.length ? palette : undefined,
    textStyle: { color: text },
    title: { textStyle: { color: text } },
    legend: { textStyle: { color: text2 } },
    tooltip: {
      backgroundColor: panel, borderWidth: 1, borderColor: border,
      textStyle: { color: text }, extraCssText: 'box-shadow:none;'
    },
    categoryAxis: {
      axisLine: { lineStyle: { color: border } },
      axisTick: { lineStyle: { color: border } },
      axisLabel: { color: text2 },
      splitLine: { show: false }
    },
    valueAxis: {
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: { color: text2 },
      splitLine: { lineStyle: { color: withAlpha(border, 0.85) } }
    }
  })
  return echartsThemeName
}
/** 懒加载兜底：动态 import 若因网络/缓存/旧 chunk 404 卡住或失败，不能让图表永远停在「准备中」 */
const ECHARTS_LOAD_TIMEOUT = 20000
export const loadEcharts = async () => {
  if (!echartsMod) {
    let timer = 0
    const timeout = new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error('图表组件加载超时')), ECHARTS_LOAD_TIMEOUT)
    })
    try {
      echartsMod = await Promise.race([import('echarts'), timeout])
    } finally {
      clearTimeout(timer)
    }
    registerEchartsTheme()
    installChartResize()
  }
  return echartsMod
}
export const reregisterEchartsTheme = () => registerEchartsTheme()

// 实例清扫与窗口缩放：消息 DOM 会被 v-html 整棵重建，echarts 全局注册表对实例是**强引用**，
// 不 dispose 就一直滞留（长会话越聊越占内存）。这里只留 WeakRef，每次画图前把已脱离文档的实例收掉。
export const ecLive = new Set()

// 画好的 echarts 宿主节点按源码缓存（宿主 + canvas 位图 + 实例一起复用）。
// 为什么需要：流式期间/折叠思考块都会让 v-html 把整棵消息 DOM 重建一遍，容器每次都是
// 全新节点，只能重新 init+setOption 整幅重画——这就是「图表一直闪到输出完」「展开收缩
// 一下重画一遍」的根因。mermaid 靠缓存 svg 串躲过了；echarts 把画好的宿主节点缓存起来，
// 重渲染时直接搬回新 DOM（移动节点不清 canvas 位图），零重画零闪烁。
// LRU 上限防长会话无限囤 canvas；主题切换时整体作废重画（配色烘死在 canvas 里）。
export const ecNodeCache = new Map()
export const EC_NODE_CACHE_MAX = 16
export const ecCacheDispose = host => {
  try { echartsMod?.getInstanceByDom(host)?.dispose() } catch (e) { /* 尽力而为 */ }
}

export const sweepDetachedCharts = () => {
  if (!echartsMod) return
  for (const ref of ecLive) {
    const dom = ref.deref()
    if (!dom) { ecLive.delete(ref); continue }
    if (!dom.isConnected) {
      // 在节点缓存里的宿主只是暂时离场（等着被下一帧搬回去），不能 dispose
      if (!(dom.dataset.ecCode && ecNodeCache.get(dom.dataset.ecCode) === dom)) {
        try { echartsMod.getInstanceByDom(dom)?.dispose() } catch (e) { /* 已被外部 dispose 也无妨 */ }
      }
      ecLive.delete(ref)
    }
  }
}
let ecResizeInstalled = false
const installChartResize = () => {
  if (ecResizeInstalled) return
  ecResizeInstalled = true
  window.addEventListener('resize', () => {
    if (!echartsMod) return
    for (const ref of ecLive) {
      const dom = ref.deref()
      if (dom && dom.isConnected) { try { echartsMod.getInstanceByDom(dom)?.resize() } catch (e) { /* 忽略 */ } }
    }
  })
}

/** 主题切换后作废节点缓存并重注册 echarts 主题（配色烘死在 canvas 里） */
export const invalidateChartCache = () => {
  if (echartsMod) {
    for (const host of ecNodeCache.values()) ecCacheDispose(host)
    registerEchartsTheme()
  }
  ecNodeCache.clear()
}

export { fixChartHeader }
