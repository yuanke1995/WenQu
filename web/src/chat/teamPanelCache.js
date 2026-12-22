// @ts-check
// 智能体团队面板的跨重挂缓存（按账号分区）：右栏页签与成员会话来回切换会让
// TeamPanel 反复卸载重建，这里保留开关、名册/任务/消息/动态与智能体清单，
// 重挂首帧直接渲染上次数据、后台再刷新，不再先画空态再跳出来。
// 按 uid 分区并在身份变更（resetSessionStore）时整体清空，避免切账号看到上一个用户的数据。

const agentsByUid = new Map()
const enabledByUid = new Map()
const panelByUid = new Map()

const mapOf = (outer, uid) => {
  let m = outer.get(uid)
  if (!m) { m = new Map(); outer.set(uid, m) }
  return m
}

const toArr = r => (Array.isArray(r && r.data) ? r.data : (Array.isArray(r) ? r : []))

export function getCachedAgents (uid) {
  const slot = agentsByUid.get(uid)
  return slot ? slot.list : []
}

/**
 * 拉智能体清单（含 icon）：/agent/list（含全部 + icon），无管理权限回退可咨询列表。
 * 同账号并发调用共享同一个在途请求，结果按账号缓存。
 */
export function loadAgentsShared (uid, { listAgents, listConsultable }) {
  let slot = agentsByUid.get(uid)
  if (!slot) { slot = { list: [], promise: null }; agentsByUid.set(uid, slot) }
  if (slot.list.length) return Promise.resolve(slot.list)
  if (!slot.promise) {
    slot.promise = (async () => {
      try {
        const arr = toArr(await listAgents())
        if (arr.length) { slot.list = arr; return arr }
      } catch (e) { /* 无管理权限则回退可咨询列表 */ }
      try {
        const arr2 = toArr(await listConsultable())
        if (arr2.length) { slot.list = arr2; return arr2 }
      } catch (e2) { /* 无权限则回退机器人图标 */ }
      return []
    })().finally(() => { slot.promise = null })
  }
  return slot.promise
}

export function getEnabled (uid, sid) {
  const m = enabledByUid.get(uid)
  return m ? m.get(sid) : undefined
}

export function setEnabled (uid, sid, value) {
  mapOf(enabledByUid, uid).set(sid, !!value)
}

export function getPanel (uid, sid) {
  const m = panelByUid.get(uid)
  return m ? m.get(sid) : undefined
}

export function setPanel (uid, sid, data) {
  mapOf(panelByUid, uid).set(sid, data)
}

export function resetTeamPanelCache () {
  agentsByUid.clear()
  enabledByUid.clear()
  panelByUid.clear()
}