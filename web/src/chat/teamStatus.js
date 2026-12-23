// @ts-check
// 智能体团队状态词与时间格式的单一真相源：面板、任务条、成员抽屉、DAG 画布共用一份。

/** 成员状态展示词：WAITING 视为执行中（等待审批/外部输入的那一类），与 RUNNING 同样算忙碌。 */
const MEMBER_STATE = {
  RUNNING: { label: '执行中', cls: 'run', busy: true },
  WAITING: { label: '执行中', cls: 'wait', busy: true },
  IDLE: { label: '空闲', cls: '', busy: false },
  SUSPENDED: { label: '已暂停', cls: 'susp', busy: false },
  STOPPED: { label: '已停止', cls: 'stop', busy: false },
  OFFLINE: { label: '离线', cls: 'off', busy: false }
}

/** @param {string} s */
export function memberStateLabel (s) {
  return (MEMBER_STATE[s] && MEMBER_STATE[s].label) || '空闲'
}
/** @param {string} s */
export function memberStateClass (s) {
  return (MEMBER_STATE[s] && MEMBER_STATE[s].cls) || ''
}
/** @param {string} s */
export function memberIsBusy (s) {
  return !!(MEMBER_STATE[s] && MEMBER_STATE[s].busy)
}

const TASK_STATE = {
  PENDING: { label: '待前置', cls: '', bar: 'wait' },
  READY: { label: '可认领', cls: 'ready', bar: 'ready' },
  IN_PROGRESS: { label: '执行中', cls: 'prog', bar: 'prog' },
  COMPLETED: { label: '完成', cls: 'done', bar: 'done' },
  FAILED: { label: '失败', cls: 'fail', bar: 'fail' },
  CANCELLED: { label: '已取消', cls: '', bar: 'wait' }
}

/** @param {string} s */
export function taskStateLabel (s) {
  return (TASK_STATE[s] && TASK_STATE[s].label) || s || '待前置'
}
/** @param {string} s */
export function taskStateClass (s) {
  return (TASK_STATE[s] && TASK_STATE[s].cls) || ''
}
/** 进度条/流程圆点色：done / prog / ready / fail / wait */
export function taskStateBarClass (s) {
  return (TASK_STATE[s] && TASK_STATE[s].bar) || 'wait'
}

const EVENT_LABEL = {
  created: '创建任务', depended: '登记依赖', ready: '进入就绪', blocked: '等待前置',
  claimed: '认领', assigned: '指派', unclaimed: '取消认领', completed: '完成',
  failed: '失败', cancelled: '取消'
}
/** @param {string} kind */
export function eventLabel (kind) {
  return EVENT_LABEL[kind] || kind || '更新'
}

/**
 * 相对时间：输入 'yyyy-MM-dd HH:mm:ss' 字符串或毫秒时间戳；解析失败返回空串。
 * @param {string|number|null|undefined} at
 */
export function relTime (at) {
  if (at === null || at === undefined || at === '') return ''
  let t = 0
  if (typeof at === 'number') {
    t = at
  } else {
    t = Date.parse(String(at).replace(' ', 'T'))
  }
  if (!Number.isFinite(t) || t <= 0) return ''
  const s = Math.max(0, Math.floor((Date.now() - t) / 1000))
  if (s < 60) return '刚刚'
  if (s < 3600) return `${Math.floor(s / 60)} 分钟前`
  if (s < 86400) return `${Math.floor(s / 3600)} 小时前`
  return `${Math.floor(s / 86400)} 天前`
}

export const AVATAR_CLASSES = ['av-purple', 'av-orange', 'av-blue', 'av-pink', 'av-teal']
/** @param {number} i */
export function avatarClass (i) {
  const n = Number.isFinite(i) ? i : 0
  return AVATAR_CLASSES[((n % AVATAR_CLASSES.length) + AVATAR_CLASSES.length) % AVATAR_CLASSES.length]
}

/** 输入框团队 chip 是否展示：仅显式开启（/team、面板）时展示；聊天意图静默开启不展示。 */
export function teamChipVisible (st) {
  return !!(st && st.ready && st.chip)
}
