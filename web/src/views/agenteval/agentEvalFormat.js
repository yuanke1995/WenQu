// @ts-check
// 智能体评测页的纯函数与常量（从 AgentEvalPage.vue 抽出）：数值/时间格式化、门禁与状态文案、
// 期望引用 JSON 的解析与拼装。
//
// 抽出理由：约 120 行、零响应式状态——「0.8234 说成 82%」「这个门禁态该怎么称呼」这类口径，
// 与总览加载、详情轮询、图表渲染无关。

export const pct = v => (v == null ? '—' : (Math.round(v) === v ? v.toFixed(0) : v.toFixed(1)) + '%')
export const num0 = v => (v == null ? '—' : String(Math.round(v)))
export const num1 = v => (v == null ? '—' : String(Math.round(v * 10) / 10))
export const signed = v => (v == null ? '—' : (v > 0 ? '+' : '') + (Math.round(v * 10) / 10))
export const secs = v => (v == null ? '—' : v >= 60000 ? Math.round(v / 6000) / 100 + 'm' : (Math.round(v / 100) / 10) + 's')
export const tokens = v => (v == null ? '—' : v >= 1000 ? Math.round(v / 100) / 10 + 'k' : String(v))
export const shortTime = t => (t ? String(t).replace('T', ' ').slice(5, 16) : '—')
export const dimClass = v => (v == null ? 'muted' : v >= 80 ? 'cell-good' : v >= 60 ? '' : 'cell-bad')
export const scoreTone = v => (v == null ? '' : v >= 80 ? 'good' : v >= 60 ? '' : 'bad')
export const rateClass = r => (r.lastRun.passRate >= (r.gate?.thresholdRate ?? 80) ? 'cell-strong' : 'cell-bad')
export const barClass = (rate, th) => (rate >= (th ?? 80) ? '' : rate >= (th ?? 80) * 0.9 ? 'mid' : 'low')

export const runProgress = r => {
  const rr = r.gate?.runningRun || r.runningRun
  if (!rr?.total) return 0
  return Math.min(100, Math.round(((rr.done ?? 0) / rr.total) * 100))
}
export const runProgressText = r => {
  const rr = r.gate?.runningRun || r.runningRun
  return rr ? `${rr.done ?? 0}/${rr.total}` : ''
}
export const runGate = r => (r.status === 'succeeded' ? ((r.passRate ?? 0) >= 80 ? 'pass' : 'below') : r.status === 'running' ? 'running' : 'unevaluated')
export const runStatusText = st => ({ succeeded: '成功', failed: '失败', cancelled: '已取消', running: '运行中' }[st] || st)
export const triggerText = t => ({ manual: '手动', gate: '保存门禁', scheduled: '定时' }[t] || t)
export const sourceText = t => ({ manual: '手动新增', session: '会话采样', import: '导入' }[t] || t)

const GATE_TEXT = { none: '未评测', unevaluated: '未评测', changed: '有变更未评测', running: '运行中', pass: '达标', below: '低于门槛' }
export const gateText = g => GATE_TEXT[g] || '—'
const GATE_CLASS = { none: 'muted', unevaluated: 'muted', changed: 'warn', running: 'blue', pass: 'ok', below: 'err' }
export const gateClass = g => GATE_CLASS[g] || 'muted'
export const gateCardClass = g => ({ pass: 'ok', below: '', changed: 'warn', unevaluated: 'warn', running: 'blue' }[g] || '')
export const gateCardText = g => ({ pass: '保存前不会被提示', below: '保存前会被提示', changed: '保存前会被提示', unevaluated: '跑一次就有门禁基线', running: '回归进行中', none: '先建立评测集' }[g] || '')

/** 期望引用 JSON（字符串或数组）→ id 数组 */
export const idsOf = json => {
  if (!json) return []
  try { const a = JSON.parse(json); return Array.isArray(a) ? a.filter(Boolean) : [] } catch (e) { return [] }
}
export const idsToText = json => idsOf(json).join('\n')
export const textToIds = t =>
  String(t || '').split(/[\n,，;；]/).map(x => x.trim()).filter(Boolean)

export const expectedCount = c => idsOf(c.expectedKnowledgeIds).length + idsOf(c.expectedDocIds).length

/** 生效口径（与后端 judgeModeOf 同判据）：显式优先，自动=有期望引用→考知识库，无→考开放 */
export const caseModeText = c => {
  const m = c.judgeMode === 'strict' || c.judgeMode === 'open'
    ? c.judgeMode
    : (expectedCount(c) > 0 ? 'strict' : 'open')
  return m === 'open' ? '考开放' : '考知识库'
}

export const srcIds = (json, key) => {
  try {
    const a = typeof json === 'string' ? JSON.parse(json) : json
    if (!Array.isArray(a)) return []
    return a.map(x => x?.[key]).filter(Boolean)
  } catch (e) { return [] }
}
export const srcTitles = json => {
  try {
    const a = typeof json === 'string' ? JSON.parse(json) : json
    if (!Array.isArray(a)) return []
    return a.map(x => x?.title || x?.fileName || '未命名来源').slice(0, 10)
  } catch (e) { return [] }
}
