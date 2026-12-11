import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  governanceItemRows, governanceRowDetail, governanceScopeText,
  governanceStatusText, governanceStatusTone
} from '../src/views/eval/evalFormat.js'

const read = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8')

test('三类清单按固定顺序摊平，并带上类型徽标', () => {
  const rows = governanceItemRows({
    stale: [{ caseId: 'c1', question: 'Q1', staleIds: ['k1'] }],
    unverified: [{ caseId: 'c2', question: 'Q2' }, { caseId: 'c3', question: 'Q3' }],
    falseAnswer: [{ caseId: 'c4', question: 'Q4' }]
  })
  assert.deepEqual(rows.map(r => r.kind), ['stale', 'unverified', 'unverified', 'falseAnswer'])
  assert.equal(rows[0].tag, '失效 gold')
  assert.equal(rows[1].tag, '弱监督未确认')
  assert.equal(rows[3].tag, '无答案误答')
})

test('空报告与缺字段不会抛错', () => {
  assert.deepEqual(governanceItemRows(null), [])
  assert.deepEqual(governanceItemRows({ stale: null }), [])
})

test('条目详情分别说明失效块、待确认来源与误答证据', () => {
  assert.equal(governanceRowDetail({ kind: 'stale', staleIds: ['a', 'b'] }), '失效 2 个期望块')
  assert.match(governanceRowDetail({ kind: 'unverified', answerability: 'unanswerable_in_scope', caseSource: 'session' }),
    /同域无答案 · 历史引用/)
  assert.match(governanceRowDetail({ kind: 'falseAnswer', answerability: 'out_of_scope', evidenceCount: 3, firstRank: 2 }),
    /越界 · 检索到 3 块 · 首个期望块 #2/)
})

test('治理状态与范围文案', () => {
  assert.equal(governanceStatusText('none'), '尚未扫描')
  assert.equal(governanceStatusTone('error'), 'err')
  assert.equal(governanceScopeText(null, []), '全部知识库')
  assert.equal(governanceScopeText('kb1', [{ id: 'kb1', name: '制度库' }]), '制度库')
})

test('治理 API、装配页与扫描动作接线完整', () => {
  const api = read('src/api/reveval.js')
  assert.match(api, /getEvalGovernanceLatest/)
  assert.match(api, /scanEvalGovernance/)
  assert.match(api, /\/eval\/governance\/scan/)

  const page = read('src/views/EvaluationPage.vue')
  assert.match(page, /useEvalGovernance/)
  assert.match(page, /EvalGovernancePane/)
  assert.match(page, /key === 'governance'/)
  assert.match(page, /caseState\.keyword = row\.question/)

  const hook = read('src/views/eval/useEvalGovernance.js')
  assert.match(hook, /await scanEvalGovernance/)
  assert.match(hook, /scopeKbId\.value/)
  assert.match(read('src/views/eval/EvalGovernancePane.vue'), /activeTab === 'governance'/)
})
