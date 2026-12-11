<template>
  <div class="app-page ev-page">
    <div class="app-page-head">
      <h3 class="app-page-title">检索评估</h3>
      <span class="head-stat">诊断台 · 实验台 · 运行档案 · 自动体检</span>
      <span class="head-set">
        <span class="ev-scope-chip">范围 <b>{{ scopeLabel }}</b></span>
        <span class="app-pill" :class="caseCount ? 'ok' : 'warn'">{{ caseCount }} 条用例</span>
        <span v-if="setInfo?.generatedAt" class="set-time">v{{ setInfo.version }} · {{ fmtTime(setInfo.generatedAt) }}</span>
      </span>
      <div class="head-acts">
        <span class="auto-pill" :class="autoTone">{{ autoText }}</span>
        <a-select v-model:value="scopeKbId" size="small" class="scope-sel" :options="scopeOptions" @change="reloadAll" />
        <button class="app-btn ghost" :disabled="!latestRunId" @click="copyRunLink">复制链接</button>
        <button class="app-btn ghost" :disabled="!latestRunId" @click="exportLatest">导出</button>
        <button class="app-btn" :disabled="checking" @click="doHealth">
          <thunderbolt-outlined />{{ checking ? '体检中…' : '立即体检' }}
        </button>
      </div>
    </div>

    <div class="app-page-body">
      <div class="ev-tabs">
        <button v-for="t in tabs" :key="t.key" class="ev-tab" :class="{ on: activeTab === t.key }"
                @click="switchTab(t.key)">
          {{ t.label }}
          <span v-if="t.badge" class="ev-tab-badge" :class="t.badgeTone">{{ t.badge }}</span>
        </button>
      </div>

      <a-spin :spinning="loading.overview && !overview">
        <EvalOverviewPane />
        <EvalCasesPane />
        <EvalLabPane />
        <EvalAnswerPane />
        <EvalHistoryPane />
        <EvalGovernancePane />
      </a-spin>
    </div>

    <EvalModals />
    <EvalDiagnosisDrawer />
    <EvalRegressionModal />
  </div>
</template>

