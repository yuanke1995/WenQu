// @ts-check
// 检索评估「总览与评估集」域（从 EvaluationPage.vue 抽出）：总览加载、健康度与 KPI 派生、
// 用例列表与筛选、用例增删改导入导出。
//
// 抽出理由：约 300 行，只关心「这套评估集现在什么样、里面有哪些题」；
// 与调参实验、答案质量、历史趋势无关。

import { computed, reactive, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  getEvalOverview, getEvalCases, createEvalCase, updateEvalCase, deleteEvalCase,
  importEvalCases, exportEvalCases, evalGenerate, searchKnowledge, runEvalAutoCheck
} from '../../api'
import { downloadBlob } from '../../utils/download'
import { loadModelIndex, modelRefInfo } from '../../utils/modelRef'
import { CASE_COLUMNS, fmtMetric, fmtPct, fmtTime, num, sourceText, sourceTone, qualityText, qualityTagTone } from './evalFormat'
import { blankCaseForm, caseFormFromRecord, parseQrelsText } from './evalCaseForm'

/**
 * 总览派生量：健康度、KPI 卡、问题行、页签与范围选项、评估集来源文案。
 * 单独成厂是因为这些都是「从同一份 overview 算出来的展示口径」，改一个阈值只动这里。
 * @param {object} deps
 * @param {any} deps.overview 总览数据 ref
 * @param {any} deps.caseState 用例列表状态（reactive）
 * @param {any} deps.scopeKbId 知识库范围 ref
 * @param {any} deps.kbs 知识库清单 ref
 * @param {any} deps.groups 参数组 ref（页签徽标要显示组数）
 * @param {any} deps.governanceCount 标签治理待处理数 ref（页签徽标）
 */
