import test from 'node:test'
import assert from 'node:assert/strict'
import { isEvalCaseRunnable } from '../src/views/eval/evalFormat.js'

test('只有启用、已确认且有答案的用例可运行', () => {
  assert.equal(isEvalCaseRunnable({
    enabled: 1, needsReview: 0, answerability: 'answerable_in_scope'
  }), true)
  assert.equal(isEvalCaseRunnable({
    enabled: 0, needsReview: 0, answerability: 'answerable_in_scope'
  }), false)
  assert.equal(isEvalCaseRunnable({
    enabled: 1, needsReview: 1, answerability: 'answerable_in_scope'
  }), false)
  assert.equal(isEvalCaseRunnable({
    enabled: 1, needsReview: 0, answerability: 'unanswerable_in_scope'
  }), false)
})
