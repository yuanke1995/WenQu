// @ts-check
// 检索评估门禁人工豁免：只服务运行档案/总览上的「人工豁免」入口，与历史加载解耦。

import { reactive } from 'vue'
import { message } from 'ant-design-vue'
import { exemptEvalGate } from '../../api'

/**
 * @param {object} deps
 * @param {() => Promise<void>} deps.reload 豁免成功后重拉历史与总览
 * @param {any} deps.runModal 运行详情弹窗状态（同步刷新其门禁结论）
 */
export function useEvalGate({ reload, runModal }) {
  const gateModal = reactive({
    open: false, runId: /** @type {string|null} */ (null), reason: '',
    saving: false, gate: /** @type {any} */ (null)
  })

  function openGateExempt(row) {
    const id = row?.id || row?.runId
    if (!id) return
    gateModal.runId = id
    gateModal.reason = ''
    gateModal.gate = row?.gate || null
    gateModal.open = true
  }

  async function submitGateExempt() {
    const reason = gateModal.reason.trim()
    if (reason.length < 4) { message.warning('请填写至少 4 个字的豁免原因'); return }
    gateModal.saving = true
    try {
      const r = await exemptEvalGate(gateModal.runId, reason)
      if (!r.success) { message.error(r.msg || '豁免失败'); return }
      message.success('已人工豁免，门禁状态已留痕')
      gateModal.open = false
      if (runModal?.detail?.run?.id === gateModal.runId) {
        runModal.detail.run.gate = r.data
        runModal.detail.gate = r.data
      }
      await reload()
    } catch (e) { message.error(e.message || '豁免失败') }
    finally { gateModal.saving = false }
  }

  return { gateModal, openGateExempt, submitGateExempt }
}
