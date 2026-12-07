// @ts-check
// ECharts 围栏绘制（从 utils/markdown.js 抽出）：半截 JSON 探测、直角坐标轴补齐、节点复用与 LRU。
//
// 抽出理由：约 200 行，是「一份 option JSON → canvas」的全部细节；与 mermaid、KPI、图表卡头无关。
// 与图表卡头的关系只有一处：画成功后要挂卡头（mountChartHead），通过参数注入而不是互相 import。

import { fixChartHeader } from '../chartLayout'
import { markDiagramPending } from './chartTips'
import { showDiagramError, diagramSource } from './diagramParts'
import {
  ecLive, ecNodeCache, EC_NODE_CACHE_MAX, ecCacheDispose,
  getEcharts, getEchartsThemeName, loadEcharts
} from './runtime'

// 导出快照的画布尺寸：宽够放 30 个类目轴的日期，高比屏上那 300px 松一点，
// 免得图例被标题挤过后显得局促（pixelRatio 2 出图，位图 1720×680）。
export const EC_SNAPSHOT_W = 860
export const EC_SNAPSHOT_H = 340

/**
 * 半截 JSON 探测：strip 掉字符串字面量后数花括号配平，再要求结尾是 `}`/`]`。
 * 流式补全/重生成期间源码经常先到一半——这种情况**不写 data-done**，
 * 下一轮 enhance（源码长全后）自动重画；写 done 反而把半截图钉死成错误。
 */
export const chartOptionTruncated = code => {
  const bare = code.replace(/"(?:[^"\\]|\\.)*"/g, '""').replace(/'(?:[^'\\]|\\.)*'/g, "''")
  let depth = 0
  for (const c of bare) {
    if (c === '{' || c === '[') depth++
    else if (c === '}' || c === ']') depth--
  }
  return depth > 0 || !/[}\]]\s*$/.test(code)
}

/**
 * 补齐直角坐标轴：模型偶尔会给出「有 line/bar/heatmap 系列、却漏了 xAxis/yAxis」的
 * option（统计图围栏里最典型），ECharts 会直接抛 `xAxis "0" not found` 导致整图渲染失败。
 * 这里在绘制前按系列类型补一套最小可用的坐标轴——只补真正缺失的那一根，且只处理
 * cartesian2d 系列（pie/polar/calendar/geo 等本来就不需要 xAxis，原样放行）。
 * 图表源码区仍展示模型给的原始 JSON，补轴只影响渲染，不改原文。
 */
const CARTESIAN_SERIES_TYPES = new Set(['line', 'bar', 'scatter', 'effectScatter', 'candlestick', 'boxplot', 'pictorialBar', 'heatmap'])
const hasAxis = a => Array.isArray(a) ? a.length > 0 : !!(a && typeof a === 'object')
export const ensureCartesianAxes = opt => {
  const series = Array.isArray(opt.series) ? opt.series : (opt.series && typeof opt.series === 'object' ? [opt.series] : [])
  const cart = series.filter(s => s && typeof s === 'object' && CARTESIAN_SERIES_TYPES.has(s.type) && (s.coordinateSystem || 'cartesian2d') === 'cartesian2d')
  if (!cart.length) return opt
  const hasHeat = cart.some(s => s.type === 'heatmap')
  if (!hasAxis(opt.xAxis)) {
    const x = { type: 'category' }
    // 折线/散点默认贴轴排布；柱状与热力图保留类目间隙
    if (!cart.some(s => s.type === 'bar' || s.type === 'heatmap')) x.boundaryGap = false
    opt.xAxis = x
  }
  if (!hasAxis(opt.yAxis)) opt.yAxis = { type: hasHeat ? 'category' : 'value' }
  return opt
}

/** 把画好的宿主搬回容器：移动节点不清 canvas 位图，所以零重画。宽度可能变了
 *  （换端/改窗/气泡宽窄）才 resize，不一致才动，否则连布局都不碰。 */
export const adoptEChartHost = (el, host, code, srcPre, mountHead) => {
  el.textContent = ''
  el.appendChild(host)
  const echarts = getEcharts()
  const inst = echarts?.getInstanceByDom(host)
  const cv = host.querySelector('canvas')
  if (inst && cv && (Math.abs(cv.clientWidth - host.clientWidth) > 1 || Math.abs(cv.clientHeight - host.clientHeight) > 1)) {
    try { inst.resize() } catch (e) { /* 忽略 */ }
  }
  el.dataset.state = 'ok'
  el.dataset.done = code
  el.appendChild(diagramSource(code, false, srcPre))
  let opt = null
  try { opt = JSON.parse(code) } catch (e) { /* paintEChart 已校验过 */ }
  mountHead(el, code, opt || {})
  ecLive.add(new WeakRef(host))
  ecNodeCache.delete(code)
  ecNodeCache.set(code, host)   // LRU touch
}

