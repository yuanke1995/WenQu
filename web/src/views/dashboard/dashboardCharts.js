// @ts-check
// 数据看板的图表渲染（从 DashboardPage.vue 抽出）：趋势 / 命中构成 / 执行量 / 费用 / 按模型。
//
// 抽出理由：这一族只依赖「数据 + 容器元素」，与页签状态、加载逻辑无关；
// 摊在 2000 行 SFC 里时，改一个系列的配色要在模板与状态之间翻找。
//
// 契约：charts 表按 key 缓存实例（同一元素重复 init 会漏掉旧实例的监听），
// 数据为空时直接返回——保留上一次的画面，不清空成空白图。

import * as echarts from 'echarts'
import { axisColors, tooltipStyle, dayLabel, axisInterval, accentColor, cssVar } from './dashboardFormat'

/**
 * @param {object} opts
 * @param {Map<string, any>} opts.charts 实例缓存（由页面持有，卸载时统一 dispose）
 * @param {() => boolean} opts.isDark 当前是否深色主题
 */
export function createChartRenderer({ charts, isDark }) {
  const ctx = { charts, isDark }
  return {
    renderTrend: (el, rows) => renderTrend(ctx, el, rows),
    renderDonut: (el, opts) => renderDonut(ctx, el, opts),
    renderTrace: (el, rows) => renderTrace(ctx, el, rows),
    renderCost: (el, rows) => renderCost(ctx, el, rows),
    renderModelDonut: (el, opts) => renderModelDonut(ctx, el, opts),
    resizeAll: () => resizeAll(ctx),
    disposeAll: () => disposeAll(ctx)
  }
}

/** @param {object} ctx @param {string} key @param {any} el */
function chartOf(ctx, key, el) {
  if (!el) return null
  if (!ctx.charts.has(key)) ctx.charts.set(key, echarts.init(el))
  return ctx.charts.get(key)
}

/** @param {object} ctx @param {any} c */
function style(ctx, c) {
  return tooltipStyle(c, ctx.isDark())
}

/** 问答趋势：问答量 / 有引用 / 无命中 三条线 */
function renderTrend(ctx, el, rows) {
  if (!el || !rows || !rows.length) return
  const chart = chartOf(ctx, 'trend', el)
  if (!chart) return
  const c = axisColors()
  const labels = rows.map(r => dayLabel(r.date))
  chart.setOption({
    animation: false,
    grid: { left: 10, right: 14, top: 16, bottom: 6, containLabel: true },
    tooltip: { trigger: 'axis', ...style(ctx, c) },
    xAxis: {
      type: 'category', boundaryGap: false, data: labels,
      axisLine: { lineStyle: { color: c.border } }, axisTick: { show: false },
      axisLabel: { color: c.text3, fontSize: 10, interval: axisInterval(labels.length) }
    },
    yAxis: {
      type: 'value',
      splitLine: { lineStyle: { color: c.border, type: 'dashed' } },
      axisLabel: { color: c.text3, fontSize: 10 }
    },
    series: [
      { name: '问答量', type: 'line', smooth: true, showSymbol: false, data: rows.map(r => r.total),
        lineStyle: { width: 2, color: accentColor() }, itemStyle: { color: accentColor() },
        areaStyle: { color: 'rgba(46,107,230,.10)' } },
      { name: '有引用', type: 'line', smooth: true, showSymbol: false, data: rows.map(r => r.cited),
        lineStyle: { width: 1.6, color: cssVar('--app-ok') || '#3b8f4e' },
        itemStyle: { color: cssVar('--app-ok') || '#3b8f4e' } },
      { name: '无命中', type: 'line', smooth: true, showSymbol: false, data: rows.map(r => r.noHit),
        lineStyle: { width: 1.6, color: cssVar('--app-warn') || '#c77c14' },
        itemStyle: { color: cssVar('--app-warn') || '#c77c14' } }
    ]
  }, true)
  chart.resize()
}

/** 命中构成环形图（中心是总量与时间范围） */
function renderDonut(ctx, el, { total, noHit, rangeLabel, fmtInt }) {
  if (!el) return
  const chart = chartOf(ctx, 'donut', el)
  if (!chart) return
  const c = axisColors()
  const cited = Math.max(0, Number(total || 0) - Number(noHit || 0))
  const miss = Math.max(0, Number(noHit || 0))
  chart.setOption({
    animation: false,
    tooltip: { ...style(ctx, c), formatter: p => `${p.name}：${p.value} 条（${p.percent}%）` },
    title: {
      text: fmtInt(total || 0), subtext: rangeLabel, left: 'center', top: '35%',
      textStyle: { color: c.text2, fontSize: 20, fontWeight: 500 },
      subtextStyle: { color: c.text3, fontSize: 10 }, itemGap: 2
    },
    series: [{
      type: 'pie', radius: ['62%', '84%'], center: ['50%', '50%'],
      label: { show: false }, labelLine: { show: false },
      itemStyle: { borderColor: c.panel, borderWidth: 2 },
      data: [
        { name: '有引用命中', value: cited, itemStyle: { color: accentColor() } },
        { name: '无命中', value: miss, itemStyle: { color: '#e0a44a' } }
      ]
    }]
  }, true)
  chart.resize()
}

