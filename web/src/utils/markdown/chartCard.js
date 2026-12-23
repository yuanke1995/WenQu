// @ts-check
// 图表卡头 / 图表动作 / KPI 指标卡（从 utils/markdown.js 抽出）：卡头上的「放大 / 下载 / 数据」、
// 弹层、数据表反解，以及 KPI 围栏的指标卡渲染。
//
// 抽出理由：约 250 行，是「图表画完之后给它套一层操作壳」的细节；与绘制本身、
// 预览弹层、沙盒运行无关。

import { message } from 'ant-design-vue'
import { lockBodyScroll } from '../bodyLock.js'
import { sanitizeFileName } from '../fileName'
import {
  EXPAND_ICON, DOWNLOAD_ICON, TABLE_ICON
} from './icons'
import { chartPendingTip } from './chartTips'
import {
  chartOptionTruncated, ensureCartesianAxes, EC_SNAPSHOT_W, EC_SNAPSHOT_H
} from './echartsPaint'
import { getEcharts, getEchartsThemeName, loadEcharts, pickVar } from './runtime'
import { fixChartHeader } from '../chartLayout'

export const chartTitleOf = opt => {
  const t = opt && opt.title
  if (typeof t === 'string') return t
  if (Array.isArray(t)) return (t[0] && t[0].text) || ''
  return (t && t.text) || ''
}
const chartRangeOf = opt => {
  const t = opt && opt.title
  if (Array.isArray(t)) return (t[0] && t[0].subtext) || ''
  return (t && t.subtext) || ''
}

/** 能反解成表格的图：类目轴 + 系列，或单系列饼图；反解不了的图不给「数据」按钮 */
const chartDataOf = opt => {
  const axis = Array.isArray(opt && opt.xAxis) ? opt.xAxis[0] : (opt && opt.xAxis)
  const cats = axis && Array.isArray(axis.data) ? axis.data : []
  const series = Array.isArray(opt && opt.series) ? opt.series : []
  if (cats.length && series.length) return { type: 'category', cats, series }
  if (!cats.length && series.length === 1 && series[0].type === 'pie' && Array.isArray(series[0].data)) {
    return { type: 'pie', rows: series[0].data }
  }
  return null
}
const chartCellOf = v => {
  if (v && typeof v === 'object') return v.value === undefined ? '' : String(v.value)
  return v === undefined || v === null ? '' : String(v)
}

/** 在图表容器顶部插一张卡头：标题 / 范围 / 放大·下载·数据。重复渲染时先摘旧的。 */
export const mountChartHead = (el, code, opt) => {
  const old = el.querySelector(':scope > .md-chart-head')
  if (old) old.remove()
  const head = document.createElement('div')
  head.className = 'md-chart-head'
  // 图内已有 title 时卡头不再重复一遍：卡头只做动作条，标题仍由图表自己画
  const hasTitle = !!chartTitleOf(opt)
  if (!hasTitle) {
    const title = document.createElement('span')
    title.className = 'md-chart-title'
    title.textContent = '图表'
    head.appendChild(title)
  }
  const rangeText = chartRangeOf(opt)
  if (!hasTitle && rangeText) {
    const range = document.createElement('span')
    range.className = 'md-chart-range'
    range.textContent = rangeText
    head.appendChild(range)
  }
  const acts = document.createElement('span')
  acts.className = 'md-chart-acts'
  const defs = [['expand', '放大查看', EXPAND_ICON], ['download', '下载 PNG', DOWNLOAD_ICON], ['data', '查看图表数据', TABLE_ICON]]
  for (const [act, title, icon] of defs) {
    const b = document.createElement('button')
    b.type = 'button'
    b.className = 'md-chart-act'
    b.dataset.mdChartAct = act
    // 只留图标：三个动作都是通用语义，文字标签在卡头右侧挤掉了标题；语义交给 title/aria-label
    b.title = title
    b.setAttribute('aria-label', title)
    b.innerHTML = icon
    acts.appendChild(b)
  }
  if (!chartDataOf(opt)) acts.querySelector('[data-md-chart-act="data"]').remove()
  head.appendChild(acts)
  el.insertBefore(head, el.firstChild)
  el._mdOpt = opt
  el._mdCode = code
}

const chartPngOf = async card => {
  const code = card._mdCode || card.querySelector('.md-diagram-src-code code')?.textContent || ''
  const snap = await snapshotEChart(code)
  if (snap) return snap
  const host = card.querySelector('.md-echart-canvas')
  const echarts = getEcharts()
  const inst = host && echarts ? echarts.getInstanceByDom(host) : null
  if (!inst) return ''
  try {
    return inst.getDataURL({ type: 'png', pixelRatio: 2, backgroundColor: pickVar('--app-panel-2', '--app-panel') })
  } catch (e) { return '' }
}

