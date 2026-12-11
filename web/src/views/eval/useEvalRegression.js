// @ts-check
// 检索评估 P3-6「失败样本纳入回归集」：预览一次运行的失败题，确认后打「回归」标或补建用例。
// 回归集复用用例 tags（保留标签「回归」），避免为同一问题复制重复用例。

import { reactive } from 'vue'
import { message } from 'ant-design-vue'
import { previewEvalRegression, createEvalRegression } from '../../api'

/**
 * @param {object} deps
 * @param {() => Promise<void>} [deps.loadOverview] 回流后重拉总览
 * @param {(page?: number) => Promise<void>} [deps.loadCases] 回流后重拉用例
 * @param {(filter?: string) => void} [deps.openCases] 跳到用例页签并按筛选加载
 */
export function useEvalRegression ({ loadOverview, loadCases, openCases }) {
  const regression = reactive({
    open: false,
    loading: false,
    saving: false,
    error: '',
    preview: /** @type {any} */ (null),
    result: /** @type {any} */ (null),
    selected: /** @type {string[]} */ ([]),
    runId: '',
    group: '',
    caseIds: /** @type {string[]} */ ([])
  })

  async function loadPreview () {
    regression.loading = true
    regression.error = ''
    try {
      const body = {
        runId: regression.runId,
        group: regression.group || undefined,
        caseIds: regression.caseIds.length ? regression.caseIds : undefined
      }
      const r = await previewEvalRegression(body)
      if (r.success) {
        regression.preview = r.data
        regression.selected = (r.data?.items || []).filter(item => item.selectable).map(item => item.caseId)
      } else {
        regression.error = r.msg || '加载失败样本失败'
      }
    } catch (e) {
      regression.error = e?.message || '加载失败样本失败'
    } finally {
      regression.loading = false
    }
  }

  /**
   * 打开回流弹窗；caseIds 传运行结果里的 caseId，用于单条回流
   * @param {{runId?: string, group?: string, caseIds?: string[]}} [options]
   */
  async function openRegression (options = {}) {
    const { runId, group, caseIds } = options
    if (!runId) {
      message.info('先完成一次运行，再从失败样本纳入回归集')
      return
    }
    regression.open = true
    regression.preview = null
    regression.result = null
    regression.selected = []
    regression.runId = runId
    regression.group = group || ''
    regression.caseIds = (caseIds || []).filter(Boolean)
    await loadPreview()
  }

  function closeRegression () {
    if (!regression.saving) regression.open = false
  }

  /** Ant Design 表格行选择回调：只接受可处理（将新建 / 将打标）的 caseId */
  function onRegressionSelect (keys) {
    const selectable = new Set((regression.preview?.items || []).filter(item => item.selectable).map(item => item.caseId))
    regression.selected = (keys || []).filter(key => selectable.has(key))
  }

  async function submitRegression () {
    if (!regression.selected.length || regression.saving) return
    regression.saving = true
    try {
      const r = await createEvalRegression({
        runId: regression.runId,
        group: regression.group || undefined,
        caseIds: regression.selected
      })
      if (!r.success) {
        message.error(r.msg || '纳入回归集失败')
        return
      }
      regression.result = r.data
      notifyRegressionResult(r.data)
      await loadOverview?.()
      await loadCases?.(1)
      await loadPreview()
    } catch (e) {
      message.error(e?.message || '纳入回归集失败')
    } finally {
      regression.saving = false
    }
  }

  /** @param {any} data */
  function notifyRegressionResult (data) {
    const created = data?.created || 0
    const tagged = data?.tagged || 0
    const already = data?.alreadyTagged || 0
    if (created || tagged) {
      message.success(`回归集已更新：新建 ${created} 条，纳入 ${tagged} 条${already ? `，已在回归集 ${already} 条` : ''}`)
      return
    }
    message.info(already ? `所选失败题已在回归集（${already} 条）` : '没有需要处理的失败样本')
  }

  function openRegressionCases () {
    regression.open = false
    openCases?.('regression')
  }

  return { regression, openRegression, closeRegression, onRegressionSelect, submitRegression, openRegressionCases }
}