<script setup>
// 检索评估页装配层：状态与动作按域拆到 ./eval/*（总览与用例 / 调参实验 / 历史与答案质量 / 纯函数），
// 模板拆成五个页签子视图 + 一个弹窗组。本文件只做三件事：组合各域、接深链、provide 给子视图。
import { computed, onMounted, onUnmounted, provide, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { message } from 'ant-design-vue'
import { ThunderboltOutlined } from '@ant-design/icons-vue'
import { writeClipboard } from '../utils/clipboard'
import { getConfig, listKnowledgeBases, getAuthMe } from '../api'
import { flattenConfig, fmtTime } from './eval/evalFormat'
import { useEvalOverview } from './eval/useEvalOverview'
import { useEvalLab } from './eval/useEvalLab'
import { useEvalHistory } from './eval/useEvalHistory'
import { useEvalDiagnosis } from './eval/useEvalDiagnosis'
import { useEvalGovernance } from './eval/useEvalGovernance'
import { useEvalRegression } from './eval/useEvalRegression'
import EvalOverviewPane from './eval/EvalOverviewPane.vue'
import EvalCasesPane from './eval/EvalCasesPane.vue'
import EvalLabPane from './eval/EvalLabPane.vue'
import EvalAnswerPane from './eval/EvalAnswerPane.vue'
import EvalHistoryPane from './eval/EvalHistoryPane.vue'
import EvalGovernancePane from './eval/EvalGovernancePane.vue'
import EvalModals from './eval/EvalModals.vue'
import EvalDiagnosisDrawer from './eval/EvalDiagnosisDrawer.vue'
import EvalRegressionModal from './eval/EvalRegressionModal.vue'

const route = useRoute()
const activeTab = ref('overview')
const canWrite = ref(true)
const scopeKbId = ref('')
const kbs = ref([])
const curCfg = ref({})

// ==================== 各域组合 ====================
// 顺序有依赖：实验域要读总览的落空题，历史域要读实验的运行 id，所以先总览、再实验、最后历史。
// 治理域只依赖范围与写权限，先建出来，把待处理数交给总览页签做徽标。
const gov = useEvalGovernance({ scopeKbId, canWrite })
const ov = useEvalOverview({ scopeKbId, canWrite, activeTab, kbs, groups: ref([]), governanceCount: gov.itemCount })
const lab = useEvalLab({
  curCfg, setInfo: ov.setInfo, caseCount: ov.caseCount, overview: ov.overview,
  selectedCaseIds: ov.selectedCaseIds, loadOverview: ov.loadOverview, loadHistory: p => hist.loadHistory(p)
})
const hist = useEvalHistory({
  setInfo: ov.setInfo, overview: ov.overview, selectedCaseIds: ov.selectedCaseIds,
  experimentRunId: () => lab.experiment.runId, loadOverview: ov.loadOverview
})
const diag = useEvalDiagnosis({ overview: ov.overview })
const reg = useEvalRegression({
  loadOverview: ov.loadOverview,
  loadCases: ov.loadCases,
  openCases: ov.openCases
})

// 页签徽标要显示参数组数：总览域的 tabs 依赖它，用一次性同步补上（域内部只在 computed 里读）
ov.tabs // 触发依赖收集说明（保持可读性，实际取值在模板）
const tabs = ov.tabs

const scopeOptions = ov.scopeOptions
const scopeLabel = computed(() => scopeOptions.value.find(o => o.value === scopeKbId.value)?.label || '全部知识库')
const latestRunId = ov.latestRunId
const autoTone = ov.autoTone
const autoText = ov.autoText
const checking = ov.checking
const loading = ov.loading
const overview = ov.overview
const caseCount = ov.caseCount
const setInfo = ov.setInfo
const doHealth = ov.doHealth
/** 配置变更后的「预跑并对比」：以变更前那次体检为基线，跑完直接弹出逐题前后差异。 */
async function rerunDrift() {
  const baseId = ov.overview.value?.lastAutoReport?.runId
  const report = await doHealth()
  const newId = report?.runId
  if (baseId && newId && baseId !== newId) await hist.compareRun({ id: newId }, baseId)
}
const exportLatest = hist.exportLatest

async function reloadAll() {
  // 知识库范围切换后，旧范围的用例/历史/运行明细必须先退场，否则列表会短暂显示上一库的数据
  ov.overview.value = null
  ov.caseState.rows = []
  ov.caseState.total = 0
  ov.caseState.set = null
  ov.selectedCaseIds.value = []
  hist.history.rows = []
  hist.history.total = 0
  gov.governance.value = null
  await ov.loadOverview()
  await ov.loadCases(1)
  await hist.loadHistory(1)
  await gov.loadGovernance()
}

async function switchTab(key) {
  activeTab.value = key
  if (key === 'cases') await ov.loadCases(ov.caseState.page)
  if (key === 'history') await hist.loadHistory(hist.history.page)
  if (key === 'answer') await hist.loadAnswerStatus()
  if (key === 'governance') await gov.loadGovernance()
}

/** 实验页的「导出报告」：把当前实验运行交给历史域的导出（两域共用一个 CSV 出口） */
const exportCurrentRun = () => hist.exportRun({ id: lab.experiment.runId })

// 用例域的「加进实验」要切到实验页签：两域之间唯一的跨域动作，放在装配层接线
const addToExperiment = caseId => { lab.addToExperiment(caseId); switchTab('lab') }
const runSelectedCases = () => { if (lab.runSelectedCases()) switchTab('lab') }
const runOneCase = record => { if (lab.runOneCase(record)) switchTab('lab') }

/** 治理条目 → 诊断台：失效/未确认走现成筛选，误答按问题定位。 */
async function openGovRow(row) {
  const targetScope = row.scopeKbId || ''
  if (targetScope !== scopeKbId.value) {
    scopeKbId.value = targetScope
    await reloadAll()
  }
  ov.caseState.keyword = row.question || ''
  if (row.kind === 'stale') ov.openCases('stale')
  else if (row.kind === 'unverified') ov.openCases('unverified')
  else ov.openCases('all')
}

// ==================== 页头动作 ====================
async function copyRunLink() {
  const id = lab.experiment.runId || latestRunId.value
  if (!id) { message.info('还没有运行记录'); return }
  const url = `${location.origin}${location.pathname}?run=${id}`
  if (await writeClipboard(url)) message.success('运行链接已复制')
  else message.info(url)
}

// ==================== 基础加载 ====================
async function loadConfig() {
  try {
    const r = await getConfig()
    if (r.success) curCfg.value = flattenConfig(r.data)
  } catch (e) { /* 占位为空不影响功能 */ }
}
async function loadAuth() {
  try {
    const r = await getAuthMe()
    if (r.success) canWrite.value = !!r.data?.admin
  } catch (e) { /* 保持默认 */ }
}
async function loadKbs() {
  try {
    const r = await listKnowledgeBases()
    if (r.success) kbs.value = r.data || []
  } catch (e) { /* 忽略 */ }
}

// ==================== 交给子视图 ====================
provide('evalPageCtx', {
  ...ov, ...lab, ...hist, ...gov,
  ...diag,
  ...reg,
  activeTab, canWrite, scopeKbId, kbs, curCfg, tabs, scopeOptions, latestRunId,
  autoTone, autoText, checking, loading, overview, caseCount, setInfo,
  switchTab, reloadAll, copyRunLink, doHealth, openGovRow,
  rerunDrift,
  addToExperiment, runSelectedCases, runOneCase, exportCurrentRun,
  fmtTime
})

// ==================== 生命周期 ====================
onMounted(async () => {
  await Promise.all([loadConfig(), loadAuth(), loadKbs()])
  await ov.loadOverview()
  await ov.loadCases(1)
  await hist.loadHistory(1)
  gov.loadGovernance()
  hist.loadAnswerStatus()
  // ?run= 深链（通知落点 / 分享链）：直接打开该次运行的逐题明细
  const sharedRun = route.query.run
  if (sharedRun) hist.openRunRow({ id: String(sharedRun) })
})
// 已在评估页时再点另一条完成通知：URL 变了但组件不重挂，补一次 watch 命中
watch(() => route.query.run, v => { if (v && v !== hist.runModal.detail?.run?.id) hist.openRunRow({ id: String(v) }) })
onUnmounted(() => { lab.stopRunPoll(); hist.stopAnswerPoll() })
</script>

<style scoped src="./eval/EvaluationPage.css"></style>
