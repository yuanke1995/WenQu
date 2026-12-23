// @ts-check
// HTTP 内核：fetch 封装（超时/401/业务失败统一抛错）、XHR 上传、跨页签广播、二进制下载
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { announce } from '../utils/tabSync.js'
import { EVENTS } from '../utils/events.js'
import { clearUnreachable, ensureNetworkWatch, markRequestOutcome } from '../utils/netState.js'
import { downloadBlob } from '../utils/download.js'

/**
 * 二进制下载的唯一落地点。实现收口在 utils/download.js 的 downloadBlob（撤销时机取 2000ms 的
 * 理由写在那里），这里只是给 API 层留一个语义更贴切的名字——拆 api.js 时曾把这段内联复制进来，
 * 两处各写一份就是撤销时机再次分叉的起点（复用守卫 scripts/check-duplication.mjs 会拦）。
 */
export const saveBlob = downloadBlob

export const BASE = (import.meta.env && import.meta.env.VITE_API_BASE) || '/proxy/api/ai'

// 登录令牌（本地登录后写入 localStorage('ai_token')；请求头 Authorization: Bearer <token>）
export const authToken = () => {
  try { return localStorage.getItem('ai_token') || '' } catch (e) { return '' }
}

export const authHeaders = (extra, token = authToken()) => {
  const h = { 'Content-Type': 'application/json', ...(extra || {}) }
  if (token) h['Authorization'] = 'Bearer ' + token
  return h
}

/**
 * 只有「本次请求带了令牌、且该令牌仍是当前登录令牌」的 401 才算登录态失效。
 * 登出后还在飞的定时器/收尾请求没有令牌，当成会话过期会在登录页弹一条假提示；
 * 旧令牌的请求在新身份登录后才返回时，也不能反过来把新会话清掉。
 */
export const raiseUnauthorized = token => {
  if (!token || token !== authToken()) return
  window.dispatchEvent(new CustomEvent(EVENTS.UNAUTHORIZED))
}

/**
 * @typedef {Object} RequestOptions
 * @property {string} [method]
 * @property {string} [body] 已序列化的请求体（调用方自己 JSON.stringify）
 * @property {number} [timeout]
 * @property {boolean} [silentForbidden]
 */

/** @typedef {Error & { status?: number }} HttpError 携带 HTTP 状态码的请求错误（供调用方按 status 分流） */
/** @typedef {Error & { netClass?: boolean }} NetworkError 网络层错误（连不上/超时等），netClass 标记以便界面归入「网络不通」一档 */

/**
 * 通用 JSON 请求：超时控制 + 401/业务失败统一抛出 Error(message)（附 status 供调用方分流）
 * silentForbidden: 403 时不派发全局 app:forbidden（归属类拒绝由调用方静默处理的场景）
 * @param {string} path
 * @param {RequestOptions} [options]
 * @returns {Promise<any>} 后端 JSON 载荷（结构随端点变化，由调用方按端点约定消费）
 */
export async function request(path, { method = 'GET', body, timeout = 30000, silentForbidden = false } = {}) {
  ensureNetworkWatch()
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeout)
  let gotResponse = false
  // 抛错前一律先把「连不上服务器」这条判据退回：它的成立只能来自「fetch 没拿到任何响应」
  // 这一个事实（见 catch 末尾）。业务失败、超时、5xx 都谈不上这句话，挂着它横幅就下不来。
  const bail = (message, err) => {
    clearUnreachable()
    throw err || new Error(message)
  }
  const token = authToken()
  try {
    const res = await fetch(BASE + path, {
      method,
      headers: authHeaders(null, token),
      body,
      signal: controller.signal
    })
    // 拿到了 HTTP 响应 = 这台服务器活着，哪怕状态码是 5xx：连通性判据到此翻回「通」
    gotResponse = true
    markRequestOutcome(true)
    let data = null
    try { data = await res.json() } catch (e) { /* 非 JSON 响应 */ }
    if (!res.ok) {
      if (res.status === 401) raiseUnauthorized(token)
      if (res.status === 403 && !silentForbidden) window.dispatchEvent(new CustomEvent(EVENTS.FORBIDDEN, { detail: data?.msg }))
      /** @type {HttpError} */
      const err = new Error(data?.msg || `请求失败(${res.status})`)
      err.status = res.status
      bail(null, err)
    }
    if (data && data.success === false) bail(data.msg || '请求失败')
    return data
  } catch (e) {
    if (e.name === 'AbortError') {
      // 超时是我们自己掐的连接，不能当成「连不上服务器」的证据——那一档要说的是「慢」，
      // 各条错误卡自己会讲，横幅不该跟着一起喊不通
      bail('请求超时，请稍后重试')
    }
    // fetch 在任何响应到达之前抛错（断网、DNS 挂了、服务没起）才是「不通」这条判据的唯一来源
    if (gotResponse) bail(null, e)
    markRequestOutcome(false)
    // 原始的 "Failed to fetch" 不该出现在界面上：它既不说清后果也不说该做什么，而这一路的调用方
    // 都是直接把 e.message 摊给用户看的（会话列表、会话历史、错误卡）。
    // 换成一句读得懂的中文，原文挂在 cause 上留给排障。
    /** @type {NetworkError} */
    const friendly = new Error('网络请求没有成功，请检查网络后重试')
    friendly.cause = e
    friendly.netClass = true
    throw friendly
  } finally {
    clearTimeout(timer)
  }
}

