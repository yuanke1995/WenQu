// @ts-check
// 数据看板「执行记录」域（从 DashboardPage.vue 抽出）：筛选态、列表、指标卡、详情抽屉、工具入参折叠。
//
// 抽出理由：这一域只依赖「时间范围」一个外部态，其余自洽；摊在 1800 行 SFC 里时，
// 改一处筛选口径要在模板与其它三个页签之间翻找。
//
// 依赖注入：api / router / message / renderCharts 由调用方传入，避免本模块反向耦合页面装配。

import { ref, computed, nextTick } from 'vue'
// 与页面同一份格式化（避免两处口径漂移）
import { fmtInt, clockLocal } from './dashboardFormat'
import { fmtClock } from '../../utils/format'

/** 看板时间口径：当天只显示时分，跨天给完整日期 */
function fmtTime(t) {
  return clockLocal(t, fmtClock)
}


/**
 * @param {object} deps
 * @param {any} deps.api 后端接口集合
 * @param {any} deps.router vue-router 实例
 * @param {any} deps.route 当前路由（改写 query 时要保留 ?view=dashboard）
 * @param {any} deps.message antd message
 * @param {() => void} deps.renderCharts 重绘图表（本域数据变化后触发）
 * @param {(kind: string, days: number) => void} deps.onDrill 下钻时的页签/范围同步
 */
