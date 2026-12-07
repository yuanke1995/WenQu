// @ts-check
// 智能体评测「通过率趋势」域（从 AgentEvalPage.vue 抽出）：ECharts 折线图的生命周期
// （init / resize / dispose）与总览迷你 sparkline 的坐标计算。
//
// 抽出理由：约 130 行、全是图表绘制细节；与评测业务状态无关，页面只需要一个容器 ref
// 和「数据变了重绘」的 watch。

import { computed, nextTick, ref, watch } from 'vue'
import * as echarts from 'echarts'
import { themeState } from '../../utils/theme'
import { shortTime, pct, num1 } from './agentEvalFormat'

const cssVar = name => getComputedStyle(document.documentElement).getPropertyValue(name).trim()
const withAlpha = (hex, a) => {
  const h = (hex || '#2e6be6').replace('#', '')
  const n = h.length === 3 ? h.split('').map(c => c + c).join('') : h
  const r = parseInt(n.slice(0, 2), 16), g = parseInt(n.slice(2, 4), 16), b = parseInt(n.slice(4, 6), 16)
  return `rgba(${r},${g},${b},${a})`
}

/**
 * @param {object} deps
 * @param {any} deps.succeededRuns 成功运行列表 computed
 * @param {any} deps.detail 当前运行详情 ref
 * @param {any} deps.suiteInfo 套件数据 ref（取门槛线）
 * @param {any} deps.s 总览数据 ref（取近 6 周趋势）
 */
