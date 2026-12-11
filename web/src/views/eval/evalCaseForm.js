// @ts-check
// 检索评估用例表单的默认值与 qrels 解析：从用例操作里拆出，避免 createCaseOps 越拆越大。
import { ANSWERABILITY_OPTIONS } from './evalFormat'

export const blankCaseForm = () => ({
  question: '', expectedKnowledgeIds: [], answerability: 'answerable_in_scope',
  expectedAction: 'answer', qrelsText: '', goldFacts: [], tags: [], note: '',
  humanVerified: false, needsReview: true, enabled: true
})

export const caseFormFromRecord = record => {
  if (!record) return blankCaseForm()
  const defaults = ANSWERABILITY_OPTIONS[0]
  return {
    question: record.question || '',
    expectedKnowledgeIds: record.expectedKnowledgeIds || [],
    answerability: record.answerability || defaults.value,
    expectedAction: record.expectedAction || defaults.action,
    qrelsText: record.qrels?.length ? JSON.stringify(record.qrels, null, 2) : '',
    goldFacts: record.goldFacts || [],
    tags: record.tags || [],
    note: record.note || '',
    humanVerified: record.humanVerified === 1,
    needsReview: record.needsReview !== 0,
    enabled: record.enabled !== 0
  }
}

/** 返回 { qrels, error }；qrels 为空表示按期望知识块由后端生成 gold。 */
export const parseQrelsText = text => {
  if (!text?.trim()) return { qrels: [], error: '' }
  try {
    const qrels = JSON.parse(text)
    if (!Array.isArray(qrels)) return { qrels: [], error: 'qrels 必须是数组' }
    return { qrels, error: '' }
  } catch (e) {
    return { qrels: [], error: 'qrels JSON 解析失败：' + (e.message || '') }
  }
}