export function useTraceDomain({ api, router, route, message, renderCharts }) {
  const traceKind = ref('chat')
  const traceDays = ref(7)
  const traceHasCitation = ref(null)
  const traceRating = ref(null)
  const traceKeyword = ref('')
  const drillKeyword = ref('')
  const traceRows = ref([])
  const traceLoading = ref(false)
  const tracePage = ref(1)
  const traceTotal = ref(0)
  const TRACE_SIZE = 20
  const traceOverview = ref(/** @type {any} */ ({ trend: [] }))

  const traceDaysLabel = computed(() => ({
    1: '近 24 小时', 7: '近 7 天', 30: '近 30 天', 90: '近 90 天', 0: '全部'
  }[traceDays.value] || `近 ${traceDays.value} 天`))

  const traceCards = computed(() => {
    const o = traceOverview.value || {}
    return [
      { key: 'total', label: '总执行', value: fmtInt(o.total), unit: '', hint: `对话 ${fmtInt(o.chat)} · 工作流 ${fmtInt(o.workflow)}` },
      { key: 'success', label: '工作流成功率', value: Number(o.successRate ?? 100).toFixed(1), unit: '%', hint: '成功 / 全部运行' },
      { key: 'p95', label: 'P95 耗时', value: o.p95Ms ? (o.p95Ms / 1000).toFixed(1) : '—', unit: o.p95Ms ? 's' : '', hint: '机器实际干活时间' },
      { key: 'nocite', label: '无引用占比', value: Number(o.noCitationRate ?? 0).toFixed(1), unit: '%', hint: `无命中率 ${Number(o.noHitRate ?? 0).toFixed(1)}%` }
    ]
  })

  const traceCols = computed(() => traceKind.value === 'workflow' ? [
    { title: '时间', dataIndex: 'time', key: 'time', width: 150, customRender: ({ text }) => fmtTime(text) },
    { title: '工作流', dataIndex: 'title', key: 'title', ellipsis: true },
    { title: '入参', dataIndex: 'sub', key: 'sub', ellipsis: true },
    { title: '状态', key: 'statusCol', width: 170 },
    { title: '耗时', dataIndex: 'elapsedMs', key: 'elapsedMs', width: 140 },
    { title: '操作', key: 'action', width: 70 }
  ] : [
    { title: '时间', dataIndex: 'time', key: 'time', width: 150, customRender: ({ text }) => fmtTime(text) },
    { title: '智能体', dataIndex: 'agentName', key: 'agentName', width: 110, ellipsis: true, customRender: ({ text }) => text || '全局' },
    { title: '问题', dataIndex: 'title', key: 'title', ellipsis: true },
    { title: '状态', key: 'statusCol', width: 170 },
    { title: '命中', dataIndex: 'hitDocCount', key: 'hitDocCount', width: 70 },
    { title: '耗时', dataIndex: 'elapsedMs', key: 'elapsedMs', width: 140 },
    { title: '操作', key: 'action', width: 70 }
  ])
  const tracePagination = computed(() => ({
    current: tracePage.value, total: traceTotal.value, pageSize: TRACE_SIZE,
    size: 'small', showSizeChanger: false, showTotal: t => `共 ${t} 条`
  }))
  const maxElapsed = computed(() => Math.max(1, ...traceRows.value.map(r => Number(r.elapsedMs) || 0)))
  const durWidth = ms => {
    if (ms == null) return '0%'
    return Math.max(4, Math.round(Number(ms) / maxElapsed.value * 100)) + '%'
  }

  const loadTraces = async (p) => {
    if (typeof p === 'number') tracePage.value = p
    else tracePage.value = 1
    traceLoading.value = true
    try {
      const r = await api.listTraces({
        kind: traceKind.value, page: tracePage.value, size: TRACE_SIZE,
        keyword: traceKeyword.value || undefined,
        hasCitation: traceKind.value === 'chat' ? traceHasCitation.value : undefined,
        rating: traceKind.value === 'chat' ? traceRating.value : undefined,
        days: traceDays.value
      })
      if (r.success) {
        traceRows.value = r.data?.rows || []
        traceTotal.value = r.data?.total || 0
      } else message.error(r.msg || '加载失败')
    } catch (e) { message.error(e.message || '加载失败（Trace 为管理员功能）') }
    finally { traceLoading.value = false }
  }
  const onTraceTableChange = pg => loadTraces(pg.current)
  const onTraceDaysChange = () => { loadTraces(); loadTraceOverview() }

  const loadTraceOverview = async () => {
    try {
      // 「全部」没有固定天数：趋势与指标统一取近 90 天（列表本身仍按 days=0 不限）
      const r = await api.getTraceOverview(traceDays.value || 90)
      if (r.success) {
        traceOverview.value = r.data || { trend: [] }
        await nextTick()
        renderCharts()
      }
    } catch (e) { /* 指标条失败不阻断列表 */ }
  }

  /** 下钻：把看板里点的关键词带进执行记录（筛掉引用/评分，避免沿用上次条件） */
  const drill = (q, rangeDays, setTab) => {
    drillKeyword.value = q
    traceKeyword.value = q
    traceKind.value = 'chat'
    traceHasCitation.value = null
    traceRating.value = null
    traceDays.value = rangeDays || 0
    setTab('trace')
    router.replace({ query: { ...route.query, tab: 'trace', q } })
    loadTraceOverview()
    loadTraces()
  }
  const clearDrill = () => {
    drillKeyword.value = ''
    traceKeyword.value = ''
    router.replace({ query: { ...route.query, tab: 'trace' } })
    loadTraces()
  }
  const showBadTraces = (rangeDays, setTab) => {
    setTab('trace')
    traceKind.value = 'chat'
    traceRating.value = 0
    traceHasCitation.value = null
    traceKeyword.value = ''
    drillKeyword.value = ''
    traceDays.value = rangeDays || 0
    loadTraceOverview()
    loadTraces()
  }

  const detail = useTraceDetail({ api, message })
  return {
    traceKind, traceDays, traceHasCitation, traceRating, traceKeyword, drillKeyword,
    traceRows, traceLoading, tracePage, traceTotal, TRACE_SIZE, traceOverview,
    traceDaysLabel, traceCards, traceCols, tracePagination, durWidth,
    loadTraces, loadTraceOverview, onTraceTableChange, onTraceDaysChange,
    drill, clearDrill, showBadTraces,
    ...detail
  }
}


