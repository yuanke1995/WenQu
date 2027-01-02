import test from 'node:test'
import assert from 'node:assert/strict'
import { EVENT_META, EVENT_ORDER, VERIFY_SNIPPET, testMessage, fmtTime } from '../src/views/agents/webhook/webhookCopy.js'

test('事件目录覆盖方案全部事件并带幂等键', () => {
  for (const ev of [...EVENT_ORDER, 'webhook.test']) {
    assert.ok(EVENT_META[ev], ev)
    assert.ok(EVENT_META[ev].label, ev + '.label')
    assert.ok(EVENT_META[ev].idempotent, ev + '.idempotent')
  }
  assert.equal(EVENT_ORDER.length, 6)
})

test('用户可见文案不含开发术语', () => {
  const text = JSON.stringify(EVENT_META) + VERIFY_SNIPPET
  assert.ok(!/payload|schema|fail-loud|topK|embedding/i.test(JSON.stringify(EVENT_META)))
  assert.ok(text.includes('raw'))
})

test('测试结果文案按状态给可读建议', () => {
  assert.match(testMessage({ ok: true, status: 200, durationMs: 62 }), /测试送达 · HTTP 200 · 62 ms/)
  assert.match(testMessage({ ok: false, status: 0, error: '连接超时' }), /连接失败：连接超时/)
  assert.match(testMessage({ ok: false, status: 404, durationMs: 10 }), /接收方拒绝（HTTP 404）/)
  assert.match(testMessage({ ok: false, status: 502, durationMs: 10000 }), /接收方异常（HTTP 502 · 10000 ms）/)
})

test('时间格式化兼容 ISO 与空值', () => {
  assert.equal(fmtTime(null), '—')
  assert.match(fmtTime('2027-01-02T10:21:33'), /\d{2}:\d{2}:\d{2}/)
})
