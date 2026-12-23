// @ts-check
// 团队数据 → 面板视图模型的纯函数（不依赖 Vue / 网络，可直接单测）。
import { memberIsBusy, memberStateLabel, taskStateLabel, taskStateBarClass, relTime, eventLabel } from './teamStatus.js'

/** @param {any} m */
export function displayNameOf (m) {
  if (!m) return '成员'
  const raw = [m.name, m.memberName, m.agentName].find(x => x && x !== m.sessionId) || ''
  const s = String(raw).trim()
  if (!s) return '成员'
  return s.includes('/') ? s.slice(s.lastIndexOf('/') + 1) : s
}

/** @param {any} m */
export function memberKeys (m) {
  return [m && m.memberName, m && m.name, m && m.agentName].filter(Boolean)
}

/** @param {any} m @param {any[]} agents */
export function agentOfMember (m, agents) {
  if (!m || !Array.isArray(agents) || !agents.length) return null
  return agents.find(a => a && a.id === m.agentId) ||
    agents.find(a => a && (a.name === m.agentName || a.name === m.name)) || null
}

/** 成员头像可用的智能体：仅当智能体配有自己的图标（非问渠品牌标）时返回，否则 null 走首字兜底。 */
export function avatarAgentOfMember (m, agents) {
  const a = agentOfMember(m, agents)
  if (!a) return null
  const icon = String(a.icon || '').trim()
  return icon && icon !== 'wenqu' ? a : null
}

/** 成员绑定的智能体显示名（与成员名重复时返回空串）。 */
export function agentLabelOf (m) {
  const name = m && m.agentName
  if (!name || name === displayNameOf(m)) return ''
  return name
}

/** @param {any} m @param {any[]} pending */
export function pendingOfMember (m, pending) {
  if (!m || !Array.isArray(pending)) return []
  return pending.filter(p => p && p.memberSessionId === m.sessionId)
}

/** @param {any} m @param {{ nodes?: any[] }|null} tasks */
export function currentTaskOf (m, tasks) {
  const nodes = (tasks && tasks.nodes) || []
  const keys = new Set(memberKeys(m))
  const owned = nodes.filter(n => n && n.ownerName && keys.has(n.ownerName))
  return owned.find(n => n.state === 'IN_PROGRESS') || owned.find(n => n.state === 'READY') || null
}

/** 最近完成的任务（成员空闲时副行提示用）。 */
export function lastDoneTaskOf (m, tasks) {
  const nodes = (tasks && tasks.nodes) || []
  const keys = new Set(memberKeys(m))
  return nodes.filter(n => n && n.ownerName && keys.has(n.ownerName) && n.state === 'COMPLETED').pop() || null
}

/** @param {string} taskId @param {any[]} feed */
export function latestEventForTask (taskId, feed) {
  if (!Array.isArray(feed)) return null
  return feed.find(it => it && it.kind === 'task' && it.taskId === taskId) || null
}

/** 根会话任务条 + 进度 hero 用的汇总。 */
export function teamSummary (members, tasks, pending) {
  const list = Array.isArray(members) ? members : []
  const nodes = (tasks && tasks.nodes) || []
  const count = state => list.filter(m => m && m.state === state).length
  return {
    memberCount: list.length,
    busy: list.filter(m => m && memberIsBusy(m.state)).length,
    idle: count('IDLE'),
    suspended: count('SUSPENDED'),
    stopped: count('STOPPED'),
    offline: count('OFFLINE'),
    pending: Array.isArray(pending) ? pending.length : 0,
    total: nodes.length,
    done: nodes.filter(n => n && n.state === 'COMPLETED').length,
    segments: nodes.map(n => taskStateBarClass(n.state))
  }
}

/** 状态汇总行：只列非零项，不再混写「空闲/离线」。 */
export function statusSummary (members) {
  const list = Array.isArray(members) ? members : []
  const busy = list.filter(m => m && memberIsBusy(m.state)).length
  const parts = []
  if (busy) parts.push(`${busy} 执行中`)
  const idle = list.filter(m => m && m.state === 'IDLE').length
  if (idle) parts.push(`${idle} 空闲`)
  const suspended = list.filter(m => m && m.state === 'SUSPENDED').length
  if (suspended) parts.push(`${suspended} 已暂停`)
  const stopped = list.filter(m => m && m.state === 'STOPPED').length
  if (stopped) parts.push(`${stopped} 已停止`)
  const offline = list.filter(m => m && m.state === 'OFFLINE').length
  if (offline) parts.push(`${offline} 离线`)
  return parts.join(' · ') || '暂无成员'
}

/** 总览「正在发生」：忙碌或有待确认的成员。 */
export function buildWorkItems (members, tasks, pending, feed) {
  const list = Array.isArray(members) ? members : []
  return list
    .map(m => {
      const pend = pendingOfMember(m, pending)
      const task = currentTaskOf(m, tasks)
      if (!memberIsBusy(m.state) && !pend.length) return null
      const ev = task ? latestEventForTask(task.id, feed) : null
      const step = pend.length
        ? `等待确认：${pend[0].label || pend[0].tool || '工具调用'}`
        : (ev && ev.detail ? ev.detail : (task ? taskStateLabel(task.state) : memberStateLabel(m.state)))
      const at = pend.length && pend[0].createdAt ? pend[0].createdAt : (ev && ev.at ? ev.at : '')
      return {
        member: m,
        pending: pend,
        task,
        title: task ? task.subject : (m.role || displayNameOf(m)),
        step,
        at,
        timeText: at ? relTime(at) : '',
        kind: pend.length ? 'wait' : 'run'
      }
    })
    .filter(Boolean)
}

/** 任务流程行：保持任务板创建顺序，附带负责人与最近事件。 */
export function buildTaskFlow (tasks, members, feed) {
  const nodes = (tasks && tasks.nodes) || []
  const list = Array.isArray(members) ? members : []
  return nodes.map(n => {
    const ev = latestEventForTask(n.id, feed)
    const owner = list.find(m => memberKeys(m).includes(n.ownerName)) || null
    return {
      node: n,
      owner,
      stateLabel: taskStateLabel(n.state),
      bar: taskStateBarClass(n.state),
      eventText: ev && ev.detail ? ev.detail : (ev ? eventLabel(ev.ekind) : '')
    }
  })
}

/** 动态条目统一形状（后端已合并；这里补展示名与时间文本）。 */
export function feedDisplayItems (feed) {
  const list = Array.isArray(feed) ? feed : []
  return list.map((it, i) => ({
    key: `${it.kind || 'x'}-${it.taskId || it.from || 'e'}-${it.at || ''}-${i}`,
    kind: it.kind === 'task' ? 'task' : 'msg',
    tag: it.kind === 'task' ? '任务' : '消息',
    title: it.kind === 'task'
      ? `${it.subject || it.taskId || '任务'}${it.ekind ? ' · ' + eventLabel(it.ekind) : ''}`
      : `${it.from || '成员'} → ${it.to || '成员'}`,
    text: it.kind === 'task' ? (it.detail || '') : (it.text || ''),
    at: it.at || '',
    timeText: relTime(it.at),
    item: it
  }))
}

/** @param {any} m */
export function initialOf (m) {
  const name = displayNameOf(m)
  return name ? name.slice(0, 1).toUpperCase() : '员'
}
