// @ts-check
// 会话行「还背着后台进程」标记（从 views/store.js 抽出）：事件/聚焦/回前台刷新，无定时轮询。
import { shallowReactive } from 'vue'
import { listLiveSessionProcs } from '../api'
import { EVENTS } from '../utils/events.js'

export const procSessions = shallowReactive(new Map())

let procInFlight = false
let procListenersBound = false

/** 扫一遍两路来源（活着的沙盒 + 在线执行器），把「谁还背着进程」刷进 procSessions。 */
export async function refreshProcBadges () {
  if (procInFlight) return
  procInFlight = true
  try {
    const r = await listLiveSessionProcs()
    const sessions = (r && r.data && r.data.sessions) || {}
    if (r && r.data && r.data.partial) {
      for (const [sid, n] of Object.entries(sessions)) procSessions.set(sid, n)
    } else {
      for (const sid of [...procSessions.keys()]) if (!(sid in sessions)) procSessions.delete(sid)
      for (const [sid, n] of Object.entries(sessions)) procSessions.set(sid, n)
    }
  } catch (e) {
    // 拉不到就留着上一次的结果：软提示，权威在右栏「后台进程」卡
  } finally {
    procInFlight = false
  }
}

const onProcVisibility = () => { if (!document.hidden) refreshProcBadges() }
const onProcFocus = () => refreshProcBadges()
const onProcSandboxRan = () => refreshProcBadges()

export function startProcBadgePoll () {
  if (procListenersBound) return
  procListenersBound = true
  document.addEventListener('visibilitychange', onProcVisibility)
  window.addEventListener('focus', onProcFocus)
  window.addEventListener(EVENTS.SANDBOX_RAN, onProcSandboxRan)
  refreshProcBadges()
}

export function stopProcBadgePoll () {
  if (!procListenersBound) return
  procListenersBound = false
  document.removeEventListener('visibilitychange', onProcVisibility)
  window.removeEventListener('focus', onProcFocus)
  window.removeEventListener(EVENTS.SANDBOX_RAN, onProcSandboxRan)
}
