// @ts-check
// 智能体团队前端数据层：按会话缓存 enabled/members/tasks/pending/feed，统一加载、轮询、
// wq:team-event 去抖重拉与成员抽屉状态；团队任务条、右栏指挥台、成员抽屉共用这一份。
import { reactive, watch, onMounted, onUnmounted, unref } from 'vue'
import { EVENTS } from '../utils/events.js'
import * as api from '../api'
import { uidSync } from '../utils/auth'
import { setEnabled as cacheEnabled } from './teamPanelCache'

const states = reactive({})
const watchers = new Map()
const loadingPromises = new Map()
let reloadTimer = null
let listenersBound = false

/** @param {string} sid */
export function teamStateOf (sid) {
  if (!sid) return null
  if (!states[sid]) {
    states[sid] = {
      enabled: false, chip: false, ready: false, loading: false, loaded: false, at: 0,
      members: [], tasks: { nodes: [], edges: [] }, pending: [], feed: [], inbox: [],
      inboxQueued: 0, inboxError: '', error: ''
    }
  }
  return states[sid]
}

/** 成员抽屉（全局单例）：rootId + 当前成员会话。 */
export const teamDrawer = reactive({
  open: false, rootId: '', memberSessionId: ''
})

/** 收件箱投影落地：成功替换 items/queued，失败只记错误、保留上次投影。 */
function applyInboxResult (st, inbox) {
  if (!inbox) return
  if (inbox.ok) {
    const d = inbox.data || {}
    st.inbox = Array.isArray(d.items) ? d.items : []
    st.inboxQueued = Number(d.queued) || st.inbox.filter(i => i.status === 'QUEUED').length
    st.inboxError = ''
  } else {
    st.inboxError = (inbox.error && inbox.error.message) || '收件箱加载失败'
  }
}

/** @param {string} sid */
export async function loadTeam (sid, { force = false } = {}) {
  if (!sid) return null
  const st = teamStateOf(sid)
  const now = Date.now()
  if (!force && st.loaded && now - st.at < 1500) return st
  if (loadingPromises.has(sid)) return loadingPromises.get(sid)
  const p = (async () => {
    st.loading = true
    try {
      const on = await api.getTeamEnabled(sid)
      st.enabled = !!(on && on.enabled)
      st.chip = !!(on && on.enabled && on.chip)
      st.ready = true
      cacheEnabled(uidSync(), sid, st.enabled)
      if (!st.enabled) {
        st.chip = false
        st.members = []
        st.tasks = { nodes: [], edges: [] }
        st.pending = []
        st.feed = []
        st.inbox = []
        st.inboxQueued = 0
        st.inboxError = ''
        st.loaded = true
        st.at = Date.now()
        return st
      }
      const [members, tasks, pending, feed, inbox] = await Promise.all([
        api.getTeamMembers(sid).catch(() => st.members || []),
        api.getTeamTasks(sid).catch(() => st.tasks || { nodes: [], edges: [] }),
        api.getTeamPending(sid).catch(() => st.pending || []),
        api.getTeamFeed(sid).catch(() => st.feed || []),
        api.getTeamInbox(sid).then(r => ({ ok: true, data: r, error: '' })).catch(e => ({ ok: false, data: null, error: e }))
      ])
      st.members = Array.isArray(members) ? members : []
      st.tasks = tasks && Array.isArray(tasks.nodes) ? tasks : { nodes: [], edges: [] }
      st.pending = Array.isArray(pending) ? pending : []
      st.feed = Array.isArray(feed) ? feed : []
      applyInboxResult(st, inbox)
      st.loaded = true
      st.at = Date.now()
      st.error = ''
    } catch (e) {
      st.error = e && e.message ? e.message : '团队信息加载失败'
    } finally {
      st.loading = false
    }
    return st
  })()
  loadingPromises.set(sid, p)
  try {
    return await p
  } finally {
    loadingPromises.delete(sid)
  }
}

