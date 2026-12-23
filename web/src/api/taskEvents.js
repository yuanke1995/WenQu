// @ts-check
// 异步任务状态流订阅内核：替代固定间隔轮询，服务端推送变化/完成事件。
// 与聊天 SSE 读流分开：这里只解析通用 {type, channel, payload} 帧，不依赖聊天事件契约。

import { BASE, authHeaders, authToken, raiseUnauthorized } from './http.js'

/**
 * @typedef {Object} TaskEvent
 * @property {string} type
 * @property {string} [channel]
 * @property {any} [payload]
 * @property {number} [ts]
 */

/**
 * @param {string} line
 * @returns {TaskEvent | null}
 */
function parseTaskLine (line) {
  const trimmed = line.trimEnd()
  if (!trimmed.startsWith('data:')) return null
  try {
    const evt = JSON.parse(trimmed.slice(5).trim())
    return evt && evt.type ? evt : null
  } catch (e) { return null }
}

/**
 * 读 SSE 响应体并把帧分发给回调；返回是否正常结束（流被主动关闭时视为正常）。
 * @param {Response} res
 * @param {{ settle: (v: TaskEvent | null) => void, onEvent?: (evt: TaskEvent) => void, isClosed: () => boolean }} ctx
 */
async function pumpTaskStream (res, ctx) {
  if (!res.body) throw new Error('任务状态流无响应体')
  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  while (!ctx.isClosed()) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    const lines = buffer.split('\n')
    buffer = lines.pop() || ''
    for (const raw of lines) {
      const evt = parseTaskLine(raw)
      if (!evt) continue
      if (evt.type === 'ready') ctx.settle(evt)
      if (typeof ctx.onEvent === 'function') ctx.onEvent(evt)
    }
  }
}

/**
 * 打开任务状态流。
 * @param {string} path 后端 SSE 路径（相对 BASE）
 * @param {{ onEvent?: (evt: TaskEvent) => void, onError?: (err: Error) => void }} [options]
 * @returns {{ ready: Promise<TaskEvent | null>, close: () => void }}
 */
export function openTaskStream (path, { onEvent, onError } = {}) {
  const ctrl = new AbortController()
  let closed = false
  let settled = false
  /** @type {(v: TaskEvent | null) => void} */
  let resolveReady = () => {}
  const ready = new Promise(resolve => { resolveReady = resolve })
  const settle = v => { if (!settled) { settled = true; resolveReady(v) } }
  const token = authToken()

  ;(async () => {
    try {
      const res = await fetch(BASE + path, { headers: authHeaders(null, token), signal: ctrl.signal })
      if (!res.ok) {
        if (res.status === 401) raiseUnauthorized(token)
        let msg = '任务状态流连接失败(' + res.status + ')'
        try { const d = await res.json(); if (d?.msg) msg = d.msg } catch (e) { /* 非 JSON */ }
        throw new Error(msg)
      }
      await pumpTaskStream(res, { settle, onEvent, isClosed: () => closed })
      if (!closed) {
        settle(null)
        if (typeof onError === 'function') onError(new Error('任务状态流已断开'))
      }
    } catch (e) {
      if (closed) return
      settle(null)
      if (typeof onError === 'function') onError(e)
    }
  })()

  return {
    ready,
    close () {
      if (closed) return
      closed = true
      settle(null)
      try { ctrl.abort() } catch (e) { /* 已中止 */ }
    }
  }
}