export function useAgentEvalTrend({ succeededRuns, detail, suiteInfo, s }) {
  /** 最近 6 次成功运行，按时间正序（左旧右新） */
  const trendRuns = computed(() => succeededRuns.value.slice(0, 6).reverse())
  const trendEl = ref(/** @type {any} */ (null))
  let trendChart = null, trendRo = null

  const renderTrend = () => {
    const runs = trendRuns.value
    if (!trendEl.value || runs.length < 2) return
    if (!trendChart) trendChart = echarts.init(trendEl.value)
    if (typeof ResizeObserver !== 'undefined' && !trendRo) {
      trendRo = new ResizeObserver(() => trendChart?.resize())
      trendRo.observe(trendEl.value)
    }
    const dark = themeState.value === 'dark'
    const accent = cssVar('--app-accent') || '#2e6be6'
    const ok = cssVar('--app-ok') || '#3b8f4e'
    const danger = cssVar('--app-danger') || '#d4552e'
    const border = cssVar('--app-border') || '#e6e9ed'
    const text = cssVar('--app-text') || '#1f2329'
    const text3 = cssVar('--app-text3') || '#98a0aa'
    const panel = cssVar('--app-panel') || '#ffffff'
    const threshold = Number(suiteInfo.value?.suite?.thresholdRate ?? 80)

    const rates = runs.map(r => Math.min(100, Math.max(0, r.passRate ?? 0)))
    // y 域同时容纳门槛线与数据：既能看出涨跌，又能看出离门槛还差多少；
    // 边界吸附 10 的倍数，刻度落在整十数上（0/50/85 这种不均匀刻度看着很别扭）
    const lo = Math.min(threshold, ...rates)
    const hi = Math.max(threshold, ...rates)
    let yMin = Math.max(0, Math.floor((lo - 5) / 10) * 10)
    let yMax = Math.min(100, Math.ceil((hi + 5) / 10) * 10)
    if (yMax - yMin < 20) {
      yMax = Math.min(100, yMin + 20)
      yMin = Math.max(0, yMax - 20)
    }

    const tips = runs.map(r => ({
      head: `v${r.agentVersion ?? '?'} · ${shortTime(r.finishedAt)}`,
      rate: pct(r.passRate),
      score: num1(r.avgScore),
      passed: r.passed != null && r.total != null ? `${r.passed}/${r.total}` : '—',
      ok: (r.passRate ?? 0) >= threshold
    }))

    trendChart.setOption({
      animationDuration: 420,
      grid: { left: 4, right: 14, top: 22, bottom: 6, containLabel: true },
      tooltip: {
        trigger: 'axis',
        backgroundColor: dark ? '#262b33' : '#ffffff',
        borderColor: border,
        padding: [8, 10],
        textStyle: { color: text, fontSize: 12 },
        axisPointer: { type: 'line', lineStyle: { color: border } },
        formatter: ps => {
          const d = tips[ps[0].dataIndex]
          const c = d.ok ? ok : danger
          return `<div style="font-weight:600;margin-bottom:3px">${d.head}</div>`
            + `<div style="line-height:1.7">通过率 <b style="color:${c}">${d.rate}</b>`
            + `<span style="color:${text3}"> · 门槛 ${pct(threshold)}</span></div>`
            + `<div style="color:${text3};line-height:1.7">综合分 ${d.score} · 通过 ${d.passed} 条</div>`
        }
      },
      xAxis: {
        type: 'category', boundaryGap: true,
        data: runs.map(r => `v${r.agentVersion ?? '?'} · ${shortTime(r.finishedAt).slice(0, 5)}`),
        axisLine: { lineStyle: { color: border } },
        axisTick: { show: false },
        axisLabel: { color: text3, fontSize: 11, interval: 0, margin: 8 }
      },
      yAxis: {
        type: 'value', min: yMin, max: yMax, splitNumber: 3,
        splitLine: { lineStyle: { color: border, type: 'dashed' } },
        axisLabel: { color: text3, fontSize: 11, formatter: v => v + '%' }
      },
      series: [{
        type: 'line', smooth: 0.35, showSymbol: true, symbol: 'circle', symbolSize: 8,
        lineStyle: { width: 2, color: accent },
        itemStyle: { borderWidth: 2, borderColor: panel },
        // 点为 0% 时贴底，放开裁剪让圆点完整可见
        clip: false,
        areaStyle: {
          color: {
            type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
            colorStops: [{ offset: 0, color: withAlpha(accent, 0.2) }, { offset: 1, color: withAlpha(accent, 0) }]
          }
        },
        label: {
          show: true, position: 'top', distance: 7, color: text3, fontSize: 11,
          formatter: p => pct(p.value)
        },
        data: rates.map((v, i) => ({
          value: v,
          itemStyle: { color: (runs[i].passRate ?? 0) >= threshold ? ok : danger }
        })),
        markLine: {
          silent: true, symbol: 'none',
          lineStyle: { color: accent, type: 'dashed', width: 1, opacity: 0.5 },
          label: { color: text3, fontSize: 10, formatter: `门槛 ${pct(threshold)}`, position: 'insideEndTop' },
          data: [{ yAxis: threshold }]
        }
      }]
    }, true)
  }

  // 数据/门槛/主题/详情变化后重绘；等待 v-if 的容器挂载完成再 init
  // （detail 单独在 watch 里：首次进入详情时 runsRows 先到、容器后随 detail 挂载）
  watch([trendRuns, detail, themeState, () => suiteInfo.value?.suite?.thresholdRate], async () => {
    await nextTick()
    renderTrend()
  })
  // 详情关闭后容器被移除：旧实例绑定在已卸载的节点上，必须销毁，重新打开时再 init
  watch(trendEl, el => {
    if (!el) {
      trendRo?.disconnect(); trendRo = null
      trendChart?.dispose(); trendChart = null
    }
  })

  const sparkLine = computed(() => {
    const pts = s.value.trend || []
    const vals = pts.map(p => p.value)
    return pts.map((p, i) => {
      const x = pts.length === 1 ? 200 : Math.round(400 * i / (pts.length - 1))
      const v = vals[i] == null ? (vals.filter(x2 => x2 != null).slice(-1)[0] ?? 0) : vals[i]
      const y = Math.round(40 - (Math.min(100, Math.max(0, v)) / 100) * 36)
      return `${x},${y}`
    }).join(' ')
  })
  const sparkArea = computed(() => sparkLine.value ? sparkLine.value + ' 400,42 0,42' : '')

  function disposeTrend() {
    trendRo?.disconnect(); trendRo = null
    trendChart?.dispose(); trendChart = null
  }

  return { trendRuns, trendEl, renderTrend, sparkLine, sparkArea, disposeTrend }
}
