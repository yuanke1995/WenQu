// @ts-check
// 计划/步骤/咨询等状态字面量的集中常量（避免各模块各写一份字符串漂移）。
export const PLAN_STATUS = Object.freeze({
  PENDING: 'pending',
  APPROVED: 'approved',
  REJECTED: 'rejected',
  SUPERSEDED: 'superseded'
})

export const STEP_STATUS = Object.freeze({
  WAIT: 'wait',
  DOING: 'doing',
  DONE: 'done',
  FAILED: 'failed'
})

export const TURN_STATUS = Object.freeze({
  DONE: 'done',
  ERROR: 'error'
})
