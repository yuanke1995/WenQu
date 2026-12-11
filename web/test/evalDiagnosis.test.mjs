import test from 'node:test'
import assert from 'node:assert/strict'
import { pickCaseResult, hitRows, qrelRows, diagnosisSummary } from '../src/views/eval/evalDiagnosis.js'

const record = {
  id: 'case-1',
  question: '如何申请年假？',
  expectedKnowledgeIds: ['k1', 'k2'],
  expectedTitles: [{ id: 'k1', title: '年假制度' }, { id: 'k2', title: '请假流程' }],
  qrels: [{ knowledgeId: 'k1', role: 'gold', relevance: 3 }]
}

test('pickCaseResult 优先按 caseId，其次按问题文本', () => {
  const rows = [{ caseId: 'case-1', question: '旧问题' }, { caseId: 'case-2', question: '如何申请年假？' }]
  assert.equal(pickCaseResult(rows, record), rows[0])
  assert.equal(pickCaseResult(rows, { ...record, id: 'missing' }), rows[1])
  assert.equal(pickCaseResult(undefined, record), null)
})

test('hitRows 标记期望块并保留真实排名', () => {
  const rows = hitRows({ hits: [{ knowledgeId: 'x', title: '噪声', score: 0.4 }, { knowledgeId: 'k1', score: 0.8 }] }, record)
  assert.deepEqual(rows.map(r => [r.rank, r.expected]), [[1, false], [2, true]])
  assert.equal(rows[1].title, 'k1')
})

test('hitRows 识别同名不同块，避免标题相同被误读为命中', () => {
  const rows = hitRows({ hits: [{ knowledgeId: 'k9', title: '年假制度' }] }, record)
  assert.equal(rows[0].expected, false)
  assert.equal(rows[0].sameTitle, true)
})

test('qrelRows 没有显式 qrels 时用期望块兜底为 gold/relevance=2', () => {
  const rows = qrelRows({ ...record, qrels: [] })
  assert.deepEqual(rows.map(r => [r.id, r.role, r.relevance]), [['k1', 'gold', 2], ['k2', 'gold', 2]])
})

test('diagnosisSummary 不把命中块说成答案正确', () => {
  assert.equal(diagnosisSummary(null).label, '无运行结果')
  assert.equal(diagnosisSummary({ hitCount: 0 }).label, '检索落空')
  assert.equal(diagnosisSummary({ hitCount: 1, recallAtK: { 'recall@5': 0.3 } }).label, '部分命中')
  assert.equal(diagnosisSummary({ hitCount: 1, recallAtK: { 'recall@5': 1 } }).label, '命中正常')
})

test('diagnosisSummary 对无答案/越界题不按 recall 判失败', () => {
  const unanswerable = diagnosisSummary({ hits: [{ knowledgeId: 'x' }] }, { answerability: 'unanswerable_in_scope' })
  assert.equal(unanswerable.label, '同域无答案')
  assert.equal(unanswerable.tone, 'warn')
  assert.match(unanswerable.text, /不按 recall 判失败/)
  assert.equal(diagnosisSummary({ hits: [] }, { answerability: 'out_of_scope' }).tone, 'ok')
})

test('hitRows 标记 forbidden 块', () => {
  const rows = hitRows({ hits: [{ knowledgeId: 'secret', title: '机密' }] }, {
    ...record,
    qrels: [{ knowledgeId: 'secret', role: 'forbidden', relevance: -1 }]
  })
  assert.equal(rows[0].forbidden, true)
})
