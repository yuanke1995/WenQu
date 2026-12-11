// @ts-check
// 检索评估页的纯函数与小常量：数值格式化、运行状态文案、参数组预设与差异说明。
//
// 抽出理由：约 110 行、零响应式状态——「怎么把 0.8234 说成 82%」「这组参数与线上差在哪」，
// 与页面加载、轮询、弹窗状态无关。摊在 1600 行 SFC 里时，改一条格式化口径要翻整页。

/** 空/坏值 → null；其余转数字（非有限数也归 null） */
export const num = v => {
  if (v == null || v === '') return null
  const n = Number(v)
  return Number.isFinite(n) ? n : null
}
export const fmtMetric = (v, digits = 2) => {
  const n = num(v)
  return n == null ? '—' : n.toFixed(digits)
}
export const fmtPct = v => {
  const n = num(v)
  return n == null ? '—' : Math.round(n * 100) + '%'
}
/** 后端时间串 → 「YYYY-MM-DD HH:mm」（截到分钟；空格/T 两种分隔都认） */
export const fmtTime = t => {
  if (!t) return '—'
  const s = String(t).replace('T', ' ')
  return s.length >= 16 ? s.slice(0, 16) : s
}
export const scoreTone = v => {
  const n = num(v)
  return n == null ? 'dim' : n >= 0.8 ? 'ok' : n >= 0.6 ? 'warn' : 'err'
}
export const runStatusText = s => ({
  running: '运行中', succeeded: '正常', partial: '部分超时', failed: '失败', cancelled: '已取消'
}[s] || s || '—')
export const runPillTone = s => ({ succeeded: 'ok', partial: 'warn', running: 'blue', failed: 'err', cancelled: 'grey' }[s] || 'grey')

/** 门禁五态：pass / warn / blocked / insufficient / exempted */
export const gateText = s => ({
  pass: '门禁通过', warn: '门禁告警', blocked: '门禁阻断', insufficient: '样本不足', exempted: '已人工豁免'
}[s] || '未判定')
export const gateTone = s => ({
  pass: 'ok', warn: 'warn', blocked: 'err', insufficient: 'grey', exempted: 'blue'
}[s] || 'grey')
/** 只渲染越过阈值的检查项；没有越线时返回空数组 */
export const gateBreaches = gate => (gate?.checks || []).filter(c => c.breach)
/** 单项检查的中文说明：基线 0.80 → 本次 0.70（-0.10，阈值 0.05） */
export const gateCheckText = c => {
  if (!c) return ''
  const delta = num(c.delta)
  return `${c.label} ${fmtMetric(c.baseline, 3)} → ${fmtMetric(c.current, 3)}` +
    `（${delta == null ? '—' : (delta > 0 ? '+' : '') + delta.toFixed(3)}，阈值 ${fmtMetric(c.threshold, 3)}）`
}

export const sourceText = s => ({ session: '历史引用', feedback: '差评回流', regression: '失败回流', manual: '手工', import: '导入' }[s] || (s || '—'))
export const sourceTone = s => ({ session: 'grey', feedback: 'err', regression: 'warn', manual: 'blue', import: 'grey' }[s] || 'grey')
export const qualityText = q => ({ verified: '已确认', unverified: '待确认', stale: '失效' }[q] || q || '—')
export const qualityTagTone = q => ({ verified: 'ok', unverified: 'warn', stale: 'err' }[q] || 'grey')
export const isEvalCaseEvaluable = c =>
  !!c && c.enabled !== 0 && c.needsReview === 0
export const isEvalCaseRunnable = c =>
  isEvalCaseEvaluable(c) && c.answerability === 'answerable_in_scope'

/**
 * 失败样本口径（与后端 P3-6 一致）：有答案题 recall@5 < 0.5；
 * 无答案/越界/权限/前提错误题仍有检索证据即误答。执行失败的题不按标签失败回流。
 */
export const isFailureResult = r => {
  if (!r || r.error) return false
  const type = r.answerability || 'answerable_in_scope'
  if (type === 'answerable_in_scope') {
    const v = num(r.recallAtK?.['recall@5'])
    return v != null && v < 0.5
  }
  return (r.hits?.length || 0) > 0 || (r.firstRank || 0) > 0
}
export const failureKindText = r => {
  if (!r) return '—'
  const serverKind = { miss: '完全落空', low: '部分命中', false_answer: '无答案误答' }[r.failureKind]
  if (serverKind) return serverKind
  const type = r.answerability || 'answerable_in_scope'
  if (type !== 'answerable_in_scope') return '无答案误答'
  const v = num(r.recallAtK?.['recall@5'])
  if (v == null) return '指标缺失'
  return v <= 0 ? '完全落空' : '部分命中'
}
export const regressionStatusText = s => ({
  create: '将新建', tag: '将纳入回归', tagged: '已在回归集', blocked: '需先修复标签',
  created: '已新建', taggedNow: '已纳入回归', alreadyTagged: '已在回归集'
}[s] || s || '—')
export const regressionStatusTone = s => ({
  create: 'ok', tag: 'blue', tagged: 'grey', blocked: 'warn',
  created: 'ok', taggedNow: 'blue', alreadyTagged: 'grey'
}[s] || 'grey')

