// @ts-check
// 斜杠命令的纯判据：命令行解析、命令匹配、服务端 VO → 面板命令形状、目录合并。

import { slashAliasesOf } from './commandPanels.js'

/** 解析命令行文本：/name [args]；非 / 开头或空命令名返回 null。 */
export const parseSlashLine = text => {
  const raw = String(text == null ? '' : text).trim()
  if (!raw.startsWith('/') || raw.length < 2) return null
  const m = /^\/([^\s]+)(?:\s+([\s\S]*))?$/.exec(raw)
  if (!m) return null
  return { name: m[1], args: (m[2] || '').trim() }
}

/** 按命令名/别名匹配（大小写不敏感）；未命中或命令没有 cmd 名时返回 null。 */
export const matchSlashCommand = (parsed, commands = []) => {
  if (!parsed || !parsed.name) return null
  const want = String(parsed.name).toLowerCase()
  return (commands || []).find(c => c && c.cmd && slashAliasesOf(c).includes(want)) || null
}

/** 服务端命令 VO → 面板命令形状；run 与 icon 组件由调用方注入。 */
export const serverCommandShape = vo => ({
  key: 'srv-' + vo.name,
  cmd: vo.name,
  aliases: Array.isArray(vo.aliases) ? vo.aliases : [],
  name: vo.title || vo.name,
  desc: vo.description || '',
  args: !!vo.argsHint,
  icon: vo.icon || '',
  requiresSession: !!vo.requiresSession,
  mutates: !!vo.mutates
})

/** 合并服务端命令与本地命令：同名/同别名时本地优先（本地是既有稳定行为）。 */
export const mergeSlashCommands = (server = [], local = []) => {
  const localNames = new Set()
  for (const c of local || []) {
    for (const a of slashAliasesOf(c)) localNames.add(a)
  }
  const kept = (server || []).filter(c => c && c.cmd && !slashAliasesOf(c).some(a => localNames.has(a)))
  return [...kept, ...(local || [])]
}
