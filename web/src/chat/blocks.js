// @ts-check
// 服务端 blocks → 现有视图字段的确定性投影。
// 独立成纯模块：不依赖 Vue / 页面 store，便于单测，也避免聊天页状态被测试脚本拉起。

const appendTextBlock = (state, b) => {
  const text = typeof b.text === 'string' ? b.text : ''
  if (!text) return
  const from = state.content.length
  state.content += text
  state.timeline.push({ kind: 'text', from, to: state.content.length, channel: b.channel || '' })
}

const appendThinkBlock = (state, b) => {
  const text = typeof b.text === 'string' ? b.text : ''
  if (!text) return
  const from = state.thinking.length
  state.thinking += text
  state.timeline.push({ kind: 'think', from, to: state.thinking.length })
}

const appendProcessBlock = (state, b) => {
  const text = typeof b.text === 'string' ? b.text : ''
  if (!text) return
  const from = state.processText.length
  state.processText += text
  // 相邻过程段合并（与 restoreTimeline 同口径）：快照/收尾可能把一段独白切碎
  const last = state.timeline[state.timeline.length - 1]
  if (last && last.kind === 'process' && last.to === from) last.to = state.processText.length
  else state.timeline.push({ kind: 'process', from, to: state.processText.length })
}

const appendToolBlock = (state, b) => {
  const { kind, id, ...tool } = b
  state.toolCalls.push(tool)
  state.timeline.push({ kind: 'tool', i: state.toolCalls.length - 1, tool })
}

const appendArtifactBlock = (state, b) => {
  const { kind, id, artifactId, ...artifact } = b
  // 产物真实 id 在块里叫 artifactId（"id" 是块号，不能当产物 id 用）
  if (artifactId) artifact.id = artifactId
  state.artifacts.push(artifact)
  state.timeline.push({ kind: 'artifact', i: state.artifacts.length - 1 })
}

const appendSteerBlock = (state, b) => {
  const text = typeof b.text === 'string' ? b.text : ''
  if (!text) return
  const seg = { kind: 'steer', text, messageId: String(b.messageId || '') }
  if (Array.isArray(b.images) && b.images.length) seg.images = b.images
  if (Array.isArray(b.attachments) && b.attachments.length) seg.attachments = b.attachments
  state.timeline.push(seg)
}

const BLOCK_HANDLERS = {
  text: appendTextBlock,
  // 终尾标随正文落在 content 里，notice 块不重复拼第二遍。
  // 完整块留在 m.blocks 上供页面取用。
  think: appendThinkBlock,
  process: appendProcessBlock,
  tool: appendToolBlock,
  artifact: appendArtifactBlock,
  steer: appendSteerBlock
}

const pickBlockHandler = kind =>
  Object.prototype.hasOwnProperty.call(BLOCK_HANDLERS, kind) ? BLOCK_HANDLERS[kind] : null

const keyOfArtifact = a => String(
  (a && a.id) || String((a && a.url) || '').split('?')[0] || (a && a.filename) || ''
)

const mergeExistingArtifacts = (artifacts, existingArtifacts) => {
  const seenArtifacts = new Set(artifacts.map(keyOfArtifact).filter(Boolean))
  for (const a of existingArtifacts) {
    const k = keyOfArtifact(a)
    if (!k || seenArtifacts.has(k)) continue
    artifacts.push(a)
  }
}

/** 用服务端 blocks 重建历史/终态视图：块自带全文，这里只做一次确定性展开，
 *  还原成现有组件读取的 content/timeline/toolCalls/artifacts。
 *  有 blocks 后不再按末尾正文反推答案。 */
export const applyBlocks = (m, payload) => {
  if (!m || !payload || !Array.isArray(payload.blocks)) return m
  const state = { content: '', thinking: '', processText: '', toolCalls: [], artifacts: [], timeline: [] }
  /** @type {any[]} */
  const timeline = state.timeline
  for (const b of payload.blocks) {
    if (!b || !b.kind) continue
    const handler = pickBlockHandler(b.kind)
    if (handler) handler(state, b)
  }
  // 产物按 id/URL 合并：接流快照的 blocks 在本轮收尾前不含 artifact block，直接覆盖会把
  // 已经产出的产物卡清空；收尾时 blocks 完整，则仍以 blocks 为准，只保留它尚未覆盖到的后续产物。
  const existingArtifacts = Array.isArray(m.artifacts) ? m.artifacts : []
  mergeExistingArtifacts(state.artifacts, existingArtifacts)
  m.content = state.content
  m.thinking = state.thinking
  m.processText = state.processText
  m.toolCalls = state.toolCalls
  m.artifacts = state.artifacts
  m.timeline = timeline
  m.blocks = payload
  return m
}