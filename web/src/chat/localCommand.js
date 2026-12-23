// @ts-check
/**
 * 本地斜杠命令：`/goal`（别名 `/目标`）进入目标模式；
 * `/plan`（别名 `/计划`）打开「先出计划」模式。两条都是纯前端命令，可带一句任务。
 * 旧 `/deep`、`/深度` 已彻底退役，不再识别。
 */
const GOAL = /^\/(?:goal|目标)(?:\s+([\s\S]*))?$/i
const PLAN = /^\/(?:plan|计划)(?:\s+([\s\S]*))?$/i

/** @returns {{ kind: 'goal'|'plan', task: string } | null} */
export function parseLocalCommand(raw) {
  const text = String(raw == null ? '' : raw).trim()
  if (!text.startsWith('/')) return null
  const g = text.match(GOAL)
  if (g) return { kind: 'goal', task: (g[1] || '').trim() }
  const p = text.match(PLAN)
  if (p) return { kind: 'plan', task: (p[1] || '').trim() }
  return null
}
