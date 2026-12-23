// @ts-check
// 团队收件箱队列投影的纯函数口径（组件与单测共用）：kind/status 文案、按成员/lead 过滤、可见项。

/** @typedef {{ id: string, memberSessionId?: string, memberName?: string, kind?: string, sender?: string,
 *   textPreview?: string, status?: string, createdAt?: number, appliedAt?: number, turnId?: string,
 *   attempts?: number, lastError?: string }} InboxItem */

export const INBOX_KIND = Object.freeze({
  SPAWN: ['入队', 'spawn'],
  ASSIGN: ['新任务', 'assign'],
  MESSAGE: ['成员消息', 'message'],
  BROADCAST: ['广播', 'broadcast'],
  TASK_SETTLED: ['任务结果', 'settled'],
  PANEL: ['面板消息', 'panel']
})

export const INBOX_STATUS = Object.freeze({
  QUEUED: '排队中',
  APPLIED: '本轮已读',
  DROPPED: '已取消',
  FAILED: '投递失败'
})

/** @param {string} k */
export const inboxKindLabel = k => (INBOX_KIND[k] || INBOX_KIND.MESSAGE)[0]
/** @param {string} k */
export const inboxKindClass = k => (INBOX_KIND[k] || INBOX_KIND.MESSAGE)[1]
/** @param {string} s */
export const inboxStatusLabel = s => INBOX_STATUS[s] || s || '排队中'
/** @param {string} s */
export const inboxStatusClass = s => String(s || 'QUEUED').toLowerCase()

/** @param {InboxItem[]} items */
export const inboxQueued = items => (Array.isArray(items) ? items : []).filter(i => i && i.status === 'QUEUED')
/** @param {InboxItem[]} items */
export const inboxApplied = items => (Array.isArray(items) ? items : []).filter(i => i && i.status === 'APPLIED')

/** @param {InboxItem[]} items @param {string} sid */
export const inboxForMember = (items, sid) =>
  (Array.isArray(items) ? items : []).filter(i => i && i.memberSessionId === sid)

/** lead 自己的待处理：根会话目标 / memberName=lead。 @param {InboxItem[]} items */
export const inboxForLead = items =>
  (Array.isArray(items) ? items : []).filter(i => i && (i.memberName === 'lead' || i.memberSessionId === '__root__'))

/** 队列条可见项：默认只看排队中，勾选「显示已读」后把已读历史并到后面。 @param {InboxItem[]} items @param {boolean} showApplied */
export const inboxVisible = (items, showApplied) =>
  showApplied ? [...inboxQueued(items), ...inboxApplied(items)] : inboxQueued(items)

/** epoch 毫秒 → HH:mm:ss；0/非法返回空串。 @param {number} ms */
export const inboxTime = ms => {
  const n = Number(ms) || 0
  if (!n) return ''
  const d = new Date(n)
  const p = v => String(v).padStart(2, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}
