import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

// 检索评估的「范围切换 + 运行完成刷新」装配守卫。
// 两个事故都发生在装配/回调层：列表残留上一库数据、刷新异常冒泡到全局错误边界。

const read = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8')

test('eval cases API 支持 scopeKbId，避免单库切换后读到上一个库的集合', () => {
  const src = read('src/api/reveval.js')
  assert.match(src, /getEvalCases = \(\{[\s\S]*scopeKbId/)
  assert.match(src, /if \(scopeKbId\) qs\.set\('scopeKbId', scopeKbId\)/)
})

test('评估页切范围时清空旧范围状态，并按新范围重拉用例与历史', () => {
  const src = read('src/views/EvaluationPage.vue')
  assert.match(src, /ov\.caseState\.rows = \[\]/)
  assert.match(src, /ov\.selectedCaseIds\.value = \[\]/)
  assert.match(src, /hist\.history\.rows = \[\]/)
  assert.match(src, /await ov\.loadCases\(1\)/)
  assert.match(src, /await hist\.loadHistory\(1\)/)
})

test('运行完成回调捕获刷新异常，不把 Promise rejection 交给 Vue errorHandler', () => {
  const src = read('src/views/eval/useEvalLab.js')
  assert.match(src, /const finishRun = async \(\) => \{[\s\S]*try \{[\s\S]*await loadOverview\(\)[\s\S]*await loadHistory\(1\)/)
  assert.match(src, /if \(!experiment\.running\) \{[\s\S]*await finishRun\(\)/)
  assert.match(src, /message\.warning\('实验已完成，刷新结果时出错/)
  assert.match(src, /message\.warning\('实验状态刷新失败，下次轮询重试/)
})

test('分群指标模板对空值安全，避免运行完成后访问 null.length', () => {
  const src = read('src/views/eval/EvalLabPane.vue')
  assert.match(src, /v-if="activeSegments\?\.length"/)
  assert.doesNotMatch(src, /v-if="activeSegments\.length"/)
})

test('单库生成空集时给出可操作提示，不再报告成功', () => {
  const src = read('src/views/eval/useEvalOverview.js')
  assert.match(src, /count === 0/)
  assert.match(src, /已生成空评估集/)
})

test('单库范围下新建/导入用例带上目标评估集，避免写回全库集', () => {
  const api = read('src/api/reveval.js')
  assert.match(api, /importEvalCases = \(\{ setId, scopeKbId, cases \}\)/)
  const src = read('src/views/eval/useEvalOverview.js')
  assert.match(src, /const body = \{\s*setId: setInfo\.value\?\.id,/)
  assert.match(src, /importEvalCases\(\{ setId: setInfo\.value\?\.id, cases \}\)/)
})