function createOverviewDerived({ overview, caseState, kbs, groups, governanceCount }) {
  const setInfo = computed(() => overview.value?.set || caseState.set)
  const caseCount = computed(() => overview.value?.caseCount ?? caseState.total ?? 0)
  const metrics = computed(() => overview.value?.lastRun?.metrics || overview.value?.lastAutoReport?.metrics || {})
  const baselineMetrics = computed(() => overview.value?.baselineRun?.metrics || {})
  const latestRunId = computed(() => overview.value?.lastRun?.id || overview.value?.lastRun?.runId)
  const lastRunText = computed(() => {
    const r = overview.value?.lastRun
    if (!r) return '还没有运行记录'
    return `${fmtTime(r.createTime)} · ${r.triggerKind === 'scheduled' ? '自动体检' : '手动实验'}`
  })
  const autoTone = computed(() => {
    const s = overview.value?.lastAutoReport?.status
    if (s === 'decline' || s === 'error') return 'err'
    if (!s || s === 'empty') return 'warn'
    return 'ok'
  })
  const autoText = computed(() => {
    const s = overview.value?.lastAutoReport?.status
    if (s === 'decline') return '自动体检：下滑'
    if (s === 'error') return '自动体检：异常'
    if (!s || s === 'empty') return '自动体检：待运行'
    return '自动体检：正常'
  })
  /** 最近一次运行的质量门禁（服务端已按单库黄金集可信度判定） */
  const gate = computed(() => overview.value?.lastRun?.gate || overview.value?.gate || null)
  const gateVisible = computed(() => ['blocked', 'warn'].includes(gate.value?.status))
  const gateConfig = computed(() => gate.value?.config || {})
  const health = computed(() => {
    const r5 = num(metrics.value['recall@5'])
    const mrr = num(metrics.value.MRR)
    const hit = num(metrics.value.hitRate)
    if (r5 == null && mrr == null && hit == null) return null
    const q = num(overview.value?.qualityScore) ?? 80
    const score = Math.round(100 * (0.4 * (r5 ?? 0) + 0.25 * (mrr ?? 0) + 0.25 * (hit ?? 0) + 0.10 * (q / 100)))
    const label = score >= 85 ? '良好' : score >= 70 ? '一般' : '需关注'
    const delta = baselineMetrics.value['recall@5'] != null && metrics.value['recall@5'] != null
      ? (metrics.value['recall@5'] - baselineMetrics.value['recall@5']) * 100 : null
    return { score, label, delta }
  })
  const healthDash = computed(() => ((health.value?.score || 0) / 100) * 194.8)
  const healthColor = computed(() => (health.value?.score ?? 0) >= 85 ? 'var(--app-ok)' : (health.value?.score ?? 0) >= 70 ? 'var(--app-warn)' : 'var(--app-danger)')
  const healthPillTone = computed(() => (health.value?.score ?? 0) >= 85 ? 'ok' : (health.value?.score ?? 0) >= 70 ? 'warn' : 'err')
  const qualityTone = computed(() => (overview.value?.qualityScore ?? 0) >= 80 ? 'ok' : (overview.value?.qualityScore ?? 0) >= 60 ? 'warn' : 'err')
  const kpiCards = computed(() => {
    const r5 = num(metrics.value['recall@5'])
    const ndcg = num(metrics.value['nDCG@10'])
    const mrr = num(metrics.value.MRR)
    const hit = num(metrics.value.hitRate)
    const judge = overview.value?.lastRun?.groups?.[0]?.judgeScore ?? overview.value?.lastAutoReport?.judgeScore
    return [
      { key: 'r5', label: 'recall@5', value: r5 == null ? '—' : r5.toFixed(2), hint: '期望块排进前 5 的比例', delta: deltaOfMetric('recall@5') },
      { key: 'ndcg', label: 'nDCG@10', value: ndcg == null ? '—' : ndcg.toFixed(2), hint: '按 qrels 相关度加权的排序质量', delta: deltaOfMetric('nDCG@10') },
      { key: 'mrr', label: 'MRR', value: mrr == null ? '—' : mrr.toFixed(2), hint: '首个期望块排名倒数', delta: deltaOfMetric('MRR') },
      { key: 'hit', label: '命中率', value: fmtPct(hit), hint: '没有完全落空的题占比', delta: deltaOfMetric('hitRate') },
      { key: 'judge', label: '答案充分率', value: judge == null ? '—' : fmtPct(judge), hint: '资料足以直接回答', delta: null }
    ].map(m => ({
      ...m,
      deltaText: m.delta == null ? '暂无上期基线' : `较基线 ${m.delta > 0 ? '+' : ''}${m.delta.toFixed(3)}`,
      deltaClass: m.delta == null ? 'flat' : (m.delta > 0 ? 'up' : m.delta < 0 ? 'down' : 'flat')
    }))
  })
  function deltaOfMetric (key) {
    const a = num(metrics.value[key])
    const b = num(baselineMetrics.value[key])
    if (a == null || b == null) return null
    return a - b
  }
  const overviewSeries = [
    { key: 'recall5', label: 'recall@5', color: '#2e6be6' },
    { key: 'ndcg10', label: 'nDCG@10', color: '#5aa9a3' },
    { key: 'mrr', label: 'MRR', color: '#8fb3ef' },
    { key: 'hitRate', label: '命中率', color: '#c9a25a' }
  ]
  const layers = computed(() =>
    overview.value?.lastRun?.groups?.[0]?.layers || overview.value?.lastAutoReport?.layers || null)
  const recentRuns = computed(() => (overview.value?.trend || []).slice(-5).reverse())
  const issueRows = computed(() => {
    const issues = overview.value?.issues || {}
    const rows = []
    for (const x of (issues.miss || []).slice(0, 3)) {
      rows.push({ key: 'miss-' + x.caseId, tag: '落空', tone: 'err', question: x.question, caseId: x.caseId, meta: `期望 ${x.expectedCount} 块 · 命中 0 · recall@5 0` })
    }
    for (const x of (issues.low || []).slice(0, 2)) {
      rows.push({ key: 'low-' + x.caseId, tag: '偏低', tone: 'warn', question: x.question, caseId: x.caseId, meta: `recall@5 ${fmtMetric(x.recall5, 2)} · 首个命中 ${x.firstRank ? '#' + x.firstRank : '未命中'}` })
    }
    for (const x of (issues.stale || []).slice(0, 2)) {
      rows.push({ key: 'stale-' + x.id, tag: '失效', tone: 'grey', question: x.question, caseId: x.id, meta: '期望块已被删除/重解析，需修复标签' })
    }
    return rows.slice(0, 6)
  })
  const issueCount = computed(() => {
    const issues = overview.value?.issues || {}
    return (issues.miss?.length || 0) + (issues.low?.length || 0) + (issues.stale?.length || 0)
  })
  const govCount = computed(() => governanceCount?.value || 0)
  const tabs = computed(() => [
    { key: 'overview', label: '今日概览' },
    { key: 'cases', label: '诊断台', badge: issueCount.value || '', badgeTone: issueCount.value ? 'warn' : 'blue' },
    { key: 'lab', label: '实验台', badge: groups.value.length, badgeTone: 'blue' },
    { key: 'history', label: '运行档案' },
    { key: 'governance', label: '标签治理', badge: govCount.value || '', badgeTone: govCount.value ? 'warn' : 'blue' }
  ])
  const scopeOptions = computed(() => [
    { value: '', label: '全部知识库' },
    ...kbs.value.map(k => ({ value: k.id, label: k.name || k.id }))
  ])
  const setSourceText = computed(() => {
    const s = setInfo.value?.source
    return { generated: '历史问答回放', import: '文件导入', manual: '手工' }[s] || s || '—'
  })
  /** 模型引用（providerId/modelId）→ 展示名；索引查不到时去掉提供商 UUID 前缀 */
  const modelLabel = modelRef => {
    if (!modelRef) return ''
    return modelRefInfo(modelRef)?.displayName || String(modelRef).split('/').pop() || modelRef
  }
  return {
    setInfo, caseCount, metrics, baselineMetrics, latestRunId, lastRunText,
    autoTone, autoText, gate, gateVisible, gateConfig,
    health, healthDash, healthColor, healthPillTone, qualityTone,
    kpiCards, overviewSeries, layers, recentRuns, issueRows, setSourceText, modelLabel,
    tabs, scopeOptions
  }
}

