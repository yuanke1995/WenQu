import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { retrievalChanged } from '../src/components/kbRetrievalChange.js'

const read = file => readFileSync(new URL(`../${file}`, import.meta.url), 'utf8')

const base = {
  id: 'kb-1',
  queryParams: '{"vecThreshold":0.4}',
  parseParams: '{"chunkSize":800}',
  embeddingRef: 'bge-m3',
  graphEnabled: 1,
  graphModelRef: 'deepseek'
}

test('改名称/描述不触发检索参数变更', () => {
  const next = { ...base, name: '新名字', description: '新描述' }
  assert.equal(retrievalChanged(base, next), false)
})

test('检索参数、解析参数、向量模型、图谱开关任一变化都触发', () => {
  assert.equal(retrievalChanged(base, { ...base, queryParams: '{"vecThreshold":0.45}' }), true)
  assert.equal(retrievalChanged(base, { ...base, parseParams: '{"chunkSize":1200}' }), true)
  assert.equal(retrievalChanged(base, { ...base, embeddingRef: 'other-embed' }), true)
  assert.equal(retrievalChanged(base, { ...base, graphEnabled: 0 }), true)
  assert.equal(retrievalChanged(base, { ...base, graphModelRef: '' }), true)
})

test('null 与空串等价，避免没配过的字段误报', () => {
  const a = { queryParams: null, parseParams: '', embeddingRef: 'm', graphEnabled: null }
  const b = { queryParams: '', parseParams: null, embeddingRef: 'm', graphEnabled: '' }
  assert.equal(retrievalChanged(a, b), false)
})

test('保存前先跑基线再写库：确认框的回调顺序不能反', () => {
  const src = read('src/components/KnowledgeBaseEditModal.vue')
  assert.match(src, /Modal\.confirm\(\{[\s\S]*okText: '先跑基线再保存'/)
  assert.match(src, /onOk: async \(\) => \{[\s\S]*await runBaseline\(\)[\s\S]*await persist\(payload\)/)
  assert.match(src, /onCancel: \(\) => persist\(payload\)/)
})