let chartLayer = null
const closeChartLayer = () => {
  if (!chartLayer) return
  chartLayer.mask.remove()
  document.removeEventListener('keydown', chartLayer.onKey)
  chartLayer.releaseBody()
  chartLayer = null
}
const openChartLayer = (titleText, bodyEl) => {
  closeChartLayer()
  const mask = document.createElement('div')
  mask.className = 'md-chart-mask'
  const modal = document.createElement('div')
  modal.className = 'md-chart-modal'
  const head = document.createElement('div')
  head.className = 'md-chart-modal-head'
  const title = document.createElement('span')
  title.className = 'md-chart-modal-title'
  title.textContent = titleText
  const close = document.createElement('button')
  close.type = 'button'
  close.className = 'md-chart-modal-close'
  close.title = '关闭'
  close.textContent = '关闭'
  close.addEventListener('click', closeChartLayer)
  head.append(title, close)
  modal.append(head, bodyEl)
  mask.appendChild(modal)
  mask.addEventListener('click', e => { if (e.target === mask) closeChartLayer() })
  const onKey = e => { if (e.key === 'Escape') closeChartLayer() }
  document.addEventListener('keydown', onKey)
  document.body.appendChild(mask)
  chartLayer = { mask, onKey, releaseBody: lockBodyScroll() }
}

const downloadChart = async card => {
  const url = await chartPngOf(card)
  if (!url) { message.error('这张图暂时导出不了'); return }
  const a = document.createElement('a')
  a.href = url
  a.download = sanitizeFileName((chartTitleOf(card._mdOpt) || '图表') + '.png')
  document.body.appendChild(a)
  a.click()
  a.remove()
}

const zoomChart = async card => {
  const url = await chartPngOf(card)
  if (!url) { message.error('这张图暂时放大不了'); return }
  const img = document.createElement('img')
  img.className = 'md-chart-zoom'
  img.alt = chartTitleOf(card._mdOpt) || '图表'
  img.src = url
  openChartLayer('图表预览', img)
}

const showChartData = card => {
  const data = chartDataOf(card._mdOpt || {})
  if (!data) { message.info('这张图没有可直接展开的类目数据'); return }
  const table = document.createElement('table')
  table.className = 'md-chart-table'
  if (data.type === 'pie') {
    const thead = document.createElement('thead')
    thead.innerHTML = '<tr><th>名称</th><th>数值</th></tr>'
    const tbody = document.createElement('tbody')
    for (const row of data.rows) {
      const tr = document.createElement('tr')
      const a = document.createElement('td'); a.textContent = row && row.name !== undefined ? String(row.name) : ''
      const b = document.createElement('td'); b.textContent = chartCellOf(row)
      tr.append(a, b); tbody.appendChild(tr)
    }
    table.append(thead, tbody)
  } else {
    const thead = document.createElement('thead')
    const hr = document.createElement('tr')
    const th0 = document.createElement('th'); th0.textContent = '类目'; hr.appendChild(th0)
    for (const s of data.series) {
      const th = document.createElement('th'); th.textContent = s.name || '值'; hr.appendChild(th)
    }
    thead.appendChild(hr)
    const tbody = document.createElement('tbody')
    data.cats.forEach((cat, i) => {
      const tr = document.createElement('tr')
      const td0 = document.createElement('td'); td0.textContent = String(cat); tr.appendChild(td0)
      for (const s of data.series) {
        const td = document.createElement('td'); td.textContent = chartCellOf(s.data && s.data[i]); tr.appendChild(td)
      }
      tbody.appendChild(tr)
    })
    table.append(thead, tbody)
  }
  const wrap = document.createElement('div')
  wrap.className = 'md-chart-data'
  wrap.appendChild(table)
  openChartLayer((chartTitleOf(card._mdOpt) || '图表') + ' · 数据', wrap)
}

/** KPI 单卡：标签 / 数值 / 单位 / 脚注，四行结构固定 */
function buildKpiCard(it) {
  const card = document.createElement('div')
  card.className = 'md-kpi-card'
  const label = document.createElement('div')
  label.className = 'md-kpi-label'
  label.textContent = it && it.label !== undefined ? String(it.label) : ''
  const value = document.createElement('div')
  value.className = 'md-kpi-value'
  value.textContent = it && it.value !== undefined ? String(it.value) : '—'
  if (it && it.unit) {
    const unit = document.createElement('span')
    unit.className = 'md-kpi-unit'
    unit.textContent = String(it.unit)
    value.appendChild(unit)
  }
  const foot = document.createElement('div')
  foot.className = 'md-kpi-foot'
  foot.textContent = it && it.foot !== undefined ? String(it.foot) : ''
  card.append(label, value, foot)
  return card
}