/**
 * 用例域：列表筛选、增删改、导入导出、期望块搜索。
 * 单独成厂是因为「一套用例怎么维护」与「总览指标怎么算」是两件事，各自都有十来个小函数。
 * @param {object} deps
 * @param {any} deps.overview 总览数据 ref（保存/删除后要重拉）
 * @param {any} deps.caseState 用例列表状态（reactive）
 * @param {any} deps.setInfo 当前评估集 computed
 * @param {any} deps.selectedCaseIds 勾选用例 ref（实验页要用）
 * @param {any} deps.activeTab 当前页签 ref
 * @param {() => Promise<void>} deps.loadOverview 重拉总览
 * @param {(page?: number) => Promise<void>} deps.loadCases 重拉用例
 */
function createCaseOps({ caseState, setInfo, loadOverview, loadCases }) {
  const caseFilters = computed(() => {
    const c = caseState.counts || {}
    return [
      { key: 'all', label: '全部', count: c.all || 0 },
      { key: 'pending', label: '待确认', count: c.pending || 0 },
      { key: 'evaluable', label: '可评估', count: c.evaluable || 0 },
      { key: 'runnable', label: '有答案可跑', count: c.runnable || 0 },
      { key: 'answerable_in_scope', label: '有答案', count: c.answerable_in_scope || 0 },
      { key: 'unanswerable_in_scope', label: '同域无答案', count: c.unanswerable_in_scope || 0 },
      { key: 'out_of_scope', label: '越界', count: c.out_of_scope || 0 },
      { key: 'permission_denied', label: '权限不足', count: c.permission_denied || 0 },
      { key: 'false_premise', label: '前提错误', count: c.false_premise || 0 },
      { key: 'miss', label: '完全落空', count: c.miss || 0 },
      { key: 'low', label: '低相关', count: c.low || 0 },
      { key: 'stale', label: '期望失效', count: c.stale || 0 },
      { key: 'verified', label: '已确认', count: c.verified || 0 },
      { key: 'regression', label: '回归', count: c.regression || 0 },
      { key: 'disabled', label: '已停用', count: c.disabled || 0 }
    ]
  })
  const setCaseFilter = key => { caseState.filter = key; loadCases(1) }
  let searchTimer = null
  const onCaseSearchChange = () => {
    clearTimeout(searchTimer)
    searchTimer = setTimeout(() => loadCases(1), 350)
  }
  const caseModal = reactive({
    open: false, editing: /** @type {any} */ (null), saving: false, options: /** @type {any[]} */ ([]),
    form: blankCaseForm()
  })
  const importModal = ref(false)
  const importText = ref('')

  function openCase(record) {
    caseModal.editing = record
    caseModal.options = (record?.expectedTitles || []).map(t => ({ value: t.id, label: t.title }))
    caseModal.form = caseFormFromRecord(record)
    caseModal.open = true
  }
  async function searchChunks(kw) {
    if (!kw || kw.length < 1) return
    try {
      const r = await searchKnowledge(kw)
      if (r.success) {
        const found = (r.data || []).map(x => ({ value: x.id, label: x.title || x.snippet || x.id }))
        const map = new Map(caseModal.options.map(o => [o.value, o]))
        found.forEach(o => map.set(o.value, o))
        caseModal.options = [...map.values()]
      }
    } catch (e) { /* 搜索失败不阻塞编辑 */ }
  }
  async function saveCase() {
    if (!caseModal.form.question?.trim()) { message.warning('问题不能为空'); return }
    const parsed = parseQrelsText(caseModal.form.qrelsText)
    if (parsed.error) {
      message.warning(parsed.error)
      return
    }
    caseModal.saving = true
    try {
      const body = {
        setId: setInfo.value?.id,
        question: caseModal.form.question.trim(),
        expectedKnowledgeIds: caseModal.form.expectedKnowledgeIds,
        answerability: caseModal.form.answerability,
        expectedAction: caseModal.form.expectedAction,
        qrels: parsed.qrels,
        goldFacts: caseModal.form.goldFacts || [],
        tags: caseModal.form.tags,
        note: caseModal.form.note,
        humanVerified: caseModal.form.humanVerified ? 1 : 0,
        needsReview: caseModal.form.needsReview ? 1 : 0,
        enabled: caseModal.form.enabled ? 1 : 0
      }
      const r = caseModal.editing
        ? await updateEvalCase(caseModal.editing.id, body)
        : await createEvalCase(body)
      if (r.success) {
        message.success('已保存')
        caseModal.open = false
        await loadCases()
        await loadOverview()
      } else message.error(r.msg || '保存失败')
    } catch (e) { message.error(e.message || '保存失败') }
    finally { caseModal.saving = false }
  }
  function removeCase(record) {
    Modal.confirm({
      title: '删除该用例？',
      content: record.question,
      okText: '删除', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        try {
          const r = await deleteEvalCase(record.id)
          if (r.success) { message.success('已删除'); await loadCases(); await loadOverview() }
          else message.error(r.msg || '删除失败')
        } catch (e) { message.error(e.message || '删除失败') }
      }
    })
  }
  function openImport() { importText.value = ''; importModal.value = true }
  async function doImport() {
    try {
      const parsed = JSON.parse(importText.value)
      const cases = Array.isArray(parsed) ? parsed : (parsed.cases || [])
      if (!cases.length) { message.warning('没有可导入的用例'); return }
      const r = await importEvalCases({ setId: setInfo.value?.id, cases })
      if (r.success) {
        message.success(`导入完成：新增 ${r.data.added}，跳过 ${r.data.skipped}`)
        importModal.value = false
        await loadCases(1)
        await loadOverview()
      } else message.error(r.msg || '导入失败')
    } catch (e) { message.error('JSON 解析失败：' + (e.message || '')) }
  }
  async function doExportCases() {
    try {
      const r = await exportEvalCases(setInfo.value?.id)
      if (r.success) downloadBlob(JSON.stringify(r.data, null, 2), `retrieval-eval-v${r.data.version || 1}.json`, 'application/json')
      else message.error(r.msg || '导出失败')
    } catch (e) { message.error(e.message || '导出失败') }
  }

  return {
    caseFilters, caseColumns: CASE_COLUMNS, setCaseFilter, onCaseSearchChange,
    caseModal, importModal, importText, openCase, searchChunks, saveCase, removeCase,
    openImport, doImport, doExportCases
  }
}

