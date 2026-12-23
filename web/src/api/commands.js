// @ts-check
// 对话斜杠命令：目录与执行（服务端命令注册表）。目录拉取失败时上层降级为仅本地命令。

import { request } from './http.js'

/** 命令目录（登录用户可见）：返回服务端下发的 VO 数组（按是否已有会话过滤） */
export const listSlashCommands = sessionId => {
  const q = sessionId ? `?sessionId=${encodeURIComponent(sessionId)}` : ''
  return request(`/slash-commands${q}`)
    .then(r => (r && Array.isArray(r.data) ? r.data : []))
}

/** 执行一条斜杠命令：line 为完整命令行（如 /team on）；返回 {kind,text,effects} */
export const executeSlashCommand = (sessionId, line) =>
  request('/slash-commands/execute', {
    method: 'POST',
    body: JSON.stringify({ sessionId: sessionId || '', line })
  }).then(r => (r && r.data) || { kind: 'error', text: '命令执行失败', effects: {} })