/** KPI 备注条：ok / info / 其余一律 warn */
function buildKpiNote(note) {
  const box = document.createElement('div')
  box.className = 'md-kpi-note ' + ((note && note.tone) === 'ok' ? 'ok' : (note && note.tone) === 'info' ? 'info' : 'warn')
  box.textContent = String(typeof note === 'string' ? note : (note.text || ''))
  return box
}

/** 解析失败 / 空项的两种落点：半截 JSON 留 pending，格式错就写 done 钉住 */
function kpiFallback(el, code, e) {
  if (e && chartOptionTruncated(code)) {
    el.dataset.state = 'pending'
    el.textContent = ''
    el.appendChild(chartPendingTip('指标准备中…'))
    return
  }
  el.dataset.done = code
  el.textContent = ''
  el.appendChild(chartPendingTip(e
    ? '指标卡格式不正确：围栏内需要一份 JSON'
    : '指标卡没有可展示的项'))
}

/** KPI 指标卡：只渲染上游真值；格式不对就明说，不猜、不估算 */
export const paintKpi = el => {
  const code = el.querySelector('.md-kpi-src code')?.textContent || ''
  if (!code || el.dataset.done === code) return
  let data
  try {
    data = JSON.parse(code)
  } catch (e) {
    kpiFallback(el, code, e)
    return
  }
  const items = Array.isArray(data) ? data : (Array.isArray(data && data.items) ? data.items : [])
  if (!items.length) { kpiFallback(el, code, null); return }
  el.textContent = ''
  const wrap = document.createElement('div')
  wrap.className = 'md-kpi-wrap'
  if (data && data.title) {
    const title = document.createElement('div')
    title.className = 'md-kpi-title'
    title.textContent = String(data.title)
    wrap.appendChild(title)
  }
  const grid = document.createElement('div')
  grid.className = 'md-kpi-grid'
  for (const it of items.slice(0, 8)) grid.appendChild(buildKpiCard(it))
  wrap.appendChild(grid)
  if (data && data.note) wrap.appendChild(buildKpiNote(data.note))
  el.appendChild(wrap)
  el.dataset.done = code
}

// 图表动作走 document 级委托：与代码预览同一条口径，消费页不必各自接线
if (typeof document !== 'undefined') {
  document.addEventListener('click', e => {
    const target = /** @type {any} */ (e.target)
    const btn = target && target.closest ? target.closest('[data-md-chart-act]') : null
    if (!btn) return
    const card = btn.closest('.md-diagram[data-md-echart]')
    if (!card) return
    e.preventDefault()
    e.stopPropagation()
    const act = btn.dataset.mdChartAct
    if (act === 'download') downloadChart(card)
    else if (act === 'expand') zoomChart(card)
    else if (act === 'data') showChartData(card)
  })
}

/**
 * 把一份 ECharts option 离屏画成 PNG，返回 data URL；画不出来返回 null。
 * <p>给 Markdown 导出用：```echarts 围栏只有本项目的渲染器认得，导出的 .md 交给别的阅读器
 * 就是一份裸 JSON。所以导出前重画一份位图内嵌进去（与图片转 base64 同一口径：文件自包含）。
 * <p>尺寸写死而不读屏上的宿主：一次导出里几张图宽窄要一致，而且会话导出时大部分消息根本不在
 * DOM 里，量到的会是 0 高。背景烘成图表卡片的面板色而不是透明——深色主题下文字是浅色，
 * 透明位图贴进白底阅读器等于隐形。
 * <p>非法/半截 JSON、绘制异常一律 null，由调用方把原围栏留在原位：导出数据不能因为快照失败而丢。
 */
export const snapshotEChart = async code => {
  let opt
  try { opt = JSON.parse(code) } catch (e) { return null }
  if (!opt || typeof opt !== 'object' || Array.isArray(opt) || !opt.series) return null
  let host
  let inst
  try {
    const echarts = await loadEcharts()
    host = document.createElement('div')
    host.style.cssText = `position:fixed;left:-10000px;top:0;width:${EC_SNAPSHOT_W}px;height:${EC_SNAPSHOT_H}px;`
    document.body.appendChild(host)
    ensureCartesianAxes(opt)
    fixChartHeader(opt, EC_SNAPSHOT_H)
    // 动画必须关：setOption 后同步取位图拿到的是第 0 帧——柱子和扇形还从 0 长起来，
    // 导出的图就只剩坐标轴和图例。
    opt.animation = false
    inst = echarts.init(host, getEchartsThemeName(), { renderer: 'canvas', width: EC_SNAPSHOT_W, height: EC_SNAPSHOT_H })
    inst.setOption(opt)
    return inst.getDataURL({
      type: 'png', pixelRatio: 2,
      backgroundColor: pickVar('--app-panel-2', '--app-panel')
    })
  } catch (e) {
    return null
  } finally {
    try { inst?.dispose() } catch (e) { /* 尽力而为 */ }
    host?.remove()
  }
}
