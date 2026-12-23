// @ts-check
// 智能体评测「详情与运行」域（从 AgentEvalPage.vue 抽出）：详情加载与轮询、运行启动/取消、
// 历史列表、结果行富化。
//
// 抽出理由：只关心「这位智能体的评测长什么样、怎么跑一次」；
// 与总览统计、套件用例维护、趋势图无关。
// 内部按职责再拆三个小工厂：createLoader（拉数据）、createRunOps（起停运行）、
// createResults（结果行富化与派生），每个都在 150 行以内。

import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import {
  agentEvalGate, agentEvalSuite, agentEvalRuns, agentEvalRun, agentEvalStartRun, agentEvalCancelRun
} from '../../api'
import { loadModelIndex, modelRefInfo } from '../../utils/modelRef'
import { openTaskStream } from '../../api/taskEvents.js'
import { idsOf, srcIds, srcTitles, pct } from './agentEvalFormat'

const RUNS_PAGE_SIZE = 20

/** 套件响应落地：套件对象 + 门槛表单两处一起更新 */
function applySuite(suiteInfo, suiteForm, data) {
  suiteInfo.value = data
  if (data?.suite) {
    suiteForm.value.thresholdRate = data.suite.thresholdRate ?? 80
    suiteForm.value.passScore = data.suite.passScore ?? 60
  }
}

/**
 * 拉详情：门禁 + 套件 + 运行历史（并行），随后挑一条运行作为「本次结果」。
 * @param {object} deps
 */
function createLoader({ currentAgentId, gate, suiteInfo, suiteForm, runsRows, runsTotal, runsPage, loadingDetail, detail, agentRow, summary, viewRun, scheduleDetailPoll }) {
  async function loadRuns() {
    if (!currentAgentId.value) return
    try {
      const r = await agentEvalRuns(currentAgentId.value, runsPage.value, RUNS_PAGE_SIZE)
      if (r.success) { runsRows.value = r.data?.rows || []; runsTotal.value = r.data?.total || 0 }
    } catch (e) { /* 静默 */ }
  }

  /** 本次结果优先在跑的运行，否则最近一次成功运行 */
  function pickRunToShow() {
    const runningId = gate.value?.runningRun?.id
    const targetId = runningId || runsRows.value.find(r => r.status === 'succeeded')?.id
    return { runningId, targetId }
  }

  async function loadDetail() {
    if (!currentAgentId.value) return
    loadingDetail.value = detail.value == null
    const id = currentAgentId.value
    try {
      const [g, suiteR, runsR] = await Promise.all([
        agentEvalGate(id), agentEvalSuite(id), agentEvalRuns(id, runsPage.value, RUNS_PAGE_SIZE), loadModelIndex()
      ])
      if (g.success) gate.value = g.data
      if (suiteR.success) applySuite(suiteInfo, suiteForm, suiteR.data)
      if (runsR.success) {
        runsRows.value = runsR.data?.rows || []
        runsTotal.value = runsR.data?.total || 0
      }
      const { runningId, targetId } = pickRunToShow()
      if (targetId) await viewRun(targetId, true)
      else detail.value = null
      if (runningId) scheduleDetailPoll(runningId)
      // 补一次 agentRow（可能从深链直接进来，总览还没加载）
      if (!agentRow.value && summary.value.agents?.length) {
        agentRow.value = summary.value.agents.find(a => a.agentId === id) || null
      }
    } catch (e) { message.error(e.message || '加载评测详情失败') }
    finally { loadingDetail.value = false }
  }

  return { loadRuns, loadDetail }
}

/** 起停运行：确认弹窗、启动、取消、轮询 */
function createRunOps({ currentAgentId, agentRow, detail, gate, runsRows, starting, innerTab, runTarget, runConfirmOpen, openAgent, loadDetail, loadSummary, scheduleDetailPoll }) {
  function confirmRunOf(row) {
    const target = row || agentRow.value
    if (!target) return
    if (target.gate?.gate === 'none' || !target.caseCount) {
      message.warning('没有可运行的用例——先建立评测集，采样后展开核对并采纳')
      openAgent(target.agentId, 'suite')
      return
    }
    runTarget.value = target
    runConfirmOpen.value = true
  }

  const hasJudge = computed(() => !!detail.value?.run?.judgeModel || !!gate.value?.judgeConfigured)
  const runMinutes = computed(() => Math.max(1, Math.ceil((runTarget.value?.caseCount || 0) * 3.4 / 60)))

  async function doStartRun() {
    if (!currentAgentId.value && runTarget.value) openAgent(runTarget.value.agentId)
    starting.value = true
    try {
      const r = await agentEvalStartRun(currentAgentId.value, { trigger: 'manual' })
      if (r.success) {
        message.success('回归已启动')
        runConfirmOpen.value = false
        innerTab.value = 'results'
        await loadDetail()
        if (r.data?.id) scheduleDetailPoll(r.data.id)
      } else { message.error(r.msg || '启动失败'); runConfirmOpen.value = false }
    } catch (e) { message.error(e.message || '启动失败'); runConfirmOpen.value = false }
    finally { starting.value = false }
  }

  async function doCancelRun(runId) {
    try {
      const r = await agentEvalCancelRun(runId)
      if (r.success) { message.success('已请求取消，等在跑的那条结束后收口'); loadDetail(); loadSummary() }
      else message.error(r.msg || '取消失败')
    } catch (e) { message.error(e.message || '取消失败') }
  }
  const cancelRunOf = row => doCancelRun(row.gate?.runningRun?.id)

  const succeededRuns = computed(() => runsRows.value.filter(r => r.status === 'succeeded'))

  return { confirmRunOf, hasJudge, runMinutes, doStartRun, doCancelRun, cancelRunOf, succeededRuns }
}

