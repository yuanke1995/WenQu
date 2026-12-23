import test from 'node:test'
import assert from 'node:assert/strict'
import {
  inboxKindLabel, inboxKindClass, inboxStatusLabel, inboxStatusClass,
  inboxQueued, inboxVisible, inboxForMember, inboxForLead, inboxTime
} from '../src/chat/teamInbox.js'

const items = [
  { id: 'i1', memberSessionId: 'c1', memberName: 'a', kind: 'SPAWN', status: 'QUEUED', createdAt: 1700000000000 },
  { id: 'i2', memberSessionId: 'c1', memberName: 'a', kind: 'MESSAGE', status: 'APPLIED', createdAt: 1700000001000 },
  { id: 'i3', memberSessionId: 'root', memberName: 'lead', kind: 'TASK_SETTLED', status: 'QUEUED' },
  { id: 'i4', memberSessionId: 'c1', memberName: 'a', kind: 'ASSIGN', status: 'DROPPED' }
]

test('kind/status 文案与样式类', () => {
  assert.equal(inboxKindLabel('SPAWN'), '入队')
  assert.equal(inboxKindLabel('ASSIGN'), '新任务')
  assert.equal(inboxKindLabel('TASK_SETTLED'), '任务结果')
  assert.equal(inboxKindLabel('UNKNOWN'), '成员消息')
  assert.equal(inboxKindClass('MESSAGE'), 'message')
  assert.equal(inboxStatusLabel('QUEUED'), '排队中')
  assert.equal(inboxStatusLabel('APPLIED'), '本轮已读')
  assert.equal(inboxStatusLabel('FAILED'), '投递失败')
  assert.equal(inboxStatusClass('FAILED'), 'failed')
})

test('过滤：queued / 成员 / lead / 可见项', () => {
  assert.deepEqual(inboxQueued(items).map(i => i.id), ['i1', 'i3'])
  assert.deepEqual(inboxForMember(items, 'c1').map(i => i.id), ['i1', 'i2', 'i4'])
  assert.deepEqual(inboxForLead(items).map(i => i.id), ['i3'])
  assert.deepEqual(inboxVisible(items, false).map(i => i.id), ['i1', 'i3'])
  assert.deepEqual(inboxVisible(items, true).map(i => i.id), ['i1', 'i3', 'i2'])
})

test('时间格式：0 返回空串，毫秒转 HH:mm:ss', () => {
  assert.equal(inboxTime(0), '')
  assert.equal(inboxTime(''), '')
  assert.match(inboxTime(1700000000000), /^\d{2}:\d{2}:\d{2}$/)
})
