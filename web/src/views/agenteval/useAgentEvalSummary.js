// @ts-check
// 智能体评测「总览」域（从 AgentEvalPage.vue 抽出）：总览数据、轮询、搜索与派生统计。
//
// 抽出理由：约 90 行，只关心「全站评测现状怎么样」；与详情页、套件维护、图表无关。

import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import { agentEvalSummary } from '../../api'

export function useAgentEvalSummary() {
  const s = ref(/** @type {any} */ ({}))
  const loadingSummary = ref(false)
  const kw = ref('')
  const helpOpen = ref(false)
  const createSuiteOpen = ref(false)
  let summaryTimer = null

  const loadSummary = async () => {
    loadingSummary.value = s.value.agents == null
    try {
      const r = await agentEvalSummary()
      if (r.success) s.value = r.data || {}
    } catch (e) { /* 静默：总览拉不到保持现状 */ }
    finally { loadingSummary.value = false }
    scheduleSummaryPoll()
  }

  /** 任何智能体在跑就 3s 轮询总览（运行中行显示进度），全空闲即停 */
  function scheduleSummaryPoll() {
    const running = (s.value.agents || []).some(a => a.gate?.gate === 'running')
    if (running && !summaryTimer) {
      summaryTimer = setInterval(async () => {
        try {
          const r = await agentEvalSummary()
          if (r.success) {
            s.value = r.data || {}
            if (!(s.value.agents || []).some(a => a.gate?.gate === 'running') && summaryTimer) {
              clearInterval(summaryTimer); summaryTimer = null
              message.success('评测运行已结束')
            }
          }
        } catch (e) { /* 单次失败下次再试 */ }
      }, 3000)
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

  const stopPoll = () => { if (summaryTimer) { clearInterval(summaryTimer); summaryTimer = null } }

  return {
    s, loadingSummary, kw, helpOpen, createSuiteOpen,
    loadSummary, scheduleSummaryPoll, stopPoll,
    filteredRows, unevaluatedAgents, belowNames
  }
}
