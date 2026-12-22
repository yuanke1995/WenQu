import test from 'node:test'
import assert from 'node:assert/strict'
import {
  getCachedAgents, loadAgentsShared, getEnabled, setEnabled, getPanel, setPanel, resetTeamPanelCache
} from '../src/chat/teamPanelCache.js'

test('团队缓存：开关与面板数据按账号+会话隔离', () => {
  resetTeamPanelCache()
  setEnabled('u1', 's1', true)
  setEnabled('u1', 's2', false)
  setEnabled('u2', 's1', false)
  assert.equal(getEnabled('u1', 's1'), true)
  assert.equal(getEnabled('u1', 's2'), false)
  assert.equal(getEnabled('u2', 's1'), false)
  assert.equal(getEnabled('u1', 'unknown'), undefined)

  setPanel('u1', 's1', { members: [{ sessionId: 's1' }], tasks: { nodes: [], edges: [] }, messages: [], feed: [] })
  assert.deepEqual(getPanel('u1', 's1').members, [{ sessionId: 's1' }])
  assert.equal(getPanel('u2', 's1'), undefined)
})

test('团队缓存：清空后账号数据不残留', () => {
  resetTeamPanelCache()
  setEnabled('u1', 's1', true)
  setPanel('u1', 's1', { members: [{ sessionId: 'x' }], tasks: { nodes: [], edges: [] }, messages: [], feed: [] })
  resetTeamPanelCache()
  assert.equal(getEnabled('u1', 's1'), undefined)
  assert.equal(getPanel('u1', 's1'), undefined)
})

test('团队缓存：智能体清单按账号缓存，并发调用共享同一请求', async () => {
  resetTeamPanelCache()
  let calls = 0
  let resolveFirst
  const listAgents = () => {
    calls++
    return new Promise(resolve => { resolveFirst = () => resolve({ data: [{ id: 1, name: 'a' }] }) })
  }
  const listConsultable = () => Promise.resolve([])

  const p1 = loadAgentsShared('u1', { listAgents, listConsultable })
  const p2 = loadAgentsShared('u1', { listAgents, listConsultable })
  assert.equal(calls, 1)
  resolveFirst()
  const [a1, a2] = await Promise.all([p1, p2])
  assert.deepEqual(a1, [{ id: 1, name: 'a' }])
  assert.deepEqual(a2, [{ id: 1, name: 'a' }])
  assert.deepEqual(getCachedAgents('u1'), [{ id: 1, name: 'a' }])

  // 命中缓存后不再请求
  const cached = await loadAgentsShared('u1', { listAgents, listConsultable })
  assert.deepEqual(cached, [{ id: 1, name: 'a' }])
  assert.equal(calls, 1)

  // 另一个账号独立拉取
  await loadAgentsShared('u2', {
    listAgents: () => Promise.resolve({ data: [{ id: 2, name: 'b' }] }),
    listConsultable: () => Promise.resolve([])
  })
  assert.deepEqual(getCachedAgents('u2'), [{ id: 2, name: 'b' }])
  assert.deepEqual(getCachedAgents('u1'), [{ id: 1, name: 'a' }])
})

test('团队缓存：管理端清单失败回退可咨询清单；失败不写缓存', async () => {
  resetTeamPanelCache()
  const arr = await loadAgentsShared('u1', {
    listAgents: () => Promise.reject(new Error('403')),
    listConsultable: () => Promise.resolve([{ id: 3, name: 'c' }])
  })
  assert.deepEqual(arr, [{ id: 3, name: 'c' }])
  assert.deepEqual(getCachedAgents('u1'), [{ id: 3, name: 'c' }])

  resetTeamPanelCache()
  const empty = await loadAgentsShared('u2', {
    listAgents: () => Promise.reject(new Error('403')),
    listConsultable: () => Promise.reject(new Error('403'))
  })
  assert.deepEqual(empty, [])
  assert.deepEqual(getCachedAgents('u2'), [])
})