// @ts-check
// 检索评估「答案质量」域：启动答案级评测、订阅状态流与最近报告。
// 从 useEvalHistory 抽出，保证历史域本体不因任务订阅细节继续膨胀。

import { computed, reactive } from 'vue'
import { message } from 'ant-design-vue'
import { runAnswerEval, answerEvalReport } from '../../api'
import { openTaskStream } from '../../api/taskEvents.js'
import { ANSWER_COLUMNS } from './evalFormat'

/**
 * @param {object} deps
 * @param {any} deps.overview 总览数据 ref（落空/低分来源）
 * @param {any} deps.selectedCaseIds 勾选用例 ref
 * @param {() => Promise<void>} deps.loadOverview 评测完成后重拉总览
 */
export function useEvalAnswer({ overview, selectedCaseIds, loadOverview }) {
  const answer = reactive({
    source: 'miss', count: 10, running: false,
    progress: { done: 0, total: 0 }, report: /** @type {any} */ (null), history: /** @type {any[]} */ ([])
  })
  /** @type {{ close: () => void } | null} */
  let answerStream = null
  let finishHandled = false

  const answerColumns = ANSWER_COLUMNS
  const answerPct = computed(() => answer.progress.total
    ? Math.round(answer.progress.done / answer.progress.total * 100) : 0)

  function applyStatus (r) {
    if (!r?.success) return
    answer.report = r.data?.report || answer.report
    answer.history = r.data?.history || answer.history
    answer.running = !!r.data?.running
    if (r.data?.progress) answer.progress = r.data.progress
  }

  async function loadAnswerStatus () {
    try {
      const r = await answerEvalReport()
      applyStatus(r)
      if (answer.running) subscribeAnswerStream()
    } catch (e) { /* 接口未部署时静默 */ }
  }

  async function startAnswer () {
    let caseIds = null
    if (answer.source === 'miss') caseIds = (overview.value?.issues?.miss || []).map(x => x.caseId).filter(Boolean)
    else if (answer.source === 'low') caseIds = (overview.value?.issues?.low || []).map(x => x.caseId).filter(Boolean)
    else if (answer.source === 'selected') caseIds = selectedCaseIds.value
    if (answer.source !== 'all' && !caseIds?.length) { message.warning('当前来源没有可用题目'); return }
    try {
      const r = await runAnswerEval(answer.count, caseIds)
      if (r.success) {
        finishHandled = false
        answer.running = true
        answer.progress = { done: 0, total: Math.min(answer.count, caseIds?.length || answer.count) }
        subscribeAnswerStream()
      } else message.error(r.msg || '启动失败')
    } catch (e) { message.error(e.message || '启动失败') }
  }

  function closeAnswerStream () {
    if (answerStream) {
      answerStream.close()
      answerStream = null
    }
  }

  async function onAnswerFinished () {
    if (finishHandled) return
    finishHandled = true
    closeAnswerStream()
    try {
      const r = await answerEvalReport()
      applyStatus(r)
      message.success('答案评测完成')
      await loadOverview()
    } catch (e) { /* 完成结果下次进入再拉 */ }
  }

  function subscribeAnswerStream () {
    if (answerStream) return
    answerStream = openTaskStream('/eval/answer/stream', {
      onEvent: async ev => {
        if (ev.type === 'ready') {
          try {
            const r = await answerEvalReport()
            applyStatus(r)
            if (!answer.running) closeAnswerStream()
          } catch (e) { /* 初始对账失败等下一次事件 */ }
        } else if (ev.type === 'eval_answer') {
          const p = ev.payload || {}
          if (p.progress) answer.progress = p.progress
          if (p.running === false) await onAnswerFinished()
        }
      }
    })
  }

  function stopAnswerPoll () { closeAnswerStream() }

  return { answer, answerColumns, answerPct, loadAnswerStatus, startAnswer, stopAnswerPoll }
}
