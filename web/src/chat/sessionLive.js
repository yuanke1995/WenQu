// @ts-check
// 会话级事件订阅（长期 SSE）：替代定时探测。服务端一条连接持续推 snapshot + 稀疏事件，
// 客户端按 seq 去重、断线指数退避重连并带 afterSeq；snapshot.resync 表示需全量对账。

export const SESSION_LIVE_RETRY_MS = [1000, 2000, 5000, 10000, 15000]
export const SESSION_LIVE_IDLE_MS = 45000

/** 解析一行 SSE data → 事件对象；心跳/非 JSON/无 type 返回 null。 */
export function parseSessionLiveLine (line) {
  if (!line.startsWith('data:')) return null
  try {
    const d = JSON.parse(line.slice(5).trim())
    return d && typeof d.type === 'string' ? d : null
  } catch (e) {
    return null
  }
}

export function sessionRetryDelay (attempt) {
  const i = Math.max(0, Math.min(attempt, SESSION_LIVE_RETRY_MS.length - 1))
  return SESSION_LIVE_RETRY_MS[i]
}

/**
 * 建立一条会话事件连接（sid 生命周期内自动重连；返回 { start, stop, kick, lastSeq }）。
 * @param {any} opts
 */
export function createSessionLiveStream (opts) {
  const {
    sid, baseUrl, authHeaders, authToken, raiseUnauthorized, onFrame, onStatus,
    fetchImpl = fetch,
    idleTimeoutMs = SESSION_LIVE_IDLE_MS,
    setDelay = (fn, ms) => setTimeout(fn, ms),
    clearDelay = t => clearTimeout(t),
    setIdle = (fn, ms) => setTimeout(fn, ms),
    clearIdleTimer = t => clearTimeout(t)
  } = opts
  let stopped = true
  let started = false
  let abortCtl = null
  let idleTimer = 0
  let waitTimer = 0
  let waitResolve = null
  let lastSeq = -1
  let attempt = 0

  const clearIdle = () => { if (idleTimer) { clearIdleTimer(idleTimer); idleTimer = 0 } }
  const armIdle = () => {
    clearIdle()
    idleTimer = setIdle(() => { if (abortCtl) abortCtl.abort() }, idleTimeoutMs)
  }
  const sleep = ms => new Promise(resolve => {
    waitResolve = resolve
    waitTimer = setDelay(() => { waitTimer = 0; waitResolve = null; resolve() }, ms)
  })
  const kick = () => {
    attempt = 0
    if (waitTimer) { clearDelay(waitTimer); waitTimer = 0 }
    const r = waitResolve
    waitResolve = null
    if (r) r()
  }
  const stop = () => {
    stopped = true
    clearIdle()
    if (waitTimer) { clearDelay(waitTimer); waitTimer = 0 }
    const r = waitResolve
    waitResolve = null
    if (r) r()
    if (abortCtl) { try { abortCtl.abort() } catch (e) { /* 已结束 */ } abortCtl = null }
  }
  const applyFrame = frame => {
    if (!frame || frame.type === 'ping') return
    if (frame.type === 'snapshot') {
      const n = Number(frame.seq)
      lastSeq = Number.isFinite(n) ? n : 0
      attempt = 0
      if (onFrame) onFrame(frame)
      return
    }
    const seq = Number(frame.seq)
    if (Number.isFinite(seq)) {
      if (seq <= lastSeq) return
      lastSeq = seq
    }
    if (onFrame) onFrame(frame)
  }
  const openOnce = async () => {
    const token = authToken ? authToken() : ''
    const ctl = new AbortController()
    abortCtl = ctl
    const q = lastSeq >= 0 ? `?afterSeq=${encodeURIComponent(String(lastSeq))}` : ''
    const res = await fetchImpl(`${baseUrl}/session/${encodeURIComponent(sid)}/live${q}`, {
      method: 'GET', headers: authHeaders ? authHeaders(null, token) : {}, signal: ctl.signal
    })
    if (res.status === 401) {
      if (raiseUnauthorized) raiseUnauthorized(token)
      stopped = true
      return false
    }
    if (!res.ok || !res.body) throw new Error(`live http ${res.status}`)
    if (onStatus) onStatus('open')
    const reader = res.body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''
    armIdle()
    for (;;) {
      const { done, value } = await reader.read()
      if (done) break
      armIdle()
      buffer += decoder.decode(value, { stream: true })
      let nl = buffer.indexOf('\n')
      while (nl >= 0) {
        applyFrame(parseSessionLiveLine(buffer.slice(0, nl)))
        buffer = buffer.slice(nl + 1)
        nl = buffer.indexOf('\n')
      }
    }
    return true
  }
  const run = async () => {
    while (!stopped) {
      let ok = false
      try {
        ok = await openOnce()
      } catch (e) {
        if (stopped) break
        if (onStatus) onStatus('error', e)
      } finally {
        clearIdle()
        abortCtl = null
      }
      if (stopped) break
      if (ok && onStatus) onStatus('closed')
      const ms = sessionRetryDelay(attempt++)
      if (onStatus) onStatus('reconnecting', ms)
      await sleep(ms)
    }
  }
  return {
    start () {
      if (started) return
      started = true
      stopped = false
      run()
    },
    stop,
    kick,
    get lastSeq () { return lastSeq }
  }
}