/**
 * 二进制下载请求：与 {@link request} 共用鉴权、超时、401 失效与网络错误归一，
 * 成功返回 Blob（下载类端点用，避免各调用点自己 fetch 丢掉这些语义）。
 * @param {string} path
 * @param {{ timeout?: number }} [options]
 * @returns {Promise<Blob>}
 */
export async function requestBlob(path, { timeout = 30000 } = {}) {
  ensureNetworkWatch()
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeout)
  let gotResponse = false
  const token = authToken()
  try {
    const res = await fetch(BASE + path, {
      headers: authHeaders(null, token),
      signal: controller.signal
    })
    gotResponse = true
    markRequestOutcome(true)
    if (!res.ok) {
      let msg = ''
      try { const data = await res.json(); msg = data && data.msg } catch (e) { /* 非 JSON */ }
      if (res.status === 401) raiseUnauthorized(token)
      clearUnreachable()
      /** @type {HttpError} */
      const err = new Error(msg || `下载失败(${res.status})`)
      err.status = res.status
      throw err
    }
    return await res.blob()
  } catch (e) {
    if (e.name === 'AbortError') {
      clearUnreachable()
      throw new Error('请求超时，请稍后重试')
    }
    if (gotResponse) {
      clearUnreachable()
      throw e
    }
    markRequestOutcome(false)
    /** @type {NetworkError} */
    const friendly = new Error('网络请求没有成功，请检查网络后重试')
    friendly.cause = e
    friendly.netClass = true
    throw friendly
  } finally {
    clearTimeout(timer)
  }
}

/**
 * 写成功后喊一句给同源其它页签的侧栏（通道见 utils/tabSync.js，收到后怎么补丁见 views/store.js）。
 * 集中挂在接口层而不是每个调用点：会话的写操作有侧栏、聊天页、H5 sheet、工作区页四个入口，
 * 挨个点喊必漏——漏掉的那个入口就退化成「另一个页签要刷新页面才看得见」。
 * 只在成功时喊：请求失败时服务端根本没变，别的页签跟着动一次就是跟着错一次。
 * 返回原 Promise（不改调用方的成败语义），广播这条链自己吃掉异常。
 */
export const said = (promise, msg) => {
  promise.then(() => announce(msg), () => {})
  return promise
}

/**
 * XHR 上传（multipart，支持进度百分比回调）
 */
export function upload(path, formData, onProgress) {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest()
    xhr.open('POST', BASE + path)
    const bt = authToken()
    if (bt) xhr.setRequestHeader('Authorization', 'Bearer ' + bt)
    xhr.timeout = 120000
    xhr.upload.onprogress = e => {
      if (e.lengthComputable && onProgress) onProgress(Math.round((e.loaded / e.total) * 100))
    }
    xhr.onload = () => {
      let data = null
      try { data = JSON.parse(xhr.responseText) } catch (e) { /* ignore */ }
      if (xhr.status >= 200 && xhr.status < 300) {
        if (data && data.success === false) reject(new Error(data.msg || '上传失败'))
        else resolve(data)
      } else {
        if (xhr.status === 401) raiseUnauthorized(bt)
        reject(new Error(data?.msg || `上传失败(${xhr.status})`))
      }
    }
    xhr.onerror = () => reject(new Error('网络错误'))
    xhr.ontimeout = () => reject(new Error('上传超时'))
    xhr.send(formData)
  })
}

/** 宽松解析：SSE 的 data 可能是字符串也可能是已解析对象（快照/后端各处的写法不一） */
export function parseLooseJson (content) {
  if (content == null || content === '') return null
  if (typeof content === 'object') return content
  try { return JSON.parse(content) } catch (e) { return null }
}
