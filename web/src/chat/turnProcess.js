// @ts-check
// 过程块投影：时间线里的思考/过程/工具段按发生顺序聚簇，text 段属于正文流不进过程块。
// 无时间线时退回工具终态清单（正文重建回退）。纯函数，不读 .value。
import { clusterize, markGrowingCluster } from './processCluster.js'

const toolCallsView = list => Array.isArray(list) ? list : []

const clampSpanRow = (seg, kind, src) => {
  const len = String(src || '').length
  const f = Math.min(Number(seg.from) || 0, len)
  const t = Math.min(Number(seg.to) || 0, len)
  return t > f ? { kind, from: f, to: t } : null
}

const fallbackToolGroup = m => {
  if (!(m && Array.isArray(m.toolCalls) && m.toolCalls.length)) return null
  // 正文重建回退：没有时间线可依，工具按终态清单成组展示
  const tools = toolCallsView(m.toolCalls)
  return tools.length ? { kind: 'group', tools } : null
}

/** 过程块：时间线里的全部思考/过程/工具段，按发生顺序聚簇。
 *  text 段一律属于正文流，不进过程块；不做任何句子推断。 */
export const turnProcessRows = m => {
  const tl = Array.isArray(m && m.timeline) ? m.timeline : []
  const out = []
  let group = null
  const flushGroup = () => { if (group) { out.push(group); group = null } }
  for (const seg of tl) {
    if (!seg) continue
    if (seg.kind === 'tool') {
      if (!seg.tool) continue
      if (!group) group = { kind: 'group', tools: [] }
      group.tools.push(seg.tool)
      continue
    }
    if (seg.kind === 'think') {
      flushGroup()
      const row = clampSpanRow(seg, 'think', m && m.thinking)
      if (row) out.push(row)
      continue
    }
    if (seg.kind === 'process') {
      flushGroup()
      const row = clampSpanRow(seg, 'process', m && m.processText)
      if (row) out.push(row)
    }
  }
  flushGroup()
  if (!out.length) {
    const fallback = fallbackToolGroup(m)
    if (fallback) out.push(fallback)
  }
  return markGrowingCluster(clusterize(out))
}
