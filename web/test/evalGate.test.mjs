import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { gateText, gateTone, gateBreaches, gateCheckText } from '../src/views/eval/evalFormat.js'

const read = p => readFileSync(new URL(p, import.meta.url), 'utf8')

test('门禁五态文案与色调一一对应', () => {
  assert.equal(gateText('blocked'), '门禁阻断')
  assert.equal(gateTone('blocked'), 'err')
  assert.equal(gateText('warn'), '门禁告警')
  assert.equal(gateTone('warn'), 'warn')
  assert.equal(gateText('pass'), '门禁通过')
  assert.equal(gateTone('pass'), 'ok')
  assert.equal(gateText('exempted'), '已人工豁免')
  assert.equal(gateText(undefined), '未判定')
})

test('只列出越过阈值的检查项，并给出基线→本次说明', () => {
  const gate = {
    checks: [
      { key: 'recall@5', label: 'recall@5', baseline: 0.8, current: 0.7, delta: -0.1, threshold: 0.05, breach: true },
      { key: 'nDCG@10', label: 'nDCG@10', baseline: 0.7, current: 0.7, delta: 0, threshold: 0.05, breach: false }
    ]
  }
  assert.equal(gateBreaches(gate).length, 1)
  assert.equal(gateCheckText(gate.checks[0]), 'recall@5 0.800 → 0.700（-0.100，阈值 0.050）')
})

test('豁免入口走服务端门禁端点且必须带 runId', () => {
  const api = read('../src/api/reveval.js')
  assert.match(api, /exemptEvalGate = \(id, reason\)/)
  assert.match(api, /\/gate\/exempt/)
  const hook = read('../src/views/eval/useEvalGate.js')
  assert.match(hook, /reason\.length < 4/)
  assert.match(hook, /await reload\(\)/)
})
