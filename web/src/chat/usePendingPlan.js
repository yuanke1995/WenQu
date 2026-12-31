// @ts-check
// 待批准的计划卡（从 useChatEngine 抽出）。
// 倒着找最后一条还挂着 pending/revising 计划的助手消息；等待不设时限，无倒计时心跳。
import { computed } from 'vue'

export const usePendingPlan = ({ messages }) => {

/**
 * 待批准的计划卡（两端共用，与提问面板同判据）：倒着找最后一条还挂着 pending 计划的助手消息。
 * <p>计划数据两端都拿得到（hydratePendingPlans 在引擎内），派生放在这里两端共用同一份，
 * 不会出现「卡片在 messages 里、界面上一个字都没有」。
 */
const pendingPlan = computed(() => {
  const list = messages.value
  for (let i = list.length - 1; i >= 0; i--) {
    const m = list[i]
    // 退回重出期间（revising）也必须继续算「待确认」：否则底部确认栏会在升版途中消失，
    // 打字框冒出来，用户可能在模型重做计划的同一轮里又发一条新消息
    if (m && m.role === 'ai' && m.planCard && (m.planCard.status === 'pending' || m.planCard.revising)) return m
  }
  return null
})
const curPlanCard = computed(() => pendingPlan.value?.planCard || null)
// 等待不设时限：永不过期、无倒计时文本（保留导出名避免模板与对账大改）
const planExpired = computed(() => false)
const planCountdownText = computed(() => '')
  return { pendingPlan, curPlanCard, planExpired, planCountdownText }
}
