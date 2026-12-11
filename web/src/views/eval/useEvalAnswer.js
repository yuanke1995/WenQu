// @ts-check
// 检索评估「答案质量」域：启动答案级评测、轮询进度与最近报告。
// 从 useEvalHistory 抽出，保证历史域本体不因轮询细节继续膨胀。

import { computed, reactive } from 'vue'
import { message } from 'ant-design-vue'
import { runAnswerEval, answerEvalReport } from '../../api'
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
  let answerTimer = null

  const answerColumns = ANSWER_COLUMNS
  const answerPct = computed(() => answer.progress.total
    ? Math.round(answer.progress.done / answer.progress.total * 100) : 0)

  async function loadAnswerStatus() {
    try {
      const r = await answerEvalReport()
      if (r.success) {
        answer.report = r.data?.report || null
        answer.history = r.data?.history || []
        answer.running = !!r.data?.running
        if (r.data?.progress) answer.progress = r.data.progress
        if (answer.running) startAnswerPoll()
      }
    } catch (e) { /* 接口未部署时静默 */ }
  }

  async function startAnswer() {
    let caseIds = null
    if (answer.source === 'miss') caseIds = (overview.value?.issues?.miss || []).map(x => x.caseId).filter(Boolean)
    else if (answer.source === 'low') caseIds = (overview.value?.issues?.low || []).map(x => x.caseId).filter(Boolean)
    else if (answer.source === 'selected') caseIds = selectedCaseIds.value
    if (answer.source !== 'all' && !caseIds?.length) { message.warning('当前来源没有可用题目'); return }
    try {
      const r = await runAnswerEval(answer.count, caseIds)
      if (r.success) {
        answer.running = true
        answer.progress = { done: 0, total: Math.min(answer.count, caseIds?.length || answer.count) }
        startAnswerPoll()
      } else message.error(r.msg || '启动失败')
    } catch (e) { message.error(e.message || '启动失败') }
  }

  function startAnswerPoll() {
    stopAnswerPoll()
    answerTimer = setInterval(async () => {
      try {
        const r = await answerEvalReport()
        if (!r.success) return
        if (r.data?.progress) answer.progress = r.data.progress
        answer.report = r.data?.report || answer.report
        answer.history = r.data?.history || answer.history
        answer.running = !!r.data?.running
        if (!answer.running) {
          stopAnswerPoll()
          message.success('答案评测完成')
          await loadOverview()
        }
      } catch (e) { /* 下次再试 */ }
    }, 3000)
  }

  function stopAnswerPoll() { if (answerTimer) { clearInterval(answerTimer); answerTimer = null } }

  return { answer, answerColumns, answerPct, loadAnswerStatus, startAnswer, stopAnswerPoll }
}
