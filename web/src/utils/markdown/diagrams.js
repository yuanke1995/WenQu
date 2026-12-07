// @ts-check
// Markdown 富渲染的异步补画层（从 utils/markdown.js 抽出）：mermaid 绘图、错误卡、源码折叠区、
// enhanceDiagrams 调度入口。
//
// 抽出理由：这是「渲染后把图补上」的那一层，依赖懒加载运行时与渲染层的围栏骨架，
// 但自身不含渲染逻辑；与 echarts 的绘制、图表卡头、预览弹层各自独立。

import { markDiagramPending } from './chartTips'
import { showDiagramError, diagramSource } from './diagramParts'
import { paintEChart } from './echartsPaint'
import { mountChartHead } from './chartCard'
import { paintKpi } from './chartCard'
import { loadMermaid, sweepDetachedCharts } from './runtime'

// 图 id 必须全局唯一且只含安全字符：mermaid 把它写进 svg 的 aria-labelledby/clip-path 引用里
let mmSeq = 0
export const nextDiagramId = () => 'mmd-' + Date.now().toString(36) + '-' + (mmSeq++)

// 源码 → svg 串（成功才留；LRU 上限防长会话无限增长）
export const mermaidCache = new Map()
const MERMAID_CACHE_MAX = 60

export const paintDiagram = async (mermaid, el, code) => {
  // 画之前先把源码 pre 摘下来暂存（成功后要换成图，失败时要留在 details 里）
  const srcPre = el.querySelector('.md-diagram-src-code')
  // 等 render 期间保持与流式占位同款的「准备中」，不切空态——切态会把高度抽掉一帧
  markDiagramPending(el)
  let svg = mermaidCache.get(code)
  if (svg === undefined) {
    try {
      svg = (await mermaid.render(nextDiagramId(), code)).svg
      mermaidCache.set(code, svg)
      if (mermaidCache.size > MERMAID_CACHE_MAX) mermaidCache.delete(mermaidCache.keys().next().value)
    } catch (e) {
      el.textContent = ''
      showDiagramError(el, code, e)
      return
    }
  }
  el.dataset.state = 'ok'
  el.dataset.done = code
  el.textContent = ''
  el.insertAdjacentHTML('afterbegin', svg)
  el.appendChild(diagramSource(code, false, srcPre))
}

/**
 * 渲染已插入 DOM 的 Mermaid 图表。
 *
 * <p>为什么必须独立于 renderMd：v-html 只能同步塞字符串，而 mermaid 是懒加载的 ~1MB 依赖且
 * mermaid.render 本身是异步的。所以渲染层只留占位容器，页面在 nextTick 后调本函数把图补上。
 *
 * <p>幂等两层：容器已处理过（data-done 等于当前源码）直接跳过——流式输出期间渲染层会被反复重跑，
 * 同一份源码重复进 mermaid.render 纯属浪费；源码相同的容器（同一张图常在多条消息里出现）复用
 * mermaidCache 的 svg 串不再画一遍。
 * <p>失败也写 data-done：同一段源码画挂了就是挂了（幂等），重试留给「源码变了」的情形——
 * 这正是流式补全后能自愈、而已渲染完的坏图不反复刷解析错误的原因。
 *
 * @param {object} [opts] 可选开关
 * @param {boolean} [opts.streaming] 正在流式输出。此时 mermaid **不尝试画**——半截围栏画必失败，
 *   且源码没有可靠的「写全了没有」判据，与其每帧闪解析错误不如就地落「接收中」提示，
 *   流结束后由调用方再跑一遍本函数补画；echarts 不受此开关影响（半截 JSON 自有截断探测兜底）。
 */
export const enhanceDiagrams = async (root, opts = {}) => {
  const streaming = !!opts.streaming
  // KPI 是同步渲染，先于图表跑：它不依赖懒加载，流式期间也能立刻出结果
  for (const el of root.querySelectorAll('.md-kpi[data-md-kpi]')) paintKpi(el)
  const list = Array.from(root.querySelectorAll('.md-diagram[data-md-diagram]'))
  if (!list.length) return
  sweepDetachedCharts()
  // 先取源码（还在 pre>code 里），再逐个画；echart 容器走另一条绘制线
  const jobs = list.map(el => ({
    el,
    code: el.querySelector('.md-diagram-src-code code')?.textContent || '',
    echart: el.hasAttribute('data-md-echart')
  })).filter(j => j.el.dataset.done !== j.code)
  if (!jobs.length) return
  const mmJobs = jobs.filter(j => !j.echart)
  const ecJobs = jobs.filter(j => j.echart)
  if (streaming) for (const j of mmJobs) markDiagramPending(j.el)
  else if (mmJobs.length) {
    // 首次遇到图表才懒加载 mermaid
    const mermaid = await loadMermaid()
    for (const j of mmJobs) await paintDiagram(mermaid, j.el, j.code)
  }
  for (const j of ecJobs) await paintEChart(j.el, j.code, mountChartHead)
}