/**
 * 绘制一份 ECharts option。与 mermaid 同一套幂等语义：
 * 成功/失败都写 data-done（源码不变不重画），唯独「半截 JSON」不写——等源码补全后自愈。
 *
 * <p>安全口径：只走 JSON.parse（不 eval），option 里不可能有可执行代码；
 * 图表画在 canvas 上，文本都进 echarts 自己的绘制层，不产生可注入的 HTML。
 *
 * @param {any} el 容器
 * @param {string} code option JSON
 * @param {(el: any, code: string, opt: any) => void} mountHead 画成功后挂卡头（由 chartCard 注入）
 */
/** 解析 option；失败/半截/缺 series 时已就地落好提示，返回 null */
function parseChartOption(el, code) {
  let opt
  try {
    opt = JSON.parse(code)
  } catch (e) {
    if (chartOptionTruncated(code)) return null   // 半截 JSON：不写 done，源码补全后自愈
    showDiagramError(el, code, new Error('option 不是合法 JSON：' + (e && e.message ? String(e.message).split('\n')[0] : '解析失败')))
    return null
  }
  if (!opt || typeof opt !== 'object' || Array.isArray(opt) || !opt.series) {
    if (chartOptionTruncated(code)) return null
    showDiagramError(el, code, new Error('option 缺少 series 字段（至少要有一组 series 才有东西可画）'))
    return null
  }
  return opt
}

export const paintEChart = async (el, code, mountHead) => {
  const srcPre = el.querySelector('.md-diagram-src-code')
  // 解析与首次加载 echarts 期间一直挂着「准备中」：中途切到空态会把卡片高度抽掉一帧，流式里就是肉眼一跳
  markDiagramPending(el)
  const opt = parseChartOption(el, code)
  if (!opt) return
  let echarts
  try {
    echarts = await loadEcharts()
  } catch (e) {
    el.textContent = ''
    showDiagramError(el, code, new Error('图表组件加载失败：' + (e && e.message ? e.message : e)),
      () => paintEChart(el, code, mountHead))
    return
  }
  el.textContent = ''
  // 节点复用：同源码的图刚画过（宿主+canvas+实例都活着、且不在当前文档里——
  // 正是被 v-html 重建挤出去的那份）就直接搬回来，不重画。流式每帧 / 折叠展开
  // 都走这条路，图表不再闪。若实例已没了（被清扫/淘汰）则按无缓存重新画。
  const cachedHost = ecNodeCache.get(code)
  if (cachedHost && cachedHost.dataset.ecCode === code && !cachedHost.isConnected) {
    if (echarts.getInstanceByDom(cachedHost)) {
      adoptEChartHost(el, cachedHost, code, srcPre, mountHead)
      return
    }
    ecNodeCache.delete(code)
  }
  const host = document.createElement('div')
  host.className = 'md-echart-canvas'
  el.appendChild(host)
  // 顶部排版校正放在宿主节点挂上之后：百分比定位要按真实画布高度换算
  ensureCartesianAxes(opt)
  fixChartHeader(opt, host.clientHeight)
  let inst
  try {
    inst = echarts.init(host, getEchartsThemeName(), { renderer: 'canvas' })
    inst.setOption(opt)
  } catch (e) {
    try { inst?.dispose() } catch (e2) { /* 尽力而为 */ }
    el.textContent = ''
    showDiagramError(el, code, e, () => paintEChart(el, code, mountHead))
    return
  }
  el.dataset.state = 'ok'
  el.dataset.done = code
  el.appendChild(diagramSource(code, false, srcPre))
  mountHead(el, code, opt)
  // 入节点缓存（同 code 覆盖旧值）：LRU 满时淘汰最老的一张并 dispose 其实例
  host.dataset.ecCode = code
  ecNodeCache.set(code, host)
  if (ecNodeCache.size > EC_NODE_CACHE_MAX) {
    const oldestKey = ecNodeCache.keys().next().value
    const oldestHost = ecNodeCache.get(oldestKey)
    ecNodeCache.delete(oldestKey)
    if (oldestHost && !oldestHost.isConnected) ecCacheDispose(oldestHost)
  }
  ecLive.add(new WeakRef(host))
}