/**
 * @param {object} deps
 * @param {any} deps.scopeKbId 知识库范围 ref（总览按它过滤）
 * @param {any} deps.canWrite 是否可写 ref
 * @param {any} deps.activeTab 当前页签 ref（「看用例」要能切过去）
 * @param {any} deps.kbs 知识库清单 ref（范围下拉的选项来源）
 * @param {any} deps.groups 参数组 ref（页签徽标要显示组数）
 * @param {any} deps.governanceCount 标签治理待处理数 ref（页签徽标）
 */
export function useEvalOverview({ scopeKbId, canWrite, activeTab, kbs, groups, governanceCount }) {
  const loading = reactive({ overview: false, cases: false })
  const overview = ref(/** @type {any} */ (null))
  const generating = ref(false)
  const checking = ref(false)
  const generateCount = ref(100)
  const caseState = reactive({ rows: [], total: 0, page: 1, size: 20, filter: 'all', keyword: '', counts: {}, set: null })
  const selectedCaseIds = ref([])

  const derived = createOverviewDerived({ overview, caseState, scopeKbId, kbs, groups, governanceCount })
  const { setInfo } = derived

  // ==================== 加载 ====================
  async function loadOverview() {
    loading.overview = true
    const requestedScope = scopeKbId.value
    try {
      const [r] = await Promise.all([getEvalOverview(scopeKbId.value), loadModelIndex()])
      if (!r.success) throw new Error(r.msg || '加载总览失败')
      if (requestedScope === scopeKbId.value) overview.value = r.data
    } catch (e) { message.error(e.message || '加载总览失败') }
    finally { loading.overview = false }
  }
  async function loadCases(page = caseState.page) {
    const requestedScope = scopeKbId.value
    loading.cases = true
    try {
      const r = await getEvalCases(/** @type {any} */ ({
        setId: setInfo.value?.id,
        scopeKbId: requestedScope,
        filter: caseState.filter,
        keyword: caseState.keyword,
        page,
        size: caseState.size
      }))
      if (r.success && requestedScope === scopeKbId.value) {
        caseState.rows = r.data.rows || []
        caseState.total = r.data.total || 0
        caseState.page = r.data.page || page
        caseState.counts = r.data.counts || {}
        caseState.set = r.data.set || null
      }
    } catch (e) { message.error(e.message || '加载用例失败') }
    finally { loading.cases = false }
  }

  // ==================== 总览动作 ====================
  async function doHealth() {
    if (!canWrite.value) return
    checking.value = true
    try {
      const r = await runEvalAutoCheck()
      if (r.success) {
        message.success('体检完成')
        await loadOverview()
        await loadCases(1)
        // 返回报告（含 runId），供装配层做「变更前后」对比
        return r.data
      } else message.error(r.msg || '体检失败')
    } catch (e) { message.error(e.message || '体检失败') }
    finally { checking.value = false }
  }
  async function doGenerate(direct) {
    if (!canWrite.value) return
    const run = async () => {
      generating.value = true
      try {
        const r = await evalGenerate(generateCount.value, scopeKbId.value)
        if (r.success) {
          const count = r.data?.caseCount ?? r.data?.generated ?? 0
          if (count === 0) {
            message.warning('已生成空评估集：当前范围内没有可用的历史问答引用，请用「新建用例」或导入补充')
          } else {
            message.success(`评估集已生成：${count} 条`)
          }
          await loadOverview()
          await loadCases(1)
        } else message.error(r.msg || '生成失败')
      } catch (e) { message.error(e.message || '生成失败') }
      finally { generating.value = false }
    }
    if (direct) { await run(); return }
    Modal.confirm({
      title: '重新生成评估集？',
      content: '会基于最近历史问答生成一个新版本；旧版本与历史运行仍保留，不会被覆盖。',
      okText: '生成', cancelText: '取消', onOk: run
    })
  }
  function openCases(filter) {
    // pending 与旧的 unverified 是同一批题；统一落到 pending，避免出现两个「待确认」入口。
    caseState.filter = filter === 'unverified' ? 'pending' : filter
    caseState.page = 1
    activeTab.value = 'cases'
    loadCases(1)
  }
  function openCaseByQuestion(question) {
    caseState.keyword = question
    openCases('all')
  }

  const cases = createCaseOps({ overview, caseState, setInfo, selectedCaseIds, activeTab, loadOverview, loadCases })

  return {
    loading, overview, generating, checking, generateCount, caseState, selectedCaseIds,
    ...derived,
    loadOverview, loadCases, doHealth, doGenerate, openCases, openCaseByQuestion,
    ...cases,
    // 透出给模板的格式化函数（都是纯函数，来自 evalFormat）
    fmtMetric, fmtPct, fmtTime, num, sourceText, sourceTone, qualityText, qualityTagTone
  }
}
