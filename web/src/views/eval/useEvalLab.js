// @ts-check
// 检索评估「调参实验」域（从 EvaluationPage.vue 抽出）：参数组、运行实验、轮询进度、
// 逐组结果与结论、分段统计。
//
// 抽出理由：约 330 行，只关心「拿几组参数各跑一遍、谁更好」；
// 与总览指标、用例维护、历史趋势都无关。

import { computed, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import { startEvalRun, getEvalRun, getEvalRunResults, cancelEvalRun } from '../../api'
import { openTaskStream } from '../../api/taskEvents.js'
import { defaultGroup, groupDiff, isEvalCaseEvaluable, num, PRESETS } from './evalFormat'

/**
 * 运行与轮询：启动实验、轮询进度、拉逐组结果、取消。
 * @param {object} deps
 * @param {any} deps.experiment 实验状态（reactive）
 * @param {any} deps.groups 参数组 ref
 * @param {any} deps.setInfo 当前评估集 computed
 * @param {any} deps.overview 总览数据 ref
 * @param {any} deps.selectedCaseIds 勾选用例 ref
 * @param {() => Promise<void>} deps.loadOverview 完成后重拉总览
 * @param {(page?: number) => Promise<void>} deps.loadHistory 完成后重拉历史
 */
function createLabRun({ experiment, groups, setInfo, overview, selectedCaseIds, loadOverview, loadHistory }) {
  /** @type {{ close: () => void } | null} */
  let runStream = null
  let finishHandled = false
  async function runExperiment() {
    const active = groups.value.filter(g => g.enabled !== false)
    if (!active.length) { message.warning('至少启用一个参数组'); return }
    let caseIds = null
    if (experiment.scope === 'selected') {
      if (!selectedCaseIds.value.length) { message.warning('还没有勾选用例'); return }
      caseIds = selectedCaseIds.value
    } else if (experiment.scope === 'miss') {
      caseIds = (overview.value?.issues?.miss || []).map(x => x.caseId).filter(Boolean)
      if (!caseIds.length) { message.warning('没有落空题，改为全量运行'); caseIds = null }
    }
    try {
      const r = await startEvalRun({
        setId: setInfo.value?.id,
        scopeKbId: setInfo.value?.scopeKbId || undefined,
        caseIds,
        groups: active.map(g => ({
          name: g.name, mode: g.mode,
          vectorWeight: g.vectorWeight, keywordWeight: g.keywordWeight,
          vecThreshold: g.vecThreshold, keywordLimit: g.keywordLimit, topK: g.topK,
          rerankEnabled: g.rerankEnabled === false ? false : null,
          lowConfidencePolicy: g.lowConfidencePolicy, top1Floor: g.top1Floor
        })),
        kList: experiment.kList,
        includeJudge: experiment.includeJudge
      })
      if (r.success) {
        if (r.data.skippedCount > 0) {
          message.info(`已跳过 ${r.data.skippedCount} 条待确认或已停用用例`)
        }
        experiment.runId = r.data.runId
        experiment.detail = null
        experiment.results = []
        experiment.group = null
        experiment.running = true
        experiment.progress = { done: 0, total: r.data.total || 0 }
        startRunPoll()
      } else message.error(r.msg || '启动失败')
    } catch (e) { message.error(e.message || '启动失败') }
  }
  function startRunPoll() {
    stopRunPoll()
    const runId = experiment.runId
    if (!runId) return
    finishHandled = false
    const finishRun = async () => {
      if (finishHandled) return
      finishHandled = true
      stopRunPoll()
      try {
        if (experiment.group) await loadExperimentResults(experiment.group)
        await loadOverview()
        await loadHistory(1)
        message.success('实验完成')
      } catch (e) {
        message.warning('实验已完成，刷新结果时出错：' + (e?.message || '未知错误'))
      }
    }
    const refresh = async () => {
      try {
        const r = await getEvalRun(runId)
        if (!r.success) return
        experiment.detail = r.data
        experiment.progress = r.data.progress || experiment.progress
        experiment.running = !!r.data.progress?.running || r.data.run?.status === 'running'
        if (!experiment.group && r.data.groups?.length) experiment.group = r.data.groups[0].name
        if (!experiment.running) {
          await finishRun()
        }
      } catch (e) {
        // 完成回调里 await 链抛出的异常不能冒泡到 Vue errorHandler：运行已落库，只提示刷新失败
        message.warning('实验状态刷新失败，下次推送重试：' + (e?.message || '未知错误'))
      }
    }
    const stream = openTaskStream(`/eval/runs/${encodeURIComponent(runId)}/stream`, {
      onEvent: async ev => {
        if (experiment.runId !== runId) return
        if (ev.type === 'ready') {
          await refresh()
        } else if (ev.type === 'eval_run') {
          const p = ev.payload || {}
          if (p.runId && p.runId !== runId) return
          if (p.done != null) {
            experiment.progress = { ...experiment.progress, done: p.done, total: p.total ?? experiment.progress.total }
          }
          if (p.running === false) await finishRun()
        }
      }
    })
    runStream = stream
  }
  function stopRunPoll() { if (runStream) { runStream.close(); runStream = null } }
  async function stopExperiment() {
    if (!experiment.runId) return
    try {
      const r = await cancelEvalRun(experiment.runId)
      if (r.success) message.info('已请求取消')
    } catch (e) { message.error(e.message || '取消失败') }
  }
  async function loadExperimentResults(group) {
    if (!experiment.runId || !group) return
    experiment.group = group
    try {
      const r = await getEvalRunResults(experiment.runId, group, 1, 200)
      if (r.success) {
        experiment.results = r.data.rows || []
        experiment.resultsTotal = r.data.total || 0
      }
    } catch (e) { message.error(e.message || '加载明细失败') }
  }


  return { runExperiment, startRunPoll, stopRunPoll, stopExperiment, loadExperimentResults }
}

/**
 * @param {object} deps
 * @param {any} deps.curCfg 线上配置扁平表 ref（参数组差异说明要比它）
 * @param {any} deps.setInfo 当前评估集 computed
 * @param {any} deps.caseCount 用例总数 computed
 * @param {any} deps.overview 总览数据 ref（落空题范围要用）
 * @param {any} deps.selectedCaseIds 勾选用例 ref
 * @param {() => Promise<void>} deps.loadOverview 实验完成后重拉总览
 * @param {(page?: number) => Promise<void>} deps.loadHistory 实验完成后重拉历史
 */
export function useEvalLab({ curCfg, setInfo, caseCount, overview, selectedCaseIds, loadOverview, loadHistory }) {
  const groups = ref([defaultGroup()])
  const experiment = reactive({
    scope: 'full', kList: [5, 10, 20], includeJudge: false,
    running: false, runId: /** @type {any} */ (null), detail: /** @type {any} */ (null),
    progress: { done: 0, total: 0 },
    group: /** @type {any} */ (null), results: /** @type {any[]} */ ([]), resultsTotal: 0
  })
  const cur = k => curCfg.value[k] ?? ''

  function addGroup(preset) {
    if (groups.value.length >= 8) { message.warning('参数组最多 8 组'); return }
    const p = PRESETS[preset] || {}
    groups.value.push(defaultGroup({ ...p, name: p.name || `对比组${groups.value.length}` }))
  }
  function groupMenu(key, gi) {
    if (key === 'copy') {
      if (groups.value.length >= 8) { message.warning('参数组最多 8 组'); return }
      groups.value.push({ ...groups.value[gi], name: `${groups.value[gi].name} 副本` })
    } else if (key === 'toggle') {
      groups.value[gi].enabled = groups.value[gi].enabled === false
    } else if (key === 'delete' && gi > 0) {
      groups.value.splice(gi, 1)
    }
  }
  function toggleK(k) {
    const i = experiment.kList.indexOf(k)
    if (i >= 0) { if (experiment.kList.length > 1) experiment.kList.splice(i, 1) } else experiment.kList.push(k)
    experiment.kList.sort((a, b) => a - b)
  }
  /** 参数组与线上配置的差异说明（第一组恒为基线） */
  const diffOf = (g, gi) => groupDiff(g, gi, cur)

  const experimentEstimate = computed(() => {
    const total = experiment.scope === 'selected' ? selectedCaseIds.value.length
      : experiment.scope === 'miss' ? (overview.value?.issues?.miss?.length || 0) : caseCount.value
    const runnable = experiment.scope === 'full'
      ? Math.min(total, num(overview.value?.evaluableCount) ?? num(overview.value?.runnableCount) ?? total)
      : total
    const skipped = experiment.scope === 'full' ? Math.max(0, total - runnable) : 0
    const gs = groups.value.filter(g => g.enabled !== false).length
    return `${gs} 组 × ${runnable} 条可执行`
      + (skipped ? `（${skipped} 条待确认/停用将跳过）` : '')
      + ' · 参数覆盖仅本次实验'
  })
  const runnableCount = computed(() => Math.max(0,
    num(overview.value?.evaluableCount) ?? num(overview.value?.runnableCount) ?? caseCount.value))

  const runner = createLabRun({ experiment, groups, setInfo, overview, selectedCaseIds, loadOverview, loadHistory })

  const progressPct = computed(() => experiment.progress.total ? Math.round(experiment.progress.done / experiment.progress.total * 100) : 0)
  const firstGroup = computed(() => experiment.detail?.groups?.[0] || null)
  const bestGroup = computed(() => {
    const gs = experiment.detail?.groups || []
    return gs.slice().sort((a, b) => num(b.metrics?.['recall@5'] ?? 0) - num(a.metrics?.['recall@5'] ?? 0))[0] || null
  })
  const bestIndex = computed(() => {
    const gs = experiment.detail?.groups || []
    const b = bestGroup.value
    return b ? gs.findIndex(g => g.name === b.name) : -1
  })
  const resultColumns = computed(() => {
    const ks = experiment.kList || [5, 10, 20]
    const cols = [
      { title: '参数组', key: 'name', width: 150 },
      { title: '模式', key: 'mode', width: 82 }
    ]
    ks.forEach(k => cols.push({ title: `recall@${k}`, key: `recall@${k}`, metric: `recall@${k}`, ci: true, width: 92 }))
    cols.push(
      { title: 'nDCG@10', key: 'nDCG@10', metric: 'nDCG@10', ci: false, width: 88 },
      { title: 'MRR', key: 'MRR', metric: 'MRR', ci: true, width: 84 },
      { title: '命中率', key: 'hitRate', metric: 'hitRate', ci: false, width: 84 },
      { title: '充分率', key: 'judgeScore', width: 80 },
      { title: '较基线', key: 'delta', width: 78 },
      { title: '操作', key: 'ops', width: 120 }
    )
    return cols
  })
  function deltaOf(group) {
    const base = firstGroup.value
    if (!base) return 0
    const k = `recall@${experiment.kList[0] || 5}`
    return num(group.metrics?.[k] ?? 0) - num(base.metrics?.[k] ?? 0)
  }
  /** 组内某项指标（缺失按 0，便于直接比大小） */
  const mv = (g, key) => num(g.metrics?.[key]) ?? 0
  /** 某组是否全面不差于基线且至少一项更优 */
  const dominates = (g, base, k) => {
    const a = [mv(g, k), mv(g, 'MRR'), mv(g, 'hitRate')]
    const b = [mv(base, k), mv(base, 'MRR'), mv(base, 'hitRate')]
    if (a.some((v, i) => v < b[i])) return false
    return a.some((v, i) => v > b[i])
  }

  const conclusion = computed(() => {
    const gs = experiment.detail?.groups || []
    if (gs.length < 2) return ''
    const base = gs[0]
    const k = `recall@${experiment.kList[0] || 5}`
    const better = gs.slice(1).filter(g => dominates(g, base, k))
    if (!better.length) return `暂无参数组全面优于「${base.name}」。可以看逐题明细定位落空题，或再试其他预设。`
    const d = (num(better[0].metrics?.[k] ?? 0) - num(base.metrics?.[k] ?? 0)).toFixed(2)
    return `「${better.map(g => g.name).join('、')}」各项指标不差于基线且至少一项更优（recall@${experiment.kList[0] || 5} +${d}）。建议先看逐题明细确认没有个别题被挤掉，再应用。`
  })
  const experimentResults = computed(() => {
    const rows = (experiment.results || []).slice()
    rows.sort((a, b) => {
      const aa = a.answerability == null || a.answerability === 'answerable_in_scope'
      const ba = b.answerability == null || b.answerability === 'answerable_in_scope'
      if (aa !== ba) return aa ? -1 : 1
      const ra = a.firstRank || 0
      const rb = b.firstRank || 0
      if (ra === 0 && rb !== 0) return -1
      if (rb === 0 && ra !== 0) return 1
      return num(a.recallAtK?.['recall@5'] ?? 0) - num(b.recallAtK?.['recall@5'] ?? 0)
    })
    return rows.slice(0, 80)
  })
  const activeSegments = computed(() => experiment.detail?.segments?.[experiment.group] || null)
  const activeSegmentsByTag = computed(() => activeSegments.value?.byTag || [])
  const activeSegmentsByKb = computed(() => activeSegments.value?.byKb || [])
  const activeSegmentsByDocType = computed(() => activeSegments.value?.byDocType || [])
  const activeLayers = computed(() => {
    const gs = experiment.detail?.groups || []
    const g = gs.find(x => x.name === experiment.group) || gs[0]
    return g?.layers || null
  })

  /** 把某条用例加进「选中范围」并切到实验页签 */
  function addToExperiment(caseId) {
    if (!selectedCaseIds.value.includes(caseId)) selectedCaseIds.value.push(caseId)
    experiment.scope = 'selected'
  }
  function runSelectedCases() {
    if (!selectedCaseIds.value.length) { message.warning('先勾选用例'); return false }
    experiment.scope = 'selected'
    return true
  }
  function runOneCase(record) {
    if (!isEvalCaseEvaluable(record)) {
      message.warning('该用例尚不可运行：请先人工确认标签（待复核/停用不参与运行）')
      return false
    }
    if (!selectedCaseIds.value.includes(record.id)) selectedCaseIds.value.push(record.id)
    experiment.scope = 'selected'
    return true
  }

  return {
    groups, experiment, addGroup, groupMenu, toggleK, diffOf, cur, experimentEstimate, runnableCount,
    ...runner,
    progressPct, firstGroup, bestGroup, bestIndex, resultColumns, deltaOf, conclusion,
    experimentResults, activeSegments, activeSegmentsByTag, activeSegmentsByKb, activeSegmentsByDocType,
    activeLayers,
    addToExperiment, runSelectedCases, runOneCase
  }
}
