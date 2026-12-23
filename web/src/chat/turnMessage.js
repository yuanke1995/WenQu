// @ts-check
// 本轮 AI 气泡构造与 turnId 定位（从 useChatEngine 抽出）。
import { reactive } from 'vue'

/**
 * 恢复出来的卡片挂到哪条气泡——按记录带的 turnId 认（一问一答共用一个 id，与 c_ai_message 同源）。
 * 挂「这台设备手上的那一轮」会让更早一轮的待决卡挂到最新的气泡上：
 * 用户答的是上一轮的题，屏幕上指的却是这一轮，裁决送得回去但看着是错的。
 */
export function msgByTurnOf (list, turnId) {
  if (!turnId) return null
  const rows = list || []
  for (let i = rows.length - 1; i >= 0; i--) {
    const m = rows[i]
    if (m && (m.role === 'ai' || m.role === 'assistant') && m.turnId === turnId) return m
  }
  return null
}

/** 建（或复用被替换的）本轮 AI 气泡：接流时沿用原起表点，避免数字跳回 0。 */
export function makeTurnMessage (replaceMsg, resume, agentId, turnAgentName) {
  const fresh = { role: 'ai', content: '', images: [], sources: [], related: [], degradations: [],
    warnMsg: '', loading: true, retrying: false, thinking: '', thinkLoading: false, time: Date.now(),
    turnClockFromServer: false, turnMs: 0, humanWaitMs: 0, artifacts: [], toolCalls: [], skillHits: [],
    plan: null, planCard: null, timeline: [], errorCard: null, model: '', goalWaiting: false,
    agentId: agentId || '', agentName: turnAgentName }
  const heldStartAt = resume && replaceMsg ? Number(replaceMsg.time) || 0 : 0
  const msg = replaceMsg ? Object.assign(replaceMsg, fresh, { messageId: null, fb: null }) : reactive(fresh)
  if (heldStartAt) msg.time = heldStartAt
  return msg
}
