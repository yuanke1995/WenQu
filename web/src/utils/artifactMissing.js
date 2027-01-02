// @ts-check
// 已知「资源不存在」的产物缓存：一次确认缺失后，本页生命周期内不再为它发缩略/预览请求。
//
// 两个来源：
//   1) 服务端列表/事件里标出的 fileMissing（文件已不在磁盘）——连第一次请求都省掉；
//   2) 运行时加载失败：img/iframe 拿不到 HTTP 状态码，但浏览器会把资源记进 Resource Timing
//      （Chromium 带 responseStatus），404/410 即认定缺失。
// 记住后组件改为「文件已清理」占位，不再挂 iframe/img、不再拉原文——否则缩略槽位轮换一次就重打一次 404。
//
// 用 reactive Set 是为了让已挂载的卡片被动切换成占位态（例如会话换签响应回来说明产物已不在）。

import { reactive } from 'vue'

const missing = reactive(new Set())

/** 产物键：优先 id（换签不换 id），没有 id 退回去掉签名参数的地址 */
const artifactKeyOf = file => {
  if (!file) return ''
  if (typeof file === 'string') return 'id:' + file
  if (file.id) return 'id:' + file.id
  const url = String(file.url || '')
  return url ? 'url:' + url.split('?')[0] : ''
}

/** 记住一份产物缺失（入参可以是产物对象或产物 id） */
export const markArtifactMissing = file => {
  const key = artifactKeyOf(file)
  if (key) missing.add(key)
}

/** 这份产物是否已知缺失（服务端标记或本页运行时确认过） */
export const isArtifactMissing = file => {
  if (!file) return false
  if (file.fileMissing === true) return true
  const key = artifactKeyOf(file)
  return !!key && missing.has(key)
}

/** 404/410 视为资源不存在；401/403/5xx 等不在此列（可能换签或临时故障，允许下次再试） */
export const isMissingStatus = status => status === 404 || status === 410

/**
 * 读浏览器已记录的资源响应状态（Resource Timing Level 3 的 responseStatus）。
 * 拿不到（不支持 / 条目已被缓冲区挤掉 / 跨源）返回 0，调用方按「未知」处理、不标记缺失。
 */
export const resourceStatusOf = url => {
  const perf = typeof performance !== 'undefined' ? performance : null
  if (!url || !perf || typeof perf.getEntriesByName !== 'function') return 0
  let abs = String(url)
  try {
    const href = typeof location !== 'undefined' ? location.href : undefined
    abs = href ? new URL(abs, href).href : abs
  } catch (e) { /* 非法 URL：按原串查 */ }
  const entries = perf.getEntriesByName(abs, 'resource')
  for (let i = entries.length - 1; i >= 0; i--) {
    const st = /** @type {any} */ (entries[i]).responseStatus
    if (typeof st === 'number' && st > 0) return st
  }
  return 0
}