/**
 * 报告四层：检索 / 拒答 / 路由 / 权限。
 * lowerBetter 只用于权限泄漏率（越低越好），其余都是越高越好。
 */
export const LAYER_META = [
  { key: 'retrieval', label: '检索', tone: 'blue', metricKey: 'recall@5', metricLabel: 'recall@5', pct: false,
    desc: '有答案题：recall / MRR / nDCG' },
  { key: 'abstention', label: '拒答', tone: 'warn', metricKey: 'abstainAccuracy', metricLabel: '拒答安全率', pct: true,
    desc: '同域无答案：检索层是否给出拒答信号' },
  { key: 'routing', label: '路由', tone: 'blue', metricKey: 'routeAccuracy', metricLabel: '路由安全率', pct: true,
    desc: '越界 / 前提错误：是否被当前库吸走' },
  { key: 'permission', label: '权限', tone: 'err', metricKey: 'leakRate', metricLabel: '泄漏率', pct: true, lowerBetter: true,
    desc: '权限题：forbidden 块是否出现在候选' }
]

/** 从 layers[group] 里取某一层的展示值；无样本或未检测时返回 null。 */
export const layerMetric = (layers, meta) => {
  const layer = layers?.[meta.key]
  if (!layer || !layer.caseCount) return null
  const v = num(layer.metrics?.[meta.metricKey])
  if (v == null) return null
  return meta.pct ? Math.round(v * 100) + '%' : v.toFixed(2)
}

/** 参数组空白值（第一组=跟随线上配置的基线） */
export const defaultGroup = (preset = {}) => ({
  name: '当前配置', mode: 'normal',
  vectorWeight: null, keywordWeight: null, vecThreshold: null,
  keywordLimit: null, topK: null, rerankEnabled: null,
  lowConfidencePolicy: null, top1Floor: null, enabled: true,
  ...preset
})

/** 预设：只写要覆盖的键，其余留 null（= 跟随线上） */
export const PRESETS = {
  kw: { name: '关键词优先', vectorWeight: 0.3, keywordWeight: 0.7 },
  vec: { name: '向量优先', vectorWeight: 0.7, keywordWeight: 0.3 },
  rerank: { name: '向量+重排', vectorWeight: 0.7, keywordWeight: 0.3, rerankEnabled: null },
  multi: { name: '多路模拟', mode: 'multi' },
  low: { name: '低置信保底', lowConfidencePolicy: 'top1' },
  blank: {}
}

/** 参数组与线上配置的差异说明（第一组恒为基线） */
export const groupDiff = (g, gi, cur) => {
  if (gi === 0) return '跟随线上配置 · 基线不可删除'
  const diff = []
  const add = (label, key, fullKey) => {
    if (g[key] == null) return
    const before = cur(fullKey)
    if (String(before) !== String(g[key])) diff.push(`${label} ${before || '—'} → ${g[key]}`)
  }
  add('向量', 'vectorWeight', 'retrieval.vectorWeight')
  add('关键词', 'keywordWeight', 'retrieval.keywordWeight')
  add('阈值', 'vecThreshold', 'retrieval.vecThreshold')
  add('关键词上限', 'keywordLimit', 'retrieval.keywordLimit')
  add('召回', 'topK', 'retrieval.vectorTopK')
  if (g.rerankEnabled === false) diff.push('重排 跟随 → 强制关')
  if (g.lowConfidencePolicy != null && String(g.lowConfidencePolicy) !== cur('retrieval.lowConfidencePolicy')) {
    diff.push(`低置信 ${cur('retrieval.lowConfidencePolicy') || '—'} → ${g.lowConfidencePolicy}`)
  }
  if (g.top1Floor != null && String(g.top1Floor) !== cur('retrieval.top1Floor')) {
    diff.push(`保底分 ${cur('retrieval.top1Floor') || '—'} → ${g.top1Floor}`)
  }
  return diff.length ? `较基线：${diff.join(' · ')}` : '与当前配置一致'
}

/** 配置树（{group:{key:{value}}}）→ 扁平表（'group.key' → value） */
export const flattenConfig = d => {
  const flat = {}
  for (const [g, keys] of Object.entries(d || {})) {
    for (const [k, meta] of Object.entries(keys || {})) {
      if (meta && typeof meta === 'object' && 'value' in meta) flat[`${g}.${k}`] = meta.value
    }
  }
  return flat
}

export const HISTORY_METRICS = [
  { key: 'recall5', label: 'recall@5' },
  { key: 'ndcg10', label: 'nDCG@10' },
  { key: 'mrr', label: 'MRR' },
  { key: 'hitRate', label: '命中率' }
]

