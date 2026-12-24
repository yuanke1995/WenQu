// @ts-check
// 新会话创建后、首条消息发出前，记住它落到哪个工作区：供 store.markSessionActive 把乐观行抬进正确分组。
// 单独一个小模块，避免 sessionActions（有 Node 单测）依赖 views/store（依赖 Vite 才能解析的目录导入）。
const targets = new Map()

export const rememberNewSessionTarget = (sid, workspaceId) => {
  if (sid && workspaceId) targets.set(sid, workspaceId)
}

export const takeNewSessionTarget = sid => {
  const p = targets.get(sid) || ''
  targets.delete(sid)
  return p
}
