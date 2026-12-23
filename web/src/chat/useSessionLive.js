// @ts-check
// 会话级推送接入：页面打开期间保持一条 /session/{sid}/live 连接。
// snapshot 做对账（running/resync），turn_started → /chat/resume 接流，turn_finished → 历史兜底，
// team_* → 团队面板即时刷新；彻底移除定时探测。
import { watch, onUnmounted } from 'vue'
import { createSessionLiveStream } from './sessionLive.js'
import { BASE, authHeaders, authToken, raiseUnauthorized } from '../api/http.js'

/** @param {any} opts */
export function useSessionLive ({ currentSessionId, chatStreams, attachRunningTurn, reloadHistory, onTeamEvent, onTeamRefresh, onGoalState }) {
  let stream = null
  let reloadTimer = 0
  const parseSnap = content => {
    try { return typeof content === 'string' ? JSON.parse(content) : content } catch (e) { return null }
  }
  const scheduleReload = sid => {
    if (reloadTimer) return
    reloadTimer = setTimeout(() => {
      reloadTimer = 0
      if (currentSessionId.value !== sid || chatStreams.has(sid)) return
      try { Promise.resolve(reloadHistory(sid)).catch(() => {}) } catch (e) { /* 下次事件再对账 */ }
    }, 160)
  }
  const attach = sid => {
    if (chatStreams.has(sid)) return
    try { Promise.resolve(attachRunningTurn(sid)).catch(() => {}) } catch (e) { /* 探测失败由服务端事件/重连兜底 */ }
  }
  const handle = (sid, frame) => {
    if (currentSessionId.value !== sid) return
    const type = String(frame.type || '')
    if (type === 'snapshot') {
      const snap = parseSnap(frame.content)
      if (onTeamRefresh) onTeamRefresh(sid)
      if (snap && snap.running) attach(sid)
      if (snap && snap.resync) scheduleReload(sid)
      return
    }
    if (type.startsWith('team_')) {
      if (onTeamEvent) onTeamEvent(sid)
      return
    }
    if (type === 'goal_state') {
      const doc = parseSnap(frame.content)
      if (onGoalState) onGoalState(sid, doc)
      return
    }
    if (type === 'turn_started') { attach(sid); return }
    if (type === 'turn_finished') { scheduleReload(sid) }
  }
  const stop = () => {
    if (stream) { stream.stop(); stream = null }
    if (reloadTimer) { clearTimeout(reloadTimer); reloadTimer = 0 }
  }
  const startFor = sid => {
    stop()
    if (!sid) return
    stream = createSessionLiveStream({
      sid, baseUrl: BASE, authHeaders, authToken, raiseUnauthorized,
      onFrame: frame => handle(sid, frame)
    })
    stream.start()
  }
  watch(currentSessionId, sid => startFor(sid || ''), { immediate: true })
  const onVisible = () => {
    if (typeof document !== 'undefined' && document.visibilityState === 'visible' && stream) stream.kick()
  }
  const onOnline = () => { if (stream) stream.kick() }
  if (typeof window !== 'undefined') {
    window.addEventListener('online', onOnline)
    document.addEventListener('visibilitychange', onVisible)
  }
  onUnmounted(() => {
    stop()
    if (typeof window !== 'undefined') {
      window.removeEventListener('online', onOnline)
      document.removeEventListener('visibilitychange', onVisible)
    }
  })
}
