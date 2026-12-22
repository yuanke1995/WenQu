// @ts-check
import test from 'node:test'
import assert from 'node:assert/strict'
import { health } from '../src/views/providers/useProviderList.js'

const base = { enabled: true, quotaBlocked: false, verifyStatus: null, lastVerifyMs: 12, verifyMessage: null }

test('网关不提供 /v1/models：unsupported 是中性「无法核验」，不落入异常红档', () => {
  const h = health({ ...base, verifyStatus: 'unsupported', verifyMessage: '网关未提供 /v1/models（HTTP 404）' })
  assert.equal(h.key, 'unsupported')
  assert.equal(h.cls, 'idle')
  assert.equal(h.label, '无法核验')
  assert.equal(h.tip, '网关未提供 /v1/models（HTTP 404）')
})

test('其余核验状态口径不变', () => {
  assert.equal(health({ ...base, verifyStatus: 'ok' }).cls, 'ok')
  assert.equal(health({ ...base, verifyStatus: 'rejected' }).cls, 'bad')
  assert.equal(health({ ...base, verifyStatus: 'unreachable' }).cls, 'bad')
  assert.equal(health({ ...base, verifyStatus: 'expired' }).cls, 'bad')
})
