import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  failureKindText, isFailureResult, regressionStatusText,
  regressionStatusTone, sourceText
} from '../src/views/eval/evalFormat.js'

const read = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8')
const readRepo = file => readFileSync(new URL(`../../${file}`, import.meta.url), 'utf8')

test('失败样本口径与后端一致：有答案看 recall，非有答案看检索证据', () => {
  assert.equal(isFailureResult({ answerability: 'answerable_in_scope', recallAtK: { 'recall@5': 0 }, firstRank: 0 }), true)
  assert.equal(isFailureResult({ answerability: 'answerable_in_scope', recallAtK: { 'recall@5': 0.25 }, firstRank: 2 }), true)
  assert.equal(isFailureResult({ answerability: 'answerable_in_scope', recallAtK: { 'recall@5': 1 }, firstRank: 1 }), false)
  assert.equal(isFailureResult({ answerability: 'out_of_scope', hits: [{ knowledgeId: 'k1' }], firstRank: 0 }), true)
  assert.equal(isFailureResult({ answerability: 'permission_denied', hits: [], firstRank: 0 }), false)
  assert.equal(isFailureResult({ answerability: 'answerable_in_scope', recallAtK: { 'recall@5': 0 }, error: 'boom' }), false)
  assert.equal(isFailureResult(null), false)
})

test('失败类型与回归状态文案可读', () => {
  assert.equal(failureKindText({ answerability: 'answerable_in_scope', recallAtK: { 'recall@5': 0 } }), '完全落空')
  assert.equal(failureKindText({ answerability: 'answerable_in_scope', recallAtK: { 'recall@5': 0.25 } }), '部分命中')
  assert.equal(failureKindText({ answerability: 'unanswerable_in_scope', recallAtK: { 'recall@5': 0 } }), '无答案误答')
  assert.equal(failureKindText({ failureKind: 'miss', answerability: 'answerable_in_scope' }), '完全落空')
  assert.equal(failureKindText({ failureKind: 'false_answer', answerability: 'out_of_scope' }), '无答案误答')
  assert.equal(regressionStatusText('create'), '将新建')
  assert.equal(regressionStatusText('tag'), '将纳入回归')
  assert.equal(regressionStatusText('blocked'), '需先修复标签')
  assert.equal(regressionStatusTone('blocked'), 'warn')
  assert.equal(sourceText('regression'), '失败回流')
})

test('前后端回流端点与页面接线完整', () => {
  const api = read('src/api/reveval.js')
  assert.match(api, /previewEvalRegression/)
  assert.match(api, /createEvalRegression/)
  assert.match(api, /\/eval\/regression\/preview/)
  assert.match(api, /\/eval\/regression\/cases/)

  const page = read('src/views/EvaluationPage.vue')
  assert.match(page, /useEvalRegression/)
  assert.match(page, /EvalRegressionModal/)
  assert.match(page, /\.\.\.reg/)

  assert.match(read('src/views/eval/EvalLabPane.vue'), /openRegression/)
  assert.match(read('src/views/eval/EvalDiagnosisDrawer.vue'), /isFailureResult/)
  assert.match(read('src/views/eval/EvalRegressionModal.vue'), /纳入所选/)
  assert.match(read('src/views/eval/useEvalOverview.js'), /key: 'regression'/)

  // VO 化后 Controller 只依赖 Facade，regressionService 挪进 EvaluationCatalogFacade
  const controller = readRepo('src/main/java/com/wenqu/ai/controller/EvaluationController.java')
  assert.match(controller, /regression\/preview/)
  assert.match(controller, /regression\/cases/)

  const catalogFacade = readRepo('src/main/java/com/wenqu/ai/service/evalapi/EvaluationCatalogFacade.java')
  assert.match(catalogFacade, /regressionService/)
  assert.match(catalogFacade, /regressionService\.preview/)
  assert.match(catalogFacade, /regressionService\.create/)

  const catalog = readRepo('src/main/java/com/wenqu/ai/service/eval/RetrievalEvalCatalogService.java')
  assert.match(catalog, /REGRESSION_TAG/)
  assert.match(catalog, /appendRegressionCase/)

  const runService = readRepo('src/main/java/com/wenqu/ai/service/eval/RetrievalEvalRunService.java')
  assert.match(runService, /case "regression"/)
})