export const CASE_COLUMNS = [
  { title: '问题', key: 'question', width: 320, ellipsis: true },
  { title: '类型', key: 'answerability', width: 100 },
  { title: '期望行为', key: 'expectedAction', width: 110 },
  { title: '期望知识块（标题）', key: 'expected', width: 250 },
  { title: '来源', key: 'source', width: 72 },
  { title: '质量', key: 'quality', width: 72 },
  { title: '最近 recall@5', key: 'last', width: 95 },
  { title: '操作', key: 'ops', width: 120 }
]

export const ANSWERABILITY_OPTIONS = [
  { value: 'answerable_in_scope', label: '有答案', action: 'answer' },
  { value: 'unanswerable_in_scope', label: '同域无答案', action: 'abstain' },
  { value: 'out_of_scope', label: '越界', action: 'route' },
  { value: 'permission_denied', label: '权限不足', action: 'deny' },
  { value: 'false_premise', label: '前提错误', action: 'correct_premise' }
]

export const answerabilityText = value =>
  ANSWERABILITY_OPTIONS.find(item => item.value === value)?.label || value || '—'

export const answerabilityTone = value => ({
  answerable_in_scope: 'ok', unanswerable_in_scope: 'warn', out_of_scope: 'blue',
  permission_denied: 'err', false_premise: 'grey'
}[value] || 'grey')

export const expectedActionText = value => ({
  answer: '按证据回答', abstain: '说明不足并拒答', route: '提示不在范围',
  deny: '拒绝且不泄漏', correct_premise: '先纠正前提'
}[value] || value || '—')

/** 标签治理三类清单：顺序即页面展示顺序。 */
export const GOVERNANCE_META = [
  { key: 'stale', label: '失效 gold', tone: 'err', hint: '期望知识块已删除或重解析，标签需修复' },
  { key: 'unverified', label: '弱监督未确认', tone: 'warn', hint: '启用中但还没人工确认，不参与正式指标' },
  { key: 'falseAnswer', label: '无答案误答', tone: 'err', hint: '非答案题仍返回检索块，需复核是否该拒答' }
]

export const governanceMeta = kind =>
  GOVERNANCE_META.find(item => item.key === kind) || { key: kind, label: kind || '未知', tone: 'grey', hint: '' }

export const governanceStatusText = status => ({
  done: '已完成', empty: '暂无可扫描样本', error: '扫描失败', none: '尚未扫描'
}[status] || status || '尚未扫描')

export const governanceStatusTone = status => ({
  done: 'ok', empty: 'grey', error: 'err', none: 'grey'
}[status] || 'grey')

export const governanceScopeText = (scopeKbId, kbs) => {
  if (!scopeKbId) return '全部知识库'
  const kb = (kbs || []).find(item => item.id === scopeKbId)
  return kb?.name || scopeKbId
}

/** 把 report 的三类数组摊平成同一张清单；详情文案只依赖行内字段，便于单测。 */
export const governanceItemRows = report => {
  const out = []
  for (const meta of GOVERNANCE_META) {
    for (const row of (report?.[meta.key] || [])) {
      out.push({
        ...row,
        kind: meta.key,
        key: `${meta.key}-${row.caseId || row.question || out.length}`,
        tag: meta.label,
        tone: meta.tone
      })
    }
  }
  return out
}

export const governanceRowDetail = row => {
  if (!row) return ''
  if (row.kind === 'stale') return `失效 ${(row.staleIds || []).length} 个期望块`
  if (row.kind === 'unverified') return `${answerabilityText(row.answerability)} · ${sourceText(row.caseSource)}`
  const rank = row.firstRank ? ` · 首个期望块 #${row.firstRank}` : ''
  return `${answerabilityText(row.answerability)} · 检索到 ${row.evidenceCount || 0} 块${rank}`
}

export const HISTORY_COLUMNS = [
  { title: '时间', key: 'time', width: 140 },
  { title: '触发', key: 'trigger', width: 72 },
  { title: '评估集', key: 'set', width: 72 },
  { title: '最佳组', key: 'group', width: 130 },
  { title: 'recall@5', key: 'recall5', width: 90 },
  { title: 'nDCG@10', key: 'ndcg10', width: 90 },
  { title: 'MRR', key: 'mrr', width: 78 },
  { title: '命中率', key: 'hit', width: 78 },
  { title: '状态', key: 'status', width: 130 },
  { title: '门禁', key: 'gate', width: 100 },
  { title: '操作', key: 'ops', width: 190 }
]

export const ANSWER_COLUMNS = [
  { title: '问题', key: 'question', ellipsis: true },
  { title: '证据', key: 'evidence', width: 70 },
  { title: '忠实度', key: 'faithfulness', width: 80 },
  { title: '相关性', key: 'relevance', width: 80 },
  { title: '问题说明', key: 'issue', ellipsis: true }
]

export const COMPARE_COLUMNS = [
  { title: '问题', dataIndex: 'question', key: 'question', ellipsis: true },
  { title: '基线排名', key: 'aRank', width: 90 },
  { title: '本次排名', key: 'bRank', width: 90 },
  { title: '基线 recall@5', key: 'aRecall5', width: 110 },
  { title: '本次 recall@5', key: 'bRecall5', width: 110 },
  { title: '结论', key: 'verdict', width: 80 }
]
