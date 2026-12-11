// @ts-check
// 检索评估「历史趋势 + 答案质量」域（从 EvaluationPage.vue 抽出）：运行历史列表与图表、
// 基线/对比/导出，答案质量评测的启动与轮询。
//
// 抽出理由：约 260 行，只关心「历次运行长什么样、答案质量跑得怎么样」；
// 与总览指标、用例维护、调参实验无关。

import { computed, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import {
  listEvalRuns, getEvalRun, setEvalBaseline, compareEvalRuns, exportEvalRun
} from '../../api'
import { downloadBlob } from '../../utils/download'
import { HISTORY_COLUMNS, HISTORY_METRICS, COMPARE_COLUMNS } from './evalFormat'
import { useEvalGate } from './useEvalGate'
import { useEvalAnswer } from './useEvalAnswer'

/**
 * @param {object} deps
 * @param {any} deps.setInfo 当前评估集 computed
 * @param {any} deps.overview 总览数据 ref
 * @param {any} deps.selectedCaseIds 勾选用例 ref（答案质量「选中」来源）
 * @param {any} deps.experimentRunId 当前实验运行 id（导出优先用它）
 * @param {() => Promise<void>} deps.loadOverview 答案评测完成后重拉总览
 */
export function useEvalHistory({ setInfo, overview, selectedCaseIds, experimentRunId, loadOverview }) {
  const loading = reactive({ history: false })
  const history = reactive({ rows: [], total: 0, page: 1, size: 20 })
  const historyMetric = ref('recall5')
  const runModal = reactive({ open: false, loading: false, detail: /** @type {any} */ (null) })
  const compareModal = reactive({ open: false, loading: false, data: /** @type {any} */ (null) })

  // ==================== 历史 ====================
  const historyMetrics = HISTORY_METRICS
  const historySeries = computed(() => {
    const map = {
      recall5: { key: 'recall5', label: 'recall@5', color: '#2e6be6' },
      ndcg10: { key: 'ndcg10', label: 'nDCG@10', color: '#5aa9a3' },
      mrr: { key: 'mrr', label: 'MRR', color: '#8fb3ef' },
      hitRate: { key: 'hitRate', label: '命中率', color: '#c9a25a' }
    }
    return [map[historyMetric.value] || map.recall5]
  })
  const historyChartRows = computed(() => (history.rows || []).slice().reverse().map(r => ({
    time: r.createTime,
    recall5: r.metrics?.['recall@5'],
    ndcg10: r.metrics?.['nDCG@10'],
    mrr: r.metrics?.MRR,
    hitRate: r.metrics?.hitRate
  })))
  const historyColumns = HISTORY_COLUMNS, compareColumns = COMPARE_COLUMNS
  async function loadHistory(page = 1) {
    loading.history = true
    try {
      const r = await listEvalRuns(page, history.size, setInfo.value?.id)
      if (r.success) {
        history.rows = r.data.rows || []
        history.total = r.data.total || 0
        history.page = r.data.page || page
      }
    } catch (e) { message.error(e.message || '加载历史失败') }
    finally { loading.history = false }
  }
  function rowBaseline(row) {
    return setInfo.value?.baselineRunId && setInfo.value.baselineRunId !== row.id ? setInfo.value.baselineRunId : null
  }
  async function openRunRow(row) {
    const id = row.id || row.runId
    if (!id) return
    runModal.open = true
    runModal.loading = true
    runModal.detail = null
    try {
      const r = await getEvalRun(id)
      if (r.success) runModal.detail = r.data
    } catch (e) { message.error(e.message || '加载失败') }
    finally { runModal.loading = false }
  }
  async function markBaseline(row) {
    const id = row.id || row.runId
    if (!id) return
    try {
      const r = await setEvalBaseline(id)
      if (r.success) { message.success('已设为基线'); await loadHistory(history.page); await loadOverview() }
      else message.error(r.msg || '设置失败')
    } catch (e) { message.error(e.message || '设置失败') }
  }
  async function compareRun(row, baseOverride) {
    const baseId = baseOverride || rowBaseline(row)
    if (!baseId) { message.info('先对一次运行点「设基线」，再对比'); return }
    if (!row.id || row.id === baseId) return null
    compareModal.open = true
    compareModal.loading = true
    compareModal.data = null
    try {
      const r = await compareEvalRuns(row.id, baseId)
      if (r.success) compareModal.data = r.data
      else message.error(r.msg || '对比失败')
    } catch (e) { message.error(e.message || '对比失败') }
    finally { compareModal.loading = false }
  }
  async function exportRun(row) {
    const id = row?.id || row?.runId || experimentRunId()
    if (!id) { message.info('没有可导出的运行'); return }
    try {
      const r = await exportEvalRun(id, 'csv')
      if (r.success) downloadBlob(r.data.content, r.data.filename, 'text/csv;charset=utf-8')
      else message.error(r.msg || '导出失败')
    } catch (e) { message.error(e.message || '导出失败') }
  }
  async function exportLatest() {
    const runId = experimentRunId()
    if (runId) return exportRun({ id: runId })
    const latest = history.rows.find(r => r.status !== 'running') || overview.value?.lastRun
    if (!latest) { message.info('还没有运行记录'); return }
    await exportRun(latest)
  }

  // 门禁豁免弹窗（独立 composable，避免历史域本体超长）
  const { gateModal, openGateExempt, submitGateExempt } = useEvalGate({
    runModal,
    reload: async () => { await loadHistory(history.page); await loadOverview() }
  })

  // ==================== 答案质量 ====================
  const answerApi = useEvalAnswer({ overview, selectedCaseIds, loadOverview })

  return {
    loading, history, historyMetric, historyMetrics, historySeries, historyChartRows, historyColumns,
    runModal, compareModal, compareColumns,
    loadHistory, rowBaseline, openRunRow, markBaseline, compareRun, exportRun, exportLatest,
    gateModal, openGateExempt, submitGateExempt,
    ...answerApi
  }
}