/** 结果行富化与维度派生 */
function createResults({ detail, suiteInfo, failOnly }) {
  const failCount = computed(() => (detail.value?.results || []).filter(r => r.passed !== 1).length)
  const resultRows = computed(() => {
    const rows = detail.value?.results || []
    return failOnly.value ? rows.filter(r => r.passed !== 1) : rows
  })
  const judgeShort = computed(() => {
    const refStr = detail.value?.run?.judgeModel || ''
    const m = modelRefInfo(refStr)?.displayName || String(refStr).split('/').pop() || refStr
    return m.length > 18 ? m.slice(0, 18) + '…' : m
  })

  /** 结果行预计算：期望/命中条数、耗时、期望引用对照（展开卡直接读） */
  function enrichResults() {
    const cases = new Map((suiteInfo.value?.cases || []).map(c => [c.id, c]))
    for (const r of (detail.value?.results || [])) {
      const c = cases.get(r.caseId)
      const expKb = idsOf(c?.expectedKnowledgeIds)
      const expDoc = idsOf(c?.expectedDocIds)
      r._expected = expKb.length + expDoc.length
      r._hit = r.recall == null ? 0 : Math.round(r.recall * r._expected)
      r._secs = r.latencyMs != null ? (Math.round(r.latencyMs / 100) / 10) + 's' : '—'
      r._expectedRefs = [...expKb.map(id => ({ id, kind: 'kb' })), ...expDoc.map(id => ({ id, kind: 'doc' }))]
      r._hitIds = srcIds(r.sources, 'knowledgeId').concat(srcIds(r.sources, 'docId'))
      r._actualRefs = srcTitles(r.sources)
    }
  }

  const refTitle = id => detail.value?.refTitles?.[id] || suiteInfo.value?.refTitles?.[id] || id
  const dimAvg = key => {
    const vals = (detail.value?.results || []).map(r => r[key]).filter(v => v != null)
    return vals.length ? vals.reduce((a, b) => a + b, 0) / vals.length : null
  }

  return { failCount, resultRows, judgeShort, enrichResults, refTitle, dimAvg, avgOf: dimAvg }
}

/**
 * @param {object} deps
 * @param {any} deps.router vue-router
 * @param {any} deps.route vue-router 当前路由
 * @param {any} deps.summary 总览数据 ref（补 agentRow 用）
 * @param {() => Promise<void>} deps.loadSummary 结束后回刷总览
 */
