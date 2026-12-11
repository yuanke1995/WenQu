import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

// P3-2 装配守卫：配置变更后的「预跑并对比」必须拿变更前那次体检的 runId 当基线，
// 否则 compare 会退化成「拿自己比自己」或被误挂到别的基线上。

const read = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8')

test('预跑前先记住旧报告的 runId，再跑、再用它做基线对比', () => {
  const src = read('src/views/EvaluationPage.vue')
  assert.match(src, /const baseId = ov\.overview\.value\?\.lastAutoReport\?\.runId/)
  assert.match(src, /const report = await doHealth\(\)/)
  assert.match(src, /hist\.compareRun\(\{ id: newId \}, baseId\)/)
})

test('体检动作回传报告（含 runId），否则装配层拿不到新运行', () => {
  const src = read('src/views/eval/useEvalOverview.js')
  assert.match(src, /await loadCases\(1\)[\s\S]*return r\.data/)
})

test('compareRun 支持显式基线覆盖，且拒绝自己比自己', () => {
  const src = read('src/views/eval/useEvalHistory.js')
  assert.match(src, /async function compareRun\(row, baseOverride\)/)
  assert.match(src, /const baseId = baseOverride \|\| rowBaseline\(row\)/)
  assert.match(src, /row\.id === baseId\) return null/)
})
