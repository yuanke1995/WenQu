// @ts-check
// 审批卡清理（从 useChatEngine 抽出）：等待不设时限，不再有倒计时秒针。
// 提供「清地址栏 approval 参数」与「撤掉屏上同一张卡」两个收尾动作。
import { ref } from 'vue'

export const useApprovalClock = ({ messages, route, router, hooks }) => {
  const approvalNow = ref(0)
  const approvalLeftSecOf = () => 0

  /** 清掉地址栏的 approval 参数（刷新不再把已经处理过/失效的卡再恢复一遍） */
  const clearApprovalQuery = approvalId => {
    if (String(route.query.approval || '') !== String(approvalId)) return
    const q = { ...route.query }
    delete q.approval
    router.replace({ path: hooks.chatPath, query: q }).catch(() => {})
  }

  /** 撤掉屏上同一张（另一页签已裁决/已超时）：别留两颗点了只会报错的按钮 */
  const clearApprovalCard = approvalId => {
    let changed = false
    for (const m of messages.value) {
      if (!m || !Array.isArray(m.approvals)) continue
      const next = m.approvals.filter(a => !a || String(a.id) !== String(approvalId))
      if (next.length !== m.approvals.length) {
        m.approvals = next
        changed = true
      }
    }
    if (changed) hooks.scrollSoft?.()
  }

  return { approvalNow, approvalLeftSecOf, clearApprovalQuery, clearApprovalCard }
}