/** 打开/关闭团队开关（乐观更新 + 重拉）。 */
export async function toggleTeam (sid, enabled) {
  await api.setTeamEnabled(sid, enabled)
  const st = teamStateOf(sid)
  if (st) {
    st.enabled = enabled
    st.chip = enabled
    st.ready = true
    cacheEnabled(uidSync(), sid, enabled)
  }
  await loadTeam(sid, { force: true })
  try { window.dispatchEvent(new CustomEvent(EVENTS.TEAM)) } catch (e) { /* 无 window 时忽略 */ }
}

/** @param {string} rootId @param {any} member @param {string} text */
export async function sendTeamMsg (rootId, member, text) {
  const to = (member && (member.memberName || member.name)) || ''
  if (!rootId || !to || !text || !String(text).trim()) return false
  const res = await api.sendTeamMessage(rootId, to, String(text).trim())
  await loadTeam(rootId, { force: true })
  return !!(res && res.delivered !== false)
}

/** @param {string} rootId @param {string} memberSessionId */
export async function interruptTeamMember (rootId, memberSessionId) {
  await api.interruptTeamMember(rootId, memberSessionId)
  await loadTeam(rootId, { force: true })
}

/** 取消一条仍在排队的收件箱项（已读项不可撤回；成功后重拉队列投影）。 */
export async function dropInboxItem (rootId, itemId) {
  if (!rootId || !itemId) return false
  const ok = await api.dropTeamInboxItem(rootId, itemId)
  if (ok) await loadTeam(rootId, { force: true })
  return !!ok
}

/** @param {string} rootId @param {string} memberSessionId */
export function openMemberDrawer (rootId, memberSessionId) {
  if (!rootId || !memberSessionId) return
  teamDrawer.rootId = rootId
  teamDrawer.memberSessionId = memberSessionId
  teamDrawer.open = true
  loadTeam(rootId)
}

export function closeMemberDrawer () {
  teamDrawer.open = false
}

/** 账号切换时清空（store.js 的 resetSessionStore 调用）。 */
export function resetTeamStore () {
  Object.keys(states).forEach(k => { delete states[k] })
  teamDrawer.open = false
  teamDrawer.rootId = ''
  teamDrawer.memberSessionId = ''
  watchers.clear()
}

function scheduleReloadAll () {
  if (reloadTimer) return
  reloadTimer = setTimeout(() => {
    reloadTimer = null
    for (const sid of watchers.keys()) loadTeam(sid, { force: true })
  }, 400)
}

function ensureListeners () {
  if (listenersBound || typeof window === 'undefined') return
  listenersBound = true
  window.addEventListener(EVENTS.TEAM, scheduleReloadAll)
  window.addEventListener('focus', scheduleReloadAll)
  if (typeof document !== 'undefined') {
    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'visible') scheduleReloadAll()
    })
  }
}

/**
 * 组件订阅某会话的团队状态：首挂加载 + 团队事件/聚焦/可见性去抖刷新（由会话级推送事件驱动，无定时轮询）。
 * @param {import('vue').Ref<string>|import('vue').ComputedRef<string>} sidRef
 */
export function useTeamSync (sidRef) {
  let watched = ''
  const attach = sid => {
    if (watched === sid) return
    if (watched && watchers.has(watched)) {
      const n = (watchers.get(watched) || 1) - 1
      if (n <= 0) watchers.delete(watched)
      else watchers.set(watched, n)
    }
    watched = sid || ''
    if (watched) {
      watchers.set(watched, (watchers.get(watched) || 0) + 1)
      ensureListeners()
      loadTeam(watched)
    }
  }
  watch(sidRef, v => attach(v || ''), { immediate: true })
  onMounted(() => { if (!watched && unref(sidRef)) attach(unref(sidRef)) })
  onUnmounted(() => { attach('') })
  return { teamStateOf, loadTeam }
}