/** 执行量堆叠柱 + 成功率折线（双 Y 轴） */
function renderTrace(ctx, el, rows) {
  if (!el || !rows || !rows.length) return
  const chart = chartOf(ctx, 'trace', el)
  if (!chart) return
  const c = axisColors()
  const labels = rows.map(r => dayLabel(r.date))
  chart.setOption({
    animation: false,
    grid: { left: 10, right: 38, top: 18, bottom: 6, containLabel: true },
    tooltip: { trigger: 'axis', ...style(ctx, c) },
    xAxis: {
      type: 'category', data: labels,
      axisLine: { lineStyle: { color: c.border } }, axisTick: { show: false },
      axisLabel: { color: c.text3, fontSize: 10, interval: axisInterval(labels.length) }
    },
    yAxis: [
      { type: 'value', splitLine: { lineStyle: { color: c.border, type: 'dashed' } },
        axisLabel: { color: c.text3, fontSize: 10 } },
      { type: 'value', min: 90, max: 100, splitLine: { show: false },
        axisLabel: { color: c.text3, fontSize: 10, formatter: '{value}%' } }
    ],
    series: [
      { name: '对话', type: 'bar', stack: 'run', barMaxWidth: 14, data: rows.map(r => r.chat),
        itemStyle: { color: 'rgba(46,107,230,.55)', borderRadius: [2, 2, 0, 0] } },
      { name: '工作流', type: 'bar', stack: 'run', barMaxWidth: 14, data: rows.map(r => r.workflow),
        itemStyle: { color: '#bcd0f7', borderRadius: [2, 2, 0, 0] } },
      { name: '成功率', type: 'line', yAxisIndex: 1, smooth: true, showSymbol: false,
        data: rows.map(r => r.successRate), lineStyle: { width: 1.8, color: cssVar('--app-ok') || '#3b8f4e' },
        itemStyle: { color: cssVar('--app-ok') || '#3b8f4e' } }
    ]
  }, true)
  chart.resize()
}

/** 每日费用折线 */
function renderCost(ctx, el, rows) {
  if (!el || !rows || !rows.length) return
  const chart = chartOf(ctx, 'cost', el)
  if (!chart) return
  const c = axisColors()
  const labels = rows.map(r => dayLabel(r.date))
  chart.setOption({
    animation: false,
    grid: { left: 10, right: 14, top: 16, bottom: 6, containLabel: true },
    tooltip: { trigger: 'axis', ...style(ctx, c), valueFormatter: v => '¥' + (Math.round(Number(v) * 100) / 100) },
    xAxis: {
      type: 'category', boundaryGap: false, data: labels,
      axisLine: { lineStyle: { color: c.border } }, axisTick: { show: false },
      axisLabel: { color: c.text3, fontSize: 10, interval: axisInterval(labels.length, 7) }
    },
    yAxis: {
      type: 'value', splitLine: { lineStyle: { color: c.border, type: 'dashed' } },
      axisLabel: { color: c.text3, fontSize: 10, formatter: v => '¥' + v }
    },
    series: [{
      name: '费用', type: 'line', smooth: true, showSymbol: false, data: rows.map(r => r.cost),
      lineStyle: { width: 2, color: accentColor() }, itemStyle: { color: accentColor() },
      areaStyle: { color: 'rgba(46,107,230,.10)' }
    }]
  }, true)
  chart.resize()
}

/** 按模型环形图（全部未登记单价时退化为 token 占比并标注） */
function renderModelDonut(ctx, el, { rows, usesCost, totalCost, totalTokens, rangeLabel, fmtCost, fmtTokensCompact, colorOf }) {
  if (!el || !rows || !rows.length) return
  const chart = chartOf(ctx, 'model', el)
  if (!chart) return
  const c = axisColors()
  chart.setOption({
    animation: false,
    tooltip: { ...style(ctx, c), formatter: p => `${p.name}：${p.percent}%` },
    title: {
      text: usesCost ? fmtCost(totalCost) : fmtTokensCompact(totalTokens),
      subtext: usesCost ? rangeLabel : 'tokens',
      left: 'center', top: '35%',
      textStyle: { color: c.text2, fontSize: 17, fontWeight: 500 },
      subtextStyle: { color: c.text3, fontSize: 10 }, itemGap: 2
    },
    series: [{
      type: 'pie', radius: ['60%', '82%'], center: ['50%', '50%'],
      label: { show: false }, labelLine: { show: false },
      itemStyle: { borderColor: c.panel, borderWidth: 2 },
      data: rows.map((m, i) => ({
        name: m.label || m.model,
        value: usesCost ? (Number(m.cost) || 0) : (Number(m.tokens) || 0),
        itemStyle: { color: colorOf(i) }
      }))
    }]
  }, true)
  chart.resize()
}

/** 窗口尺寸变化：全部实例重算（实例被 dispose 后为 undefined，判空跳过） */
function resizeAll(ctx) {
  for (const c of ctx.charts.values()) if (c) c.resize()
}

function disposeAll(ctx) {
  for (const c of ctx.charts.values()) if (c) c.dispose()
  ctx.charts.clear()
}
