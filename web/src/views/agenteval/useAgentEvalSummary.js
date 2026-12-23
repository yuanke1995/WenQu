// @ts-check
// 智能体评测「总览」域（从 AgentEvalPage.vue 抽出）：总览数据、轮询、搜索与派生统计。
//
// 抽出理由：约 90 行，只关心「全站评测现状怎么样」；与详情页、套件维护、图表无关。

import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import { agentEvalSummary } from '../../api'
import { openTaskStream } from '../../api/taskEvents.js'

export function useAgentEvalSummary() {
  const s = ref(/** @type {any} */ ({}))
  const loadingSummary = ref(false)
  const kw = ref('')
  const helpOpen = ref(false)
  const createSuiteOpen = ref(false)
  /** @type {{ close: () => void } | null} */
  let summaryStream = null
  let streamWasRunning = false

  const anyRunning = () => (s.value.agents || []).some(a => a.gate?.gate === 'running')

  const loadSummary = async (silent = false) => {
    if (!silent) loadingSummary.value = s.value.agents == null
    try {
      const r = await agentEvalSummary()
      if (r.success) {
        const wasRunning = anyRunning()
        s.value = r.data || {}
        if (wasRunning && !anyRunning()) message.success('评测运行已结束')
      }
    } catch (e) { /* 静默：总览拉不到保持现状 */ }
    finally { if (!silent) loadingSummary.value = false }
    syncSummaryStream()
  }

  /** 有智能体在跑才订阅总览终态流；全空闲即关闭，不再定时轮询 */
  async function refreshSummaryFromStream () {
    let r
    try { r = await agentEvalSummary() } catch (e) { return }
    if (!r.success) return
    s.value = r.data || {}
    if (anyRunning()) return
    closeSummaryStream()
    if (streamWasRunning) message.success('评测运行已结束')
    streamWasRunning = false
  }

  function syncSummaryStream() {
    if (!anyRunning()) {
      closeSummaryStream()
      streamWasRunning = false
      return
    }
    if (summaryStream) return
    streamWasRunning = true
    summaryStream = openTaskStream('/agent-eval/summary/stream', {
      onEvent: ev => {
        if (ev.type === 'ready' || ev.type === 'agent_eval_summary') refreshSummaryFromStream()
      }
    })
  }

  function closeSummaryStream () {
    if (summaryStream) {
      summaryStream.close()
      summaryStream = null
    }
  }

  const filteredRows = computed(() => {
    const rows = s.value.agents || []
    const k = kw.value.trim().toLowerCase()
    return k ? rows.filter(r => String(r.agentName || '').toLowerCase().includes(k)) : rows
  })
  const unevaluatedAgents = computed(() => (s.value.agents || []).filter(a => a.gate?.gate === 'none'))
  const belowNames = computed(() => {
    const names = (s.value.agents || []).filter(a => a.gate?.gate === 'below').map(a => a.agentName)
    return names.length ? names.slice(0, 2).join('、') + (names.length > 2 ? ' 等' : '') : ''
  })

  const stopPoll = () => closeSummaryStream()

  return {
    s, loadingSummary, kw, helpOpen, createSuiteOpen,
    loadSummary, scheduleSummaryPoll: syncSummaryStream, stopPoll,
    filteredRows, unevaluatedAgents, belowNames
  }
}