/** 详情抽屉与工具入参折叠（与筛选态无关，独立成函数以便单测与阅读）。 */
export function useTraceDetail({ api, message }) {
  // ---------------- 详情抽屉 ----------------
  const detailDrawer = ref(false)
  const detailLoading = ref(false)
  const detail = ref(null)
  const detailTitle = computed(() => {
    if (!detail.value) return '执行详情'
    return detail.value.kind === 'workflow' ? `工作流 · ${detail.value.workflowName || ''}` : '对话执行详情'
  })
  const wfTraces = ref([])
  const openTraceDetail = async record => {
    detailDrawer.value = true
    detailLoading.value = true
    detail.value = null
    wfTraces.value = []
    try {
      const r = record.kind === 'workflow' ? await api.getWorkflowTrace(record.id) : await api.getChatTrace(record.id)
      detail.value = r.data || null
      if (detail.value?.kind === 'workflow' && detail.value.run?.nodeTraces) {
        try { wfTraces.value = (JSON.parse(detail.value.run.nodeTraces) || []).map(t => ({ ...t, _open: false })) } catch (e) { wfTraces.value = [] }
      }
    } catch (e) { message.error(e.message || '详情加载失败') }
    finally { detailLoading.value = false }
  }
  const wfStatusLabel = s => ({ running: '运行中', success: '成功', failed: '失败', timeout: '超时', waiting_approval: '待审批' }[s] || s)
  const wfStatusColor = s => ({ running: 'processing', success: 'green', failed: 'red', timeout: 'orange', waiting_approval: 'orange' }[s] || 'default')
  const prettyJson = s => {
    try { return JSON.stringify(JSON.parse(s), null, 2) } catch (e) { return s || '（无）' }
  }

  // 工具调用：一条一行摘要，点开看入参/输出；单个字段超长先折叠（产物正文可达几万字），按需展开。
  // 后端已把落库/下发的超长字段折成 2000 字预览，这里再兜一层：老记录里仍有整份原文。
  const ARG_FIELD_PREVIEW = 400
  const toolStatusLabel = s => ({ start: '进行中', preparing: '生成中', done: '完成', error: '失败', denied: '已拒绝', waiting: '待批准' }[s] || s || '完成')
  const toolStatusColor = s => ({ start: 'processing', preparing: 'processing', done: 'green', error: 'red', denied: 'orange', waiting: 'orange' }[s] || 'default')
  const toolArgFields = t => {
    if (t._fields) return t._fields
    const fields = []
    let obj
    try { obj = JSON.parse(t.args) } catch (e) { obj = undefined }
    if (obj && typeof obj === 'object' && !Array.isArray(obj)) {
      for (const [key, v] of Object.entries(obj)) {
        const text = typeof v === 'string' ? v : JSON.stringify(v, null, 2)
        if (text == null || text === '') continue
        fields.push({ key, text, total: text.length, truncated: text.length > ARG_FIELD_PREVIEW })
      }
    } else {
      const text = String(t.args)
      fields.push({ key: '原始入参', text, total: text.length, truncated: text.length > ARG_FIELD_PREVIEW })
    }
    t._fields = fields
    return fields
  }
  const toolArgOpen = (t, key) => !!(t._argOpen && t._argOpen[key])
  const toggleArg = (t, key) => { t._argOpen = { ...(t._argOpen || {}), [key]: !toolArgOpen(t, key) } }
  const toolArgText = (t, f) => f.truncated && !toolArgOpen(t, f.key)
    ? f.text.slice(0, ARG_FIELD_PREVIEW) + '…（已折叠，点下方展开）'
    : f.text

  return {
    detailDrawer, detailLoading, detail, detailTitle, wfTraces, openTraceDetail,
    wfStatusLabel, wfStatusColor, prettyJson,
    toolStatusLabel, toolStatusColor, toolArgFields, toolArgOpen, toggleArg, toolArgText
  }
}

