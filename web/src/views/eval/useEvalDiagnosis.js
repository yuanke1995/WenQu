// @ts-check
// 诊断台抽屉：按「用例 → 最近一次运行 → 该题逐题结果」取数，只做展示态管理。

import { reactive } from 'vue'
import { message } from 'ant-design-vue'
import { getEvalRun, getEvalRunResults } from '../../api'
import { pickCaseResult } from './evalDiagnosis'

/**
 * @param {object} deps
 * @param {any} deps.overview 总览数据 ref（提供 lastRun）
 */
export function useEvalDiagnosis ({ overview }) {
  const diagnosis = reactive({
    open: false,
    loading: false,
    record: /** @type {any} */ (null),
    result: /** @type {any} */ (null),
    run: /** @type {any} */ (null),
    group: /** @type {any} */ (null)
  })

  /**
   * @param {any} record 用例行（含 expectedTitles / qrels）
   */
  async function openDiagnosis (record) {
    diagnosis.open = true
    diagnosis.record = record
    diagnosis.result = null
    diagnosis.run = null
    diagnosis.group = null
    const run = overview.value?.lastRun
    if (!run?.id) {
      message.info('还没有运行记录，先跑一次体检或实验')
      return
    }
    diagnosis.loading = true
    try {
      const detail = await getEvalRun(run.id)
      const group = detail.data?.groups?.[0]?.name
      diagnosis.group = group
      const rowsRes = await getEvalRunResults(run.id, group, 1, 500)
      diagnosis.run = detail.data?.run || run
      diagnosis.result = pickCaseResult(rowsRes.data?.rows, record)
      if (!diagnosis.result) {
        message.info('最近一次运行没有这条题的逐题结果（可能未勾选或不可运行）')
      }
    } catch (e) {
      message.error(e?.message || '加载诊断失败')
    } finally {
      diagnosis.loading = false
    }
  }

  function closeDiagnosis () {
    diagnosis.open = false
  }

  return { diagnosis, openDiagnosis, closeDiagnosis }
}