export function useAgentEvalDetail({ router, route, summary, loadSummary }) {
  const currentAgentId = ref('')
  const agentRow = ref(/** @type {any} */ (null))
  const gate = ref(/** @type {any} */ (null))
  const detail = ref(/** @type {any} */ (null))
  const suiteInfo = ref(/** @type {any} */ (null))
  const runsRows = ref([])
  const runsTotal = ref(0)
  const runsPage = ref(1)
  const runsSize = ref(RUNS_PAGE_SIZE)
  const loadingDetail = ref(false)
  const starting = ref(false)
  const innerTab = ref('results')
  const failOnly = ref(false)
  const suiteForm = ref({ thresholdRate: 80, passScore: 60 })
  const runConfirmOpen = ref(false)
  const runTarget = ref(/** @type {any} */ (null))
  const compareOpen = ref(false)
  /** @type {{ close: () => void } | null} */
  let detailStream = null
  let detailStreamRunId = ''
  let detailFinishHandled = ''

  const clearQueryAgent = () => {
    const q = { ...route.query }
    delete q.agent
    router.replace({ query: q })
  }

  // 结果行富化要先建：轮询与 viewRun 都要用它刷 _hit/_secs 这些展开卡字段
  const results = createResults({ detail, suiteInfo, failOnly })
  const { enrichResults } = results

  function closeDetailStream () {
    if (detailStream) {
      detailStream.close()
      detailStream = null
    }
    detailStreamRunId = ''
  }

  async function refreshRunDetail (runId) {
    try {
      const r = await agentEvalRun(runId)
      if (!r.success || detailStreamRunId !== runId) return
      detail.value = r.data
      enrichResults()
      if (!r.data?.running && detailFinishHandled !== runId) {
        detailFinishHandled = runId
        closeDetailStream()
        loadRuns()
        agentEvalSuite(currentAgentId.value).then(x => { if (x.success) suiteInfo.value = x.data }).catch(() => {})
        // 门禁态一并回刷：页头/门禁卡的「运行中」要落回达标/低于门槛
        agentEvalGate(currentAgentId.value).then(x => { if (x.success) gate.value = x.data }).catch(() => {})
        loadSummary()
        message.success('评测运行已结束：通过率 ' + pct(r.data?.run?.passRate))
      }
    } catch (e) { /* 连接抖动等下一次事件或 ready 对账 */ }
  }

  /** 订阅运行状态流：逐题进度与终态由服务端推送；结束那一刻补拉历史/套件/门禁/总览 */
  function scheduleDetailPoll(runId) {
    if (!runId || detailFinishHandled === runId) return
    if (detailStream && detailStreamRunId === runId) return
    closeDetailStream()
    detailStreamRunId = runId
    detailStream = openTaskStream(`/agent-eval/runs/${encodeURIComponent(runId)}/stream`, {
      onEvent: async ev => {
        if (detailStreamRunId !== runId) return
        if (ev.type === 'ready') {
          await refreshRunDetail(runId)
        } else if (ev.type === 'agent_eval_run') {
          const p = ev.payload || {}
          if (p.runId && p.runId !== runId) return
          await refreshRunDetail(runId)
        }
      }
    })
  }

  const loader = createLoader({
    currentAgentId, gate, suiteInfo, suiteForm, runsRows, runsTotal, runsPage, loadingDetail, detail,
    agentRow, summary, viewRun, scheduleDetailPoll
  })
  const { loadRuns, loadDetail } = loader

  async function viewRun(runId, silent) {
    try {
      const r = await agentEvalRun(runId)
      if (r.success) {
        detail.value = r.data
        enrichResults()
        if (!silent) {
          // 历史运行页点「查看结果」：切到本次结果页签，否则数据换了用户却看不见。
          innerTab.value = 'results'
          failOnly.value = false
        }
        if (r.data?.running) scheduleDetailPoll(runId)
      } else if (!silent) message.error(r.msg || '加载运行详情失败')
    } catch (e) { if (!silent) message.error(e.message || '加载运行详情失败') }
  }

  function openAgent(id, tab) {
    currentAgentId.value = id
    innerTab.value = tab === 'suite' ? 'suite' : 'results'
    router.replace({ query: { ...route.query, agent: id } })
    agentRow.value = (summary.value.agents || []).find(a => a.agentId === id) || null
    loadDetail()
  }

  function closeAgent() {
    currentAgentId.value = ''
    detail.value = null
    suiteInfo.value = null
    gate.value = null
    clearQueryAgent()
    loadSummary()
  }

  function switchTab(t) {
    innerTab.value = t
    if (t === 'history') loadRuns()
  }

  const runOps = createRunOps({
    currentAgentId, agentRow, detail, gate, runsRows, starting, innerTab, runTarget,
    runConfirmOpen, openAgent, loadDetail, loadSummary, scheduleDetailPoll
  })

  function focusFirstRunningOrFirst() {
    const running = (summary.value.agents || []).find(a => a.gate?.gate === 'running')
    const first = running || (summary.value.agents || [])[0]
    if (first) openAgent(first.agentId, 'history')
  }

  const stopPoll = () => closeDetailStream()

  return {
    currentAgentId, agentRow, gate, detail, suiteInfo, runsRows, runsTotal, runsPage, runsSize,
    loadingDetail, starting, innerTab, failOnly, suiteForm, runConfirmOpen, runTarget, compareOpen,
    openAgent, closeAgent, loadDetail, viewRun, scheduleDetailPoll, switchTab, loadRuns,
    confirmRunOf: runOps.confirmRunOf, hasJudge: runOps.hasJudge, runMinutes: runOps.runMinutes,
    doStartRun: runOps.doStartRun, doCancelRun: runOps.doCancelRun, cancelRunOf: runOps.cancelRunOf,
    succeededRuns: runOps.succeededRuns,
    failCount: results.failCount, resultRows: results.resultRows, judgeShort: results.judgeShort,
    enrichResults: results.enrichResults, refTitle: results.refTitle, dimAvg: results.dimAvg, avgOf: results.avgOf,
    focusFirstRunningOrFirst, stopPoll
  }
}
