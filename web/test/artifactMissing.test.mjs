import test from 'node:test'
import assert from 'node:assert/strict'
import {
  isArtifactMissing, markArtifactMissing, isMissingStatus, resourceStatusOf
} from '../src/utils/artifactMissing.js'

// 「资源不存在就不要重复请求」的共享判据：
// 服务端 fileMissing 直接认定；运行时按 id / 去签名地址记住缺失，换签或重挂载后仍命中。

test('服务端标记的 fileMissing 直接视为缺失，没有该字段的历史数据不误判', () => {
  assert.equal(isArtifactMissing({ id: 'a1', fileMissing: true }), true)
  assert.equal(isArtifactMissing({ id: 'a2', fileMissing: false }), false)
  assert.equal(isArtifactMissing({ id: 'a3' }), false)
})

test('运行时确认的缺失按 id 记住，换签后的同一产物仍命中', () => {
  markArtifactMissing({ id: 'a4', url: '/ai/artifacts/a4/page.html?expire=1&sig=old' })
  assert.equal(isArtifactMissing({ id: 'a4', url: '/ai/artifacts/a4/page.html?expire=2&sig=new' }), true)
  assert.equal(isArtifactMissing({ id: 'other', url: '/ai/artifacts/other/page.html' }), false)
})

test('无 id 的条目按去掉签名参数的地址记住', () => {
  markArtifactMissing({ url: '/ai/artifacts/u1/legacy.png?expire=1&sig=abc' })
  assert.equal(isArtifactMissing({ url: '/ai/artifacts/u1/legacy.png?expire=9&sig=xyz' }), true)
  assert.equal(isArtifactMissing({ url: '/ai/artifacts/u1/other.png?expire=1&sig=abc' }), false)
})

test('只有 404/410 认定为资源不存在，401/403/5xx 不记缺失', () => {
  assert.equal(isMissingStatus(404), true)
  assert.equal(isMissingStatus(410), true)
  assert.equal(isMissingStatus(0), false)
  assert.equal(isMissingStatus(undefined), false)
  assert.equal(isMissingStatus(401), false)
  assert.equal(isMissingStatus(403), false)
  assert.equal(isMissingStatus(500), false)
})

test('resourceStatusOf 在无条目/非法入参时返回 0 而不抛错', () => {
  assert.equal(resourceStatusOf(''), 0)
  assert.equal(resourceStatusOf(null), 0)
  assert.equal(resourceStatusOf('/definitely/not/a/real/path'), 0)
})
