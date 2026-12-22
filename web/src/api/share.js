// @ts-check
// 智能体公开分享（发布管理 + 游客通道 SSE）
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { BASE, request } from './http.js'
import { dispatchChatEvent, makeSeqGuard, parseChatEvent } from './sse.js'

// ==================== 智能体公开分享（发布管理 + 游客通道） ====================
/** 查询智能体的公开分享配置（未发布返回 enabled=false） */
export const getAgentPublish = id => request(`/agent/${id}/publish`)

/** 发布/更新公开分享（enabled + modelRef，modelRef 空=回退发布者个人默认模型） */
export const publishAgent = (id, body) =>
  request(`/agent/${id}/publish`, { method: 'POST', body: JSON.stringify(body) })

/** 撤销公开分享（删行，链接立即失效；重新发布生成新 token） */
export const revokeAgentPublish = id => request(`/agent/${id}/publish`, { method: 'DELETE' })

/** 游客：分享信息（免登录） */
export const getShareInfo = token => request(`/share/${token}/info`)

/** 游客：自己会话的最近历史（刷新恢复用） */
export const getShareHistory = (token, sessionId, visitorId) =>
  request(`/share/${token}/history?sessionId=${encodeURIComponent(sessionId)}&visitorId=${encodeURIComponent(visitorId)}`)

/** 游客：自己在该分享链接下的历史会话（{items:[{id,title,updateTime,messageCount}]}，按更新时间倒序） */
export const listShareSessions = (token, visitorId) =>
  request(`/share/${token}/sessions?visitorId=${encodeURIComponent(visitorId)}`)

/** 游客：清除自己在该链接下的全部会话（公用电脑上问完就抹掉，删了找不回） */
export const clearShareSessions = (token, visitorId) =>
  request(`/share/${token}/sessions?visitorId=${encodeURIComponent(visitorId)}`, { method: 'DELETE' })

/**
 * 分享链路的 SSE 读流内核（发起问答与断线接流共用）。
 * <p>与主链路各留一份的原因是终止语义不同：这里的 done 信封带 sessionId（首轮由服务端建会话，
 * 前端要存下来续聊），且不走 streamChatSse 的收尾闸门。事件派发与序号去重都复用同一套
 * （CHAT_EVENT_CB / makeSeqGuard），新增事件不再需要改两处。
 */
function streamShareSse (url, init, opts) {
  const { onDone, onError, signal, idleTimeoutMs = 120000 } = opts
  if (typeof onDone !== 'function' || typeof onError !== 'function') return
  const controller = new AbortController()
  let idleTimer = null
  let idleTimedOut = false
  // 与主链路同因：iOS Safari 切后台会冻结定时器，回前台 setTimeout 立即到期 → 误报超时。
  // 隐藏时停表、回前台补满，而不是放宽阈值
  let idlePaused = false
  const armIdle = () => {
    clearTimeout(idleTimer)
    if (idlePaused) return
    idleTimer = setTimeout(() => { idleTimedOut = true; controller.abort() }, idleTimeoutMs)
  }
  const onVisibility = () => {
    if (document.visibilityState === 'hidden') { idlePaused = true; clearTimeout(idleTimer) }
    else if (idlePaused) { idlePaused = false; armIdle() }
  }
  document.addEventListener('visibilitychange', onVisibility)
  // 统一收尾：摘监听 + 停表。分享链路有多个出口（HTTP 失败 / error 事件 / done 事件 /
  // 流读尽 / 读失败），逐个出口清监听必然漏（漏一个就是每次对话泄漏一个监听器）
  const settle = () => { clearTimeout(idleTimer); document.removeEventListener('visibilitychange', onVisibility) }
  if (signal) {
    if (signal.aborted) controller.abort()
    else signal.addEventListener('abort', () => controller.abort())
  }
  const seqOk = makeSeqGuard(opts.seqFloor)
  fetch(url, { ...init, signal: controller.signal }).then(res => {
    if (!res.ok || !res.body) {
      settle()
      res.json().then(d => onError(d?.msg || '请求失败: ' + res.status)).catch(() => onError('请求失败: ' + res.status))
      return
    }
    const reader = res.body.getReader()
    const decoder = new TextDecoder()
    let buf = ''
    const handleEvent = raw => {
      const d = parseChatEvent(raw.split('\n').find(l => l.startsWith('data:')) || '')
      if (!d) return
      armIdle()
      if (d.type === 'done') { settle(); onDone(d); return }
      if (d.type === 'error') { settle(); onError(d.content || '回答失败', 'spoken'); return }
      if (!seqOk(d)) return
      dispatchChatEvent(d, opts)
    }
    const pump = () => reader.read().then(({ done, value }) => {
      if (done) { settle(); return }
      buf += decoder.decode(value, { stream: true })
      armIdle() // 收到数据（任意字节，含 :keepalive 注释行）即视为存活——与主链路看门狗同语义，否则整轮心跳对分享链路无效
      let idx
      while ((idx = buf.indexOf('\n\n')) >= 0) {
        handleEvent(buf.slice(0, idx))
        buf = buf.slice(idx + 2)
      }
      return pump()
    })
    armIdle()
    pump().catch(e => {
      settle()
      onError(idleTimedOut ? '回答超时，请重试' : (e.message || '连接中断'))
    })
  }).catch(e => {
    settle()
    // 用户主动停止按正常结束收尾（与主链路 streamChatSse 的 end() 同口径）：服务端那一支已把已生成的
    // 部分按「⏹ 已停止本轮」落库，报成错误只会让游客读到一张「生成失败，可重试或更换模型」——
    // 把用户自己按下的按钮说成故障
    if (e.name === 'AbortError') { onDone({}); return }
    onError(e.message || '网络错误')
  })
}

/**
 * 游客流式对话（SSE，免登录）：token 即凭据；服务端按发布者身份检索、游客受限工具集。
 * 事件派发与登录态主链路共用 CHAT_EVENT_CB（图片/引用/工具状态等一律不再各认一份）；
 * 差别只在终止事件：done 的信封上带 sessionId（首轮由服务端建会话，前端要存下来续聊）。
 */
export function sendShareMessage (token, payload, opts = {}) {
  return streamShareSse(`${BASE}/share/${encodeURIComponent(token)}/chat`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload)
  }, opts)
}

/** 游客：叫停这一会话正在跑的这一轮（半程正文按停止态落库，不等宽限期） */
export const stopShareTurn = (token, sessionId, visitorId) =>
  request(`/share/${token}/chat/stop?sessionId=${encodeURIComponent(sessionId)}&visitorId=${encodeURIComponent(visitorId)}`, { method: 'POST' })

/** 游客：这一会话是否还有一轮在跑（接流前先问一句，没有就不开通道） */
export const getShareRunStatus = (token, sessionId, visitorId) =>
  request(`/share/${token}/chat/run?sessionId=${encodeURIComponent(sessionId)}&visitorId=${encodeURIComponent(visitorId)}`)

/**
 * 游客断线接流：与 sendShareMessage 同一套回调（onToken/onToolStatus/onSnapshot…），
 * 首帧是 snapshot——正文/工具卡/计划/产物按此刻为止重建，此后只收快照之后的增量。
 * 服务端没有在跑（含服务重启）会送 snapshot{running:false} 后关闭，调用方按历史回显即可。
 */
export function resumeShareTurn (token, sessionId, visitorId, opts = {}) {
  return streamShareSse(
    `${BASE}/share/${encodeURIComponent(token)}/chat/resume?sessionId=${encodeURIComponent(sessionId)}&visitorId=${encodeURIComponent(visitorId)}`,
    { method: 'GET' },
    opts
  )
}
