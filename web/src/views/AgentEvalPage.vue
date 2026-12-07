<template>
  <div class="app-page ae-page">
    <AgentEvalOverview v-if="!currentAgentId" />
    <AgentEvalDetail v-else />
    <AgentEvalModals />
  </div>
</template>

<script setup>
// @ts-check
// 智能体评测页（装配层）：总览 / 详情 / 弹窗三个子视图 + 四个域
// （summary 总览轮询、detail 详情与运行、suite 套件用例、trend 趋势图）。
// 本文件只负责把它们接起来并通过 aePageCtx 下发；任何展示细节都在子视图里。

import { onMounted, onUnmounted, provide } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AgentEvalOverview from './agenteval/AgentEvalOverview.vue'
import AgentEvalDetail from './agenteval/AgentEvalDetail.vue'
import AgentEvalModals from './agenteval/AgentEvalModals.vue'
import { useAgentEvalSummary } from './agenteval/useAgentEvalSummary'
import { useAgentEvalDetail } from './agenteval/useAgentEvalDetail'
import { useAgentEvalSuite } from './agenteval/useAgentEvalSuite'
import { useAgentEvalTrend } from './agenteval/useAgentEvalTrend'
import {
  pct, num0, num1, signed, secs, tokens, shortTime, dimClass, scoreTone,
  rateClass, barClass, runProgress, runProgressText, runGate, runStatusText,
  triggerText, sourceText, gateText, gateClass, gateCardClass, gateCardText,
  idsOf, expectedCount, caseModeText
} from './agenteval/agentEvalFormat'

const route = useRoute()
const router = useRouter()

const summary = useAgentEvalSummary()
const { s, loadSummary, stopPoll: stopSummaryPoll } = summary

const det = useAgentEvalDetail({ router, route, summary: s, loadSummary })
const {
  currentAgentId, agentRow, gate, detail, suiteInfo, runsRows, runsTotal, runsPage, runsSize,
  loadingDetail, starting, innerTab, failOnly, suiteForm, runConfirmOpen, runTarget, compareOpen,
  openAgent, closeAgent, loadDetail, viewRun, switchTab, loadRuns, confirmRunOf,
  hasJudge, runMinutes, doStartRun, doCancelRun, cancelRunOf,
  succeededRuns, failCount, resultRows, judgeShort, refTitle, dimAvg, avgOf,
  focusFirstRunningOrFirst, stopPoll: stopDetailPoll
} = det

const suite = useAgentEvalSuite({ currentAgentId, suiteInfo, suiteForm, loadSummary })
const {
  sampleCount, sampleOnlyBad, sampling, caseEditorOpen, caseSaving, caseForm,
  doCreateSuite, saveSuiteSettings, doSample, openCaseEditor, saveCase,
  toggleCase, adoptCase, removeCase,
  pendingCount, originAnswer, expectedIds,
  originPrefix, prefixOf, prefixEdited, trimPrefix, resetPrefixTrim, savePrefixTrim, prefixCaseCount
} = suite

const trend = useAgentEvalTrend({ succeededRuns, detail, suiteInfo, s })
const { trendRuns, trendEl, sparkLine, sparkArea, disposeTrend } = trend

// 子视图里的开关都由这里收口，避免子组件直接给注入的 ref 赋值
const openCreateSuite = () => { summary.createSuiteOpen.value = true }
const toggleHelp = () => { summary.helpOpen.value = !summary.helpOpen.value }
const openCompare = () => { compareOpen.value = true }
const toggleFailOnly = () => { failOnly.value = !failOnly.value }

const pageCtx = {
  // 总览
  s, kw: summary.kw, loadingSummary: summary.loadingSummary, helpOpen: summary.helpOpen,
  createSuiteOpen: summary.createSuiteOpen, filteredRows: summary.filteredRows,
  unevaluatedAgents: summary.unevaluatedAgents, belowNames: summary.belowNames,
  loadSummary, openCreateSuite, toggleHelp,
  // 详情与运行
  currentAgentId, agentRow, gate, detail, suiteInfo, runsRows, runsTotal, runsPage, runsSize,
  loadingDetail, starting, innerTab, failOnly, suiteForm, runConfirmOpen, runTarget, compareOpen,
  openAgent, closeAgent, loadDetail, viewRun, switchTab, loadRuns, confirmRunOf,
  hasJudge, runMinutes, doStartRun, doCancelRun, cancelRunOf, openCompare, toggleFailOnly,
  succeededRuns, failCount, resultRows, judgeShort, refTitle, dimAvg, avgOf,
  focusFirstRunningOrFirst,
  // 套件与用例
  sampleCount, sampleOnlyBad, sampling, caseEditorOpen, caseSaving, caseForm,
  doCreateSuite, saveSuiteSettings, doSample, openCaseEditor, saveCase,
  toggleCase, adoptCase, removeCase,
  pendingCount, originAnswer, expectedIds,
  originPrefix, prefixOf, prefixEdited, trimPrefix, resetPrefixTrim, savePrefixTrim, prefixCaseCount,
  // 趋势
  trendRuns, trendEl, sparkLine, sparkArea,
  // 纯函数
  pct, num0, num1, signed, secs, tokens, shortTime, dimClass, scoreTone,
  rateClass, barClass, runProgress, runProgressText, runGate, runStatusText,
  triggerText, sourceText, gateText, gateClass, gateCardClass, gateCardText,
  idsOf, expectedCount, caseModeText
}
provide('aePageCtx', pageCtx)

onMounted(async () => {
  await loadSummary()
  const qid = route.query.agent ? String(route.query.agent) : ''
  if (qid) openAgent(qid)
})
onUnmounted(() => {
  stopSummaryPoll()
  stopDetailPoll()
  disposeTrend()
})
</script>

<style scoped src="./agenteval/AgentEvalPage.css"></style>
