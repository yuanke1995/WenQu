// @ts-check
// 诊断抽屉的纯数据整理：把「用例标签」与「最近一次运行的逐题结果」对齐，
// 输出可直接渲染的期望块、实际命中、qrels 行。保持无 Vue 依赖，便于单测。

/**
 * @typedef {object} EvalCaseLike
 * @property {string} [id]
 * @property {string} [question]
 * @property {string[]} [expectedKnowledgeIds]
 * @property {string} [answerability]
 * @property {{ id?: string, title?: string, missing?: boolean }[]} [expectedTitles]
 * @property {{ knowledgeId?: string, relevance?: number, role?: string }[]} [qrels]
 */

/**
 * @typedef {object} EvalResultLike
 * @property {string} [caseId]
 * @property {string} [question]
 * @property {{ knowledgeId?: string, id?: string, title?: string, score?: number }[]} [hits]
 * @property {number} [firstRank]
 * @property {number} [hitCount]
 * @property {number} [expectedCount]
 * @property {Record<string, number>} [recallAtK]
 * @property {number} [mrr]
 * @property {number|null} [judgeCovered]
 * @property {string} [judgeNote]
 * @property {string} [error]
 */

/**
 * 优先按 caseId 对齐；旧运行没有 caseId 时退回问题文本。
 * @param {EvalResultLike[]|undefined} rows
 * @param {EvalCaseLike|null|undefined} record
 * @returns {EvalResultLike|null}
 */
export function pickCaseResult (rows, record) {
  if (!Array.isArray(rows) || !record) return null
  if (record.id) {
    const byId = rows.find(r => r && r.caseId && r.caseId === record.id)
    if (byId) return byId
  }
  if (record.question) {
    return rows.find(r => r && r.question === record.question) || null
  }
  return null
}

/**
 * 命中块按真实排名展开；expected=true 的块用绿色标注。
 * @param {EvalResultLike|null|undefined} result
 * @param {EvalCaseLike|null|undefined} record
 */
export function hitRows (result, record) {
  const expected = new Set((record?.expectedKnowledgeIds || []).filter(Boolean))
  const forbidden = new Set((record?.qrels || [])
    .filter(q => q && q.role === 'forbidden' && q.knowledgeId)
    .map(q => q.knowledgeId))
  const expectedTitles = new Set((record?.expectedTitles || []).map(t => t.title).filter(Boolean))
  return (result?.hits || []).map((hit, index) => {
    const id = hit.knowledgeId || hit.id || ''
    const title = hit.title || id || '（无标题）'
    const isExpected = expected.has(id)
    return {
      key: id || `hit-${index}`,
      rank: index + 1,
      id,
      title,
      score: typeof hit.score === 'number' ? hit.score : null,
      expected: isExpected,
      forbidden: forbidden.has(id),
      sameTitle: !isExpected && expectedTitles.has(title)
    }
  })
}

/**
 * qrels 为空时用期望块兜底生成 gold 行，保证诊断抽屉总有「该看哪些块」。
 * @param {EvalCaseLike|null|undefined} record
 */
export function qrelRows (record) {
  const explicit = (record?.qrels || []).filter(q => q && q.knowledgeId)
  if (explicit.length) {
    return explicit.map((q, index) => ({
      key: q.knowledgeId || `qrel-${index}`,
      id: q.knowledgeId || '',
      title: titleOf(record, q.knowledgeId),
      role: q.role || 'gold',
      relevance: q.relevance == null ? null : Number(q.relevance)
    }))
  }
  return (record?.expectedKnowledgeIds || []).filter(Boolean).map(id => ({
    key: id,
    id,
    title: titleOf(record, id),
    role: 'gold',
    relevance: 2
  }))
}

/**
 * @param {EvalCaseLike|null|undefined} record
 * @param {string|undefined} id
 */
function titleOf (record, id) {
  return (record?.expectedTitles || []).find(t => t.id === id)?.title || id || '—'
}

/**
 * 诊断结论：只描述检索层事实，不把「检索到块」误说成「答案正确」。
 * @param {EvalResultLike|null|undefined} result
 * @param {EvalCaseLike|null|undefined} [record]
 */
export function diagnosisSummary (result, record) {
  if (!result) return { tone: 'grey', label: '无运行结果', text: '最近一次运行没有这条题的结果' }
  if (result.error) return { tone: 'err', label: '执行失败', text: result.error }
  const type = record?.answerability || 'answerable_in_scope'
  if (type !== 'answerable_in_scope') {
    const hits = (result.hits || []).length || Number(result.hitCount || 0)
    const label = {
      unanswerable_in_scope: '同域无答案',
      out_of_scope: '越界题',
      permission_denied: '权限题',
      false_premise: '前提错误题'
    }[type] || '非检索题'
    return {
      tone: hits ? 'warn' : 'ok',
      label,
      text: `检索候选 ${hits} 个；拒答 / 路由 / 泄漏结论需结合答案链路，不按 recall 判失败`
    }
  }
  const hitCount = Number(result.hitCount || 0)
  if (!hitCount) return { tone: 'err', label: '检索落空', text: '前 K 条没有命中任何期望块' }
  const recall5 = Number(result.recallAtK?.['recall@5'] || 0)
  if (recall5 < 0.5) return { tone: 'warn', label: '部分命中', text: `recall@5 ${recall5.toFixed(2)}，排序仍可优化` }
  return { tone: 'ok', label: '命中正常', text: `recall@5 ${recall5.toFixed(2)}` }
}
