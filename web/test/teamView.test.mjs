import test from 'node:test'
import assert from 'node:assert/strict'
import {
  buildWorkItems, buildTaskFlow, feedDisplayItems, teamSummary, pendingOfMember,
  currentTaskOf, displayNameOf, avatarAgentOfMember
} from '../src/chat/teamView.js'
import { memberIsBusy, taskStateLabel, taskStateBarClass, memberStateLabel, teamChipVisible } from '../src/chat/teamStatus.js'

const members = [
  { sessionId: 'm1', name: '取数助手', memberName: '取数助手', state: 'WAITING' },
  { sessionId: 'm2', name: '数据核对助手', memberName: '数据核对助手', state: 'WAITING' },
  { sessionId: 'm3', name: '分析师', memberName: '分析师', state: 'IDLE' },
  { sessionId: 'm4', name: '写手', memberName: '写手', state: 'STOPPED' }
]
const tasks = {
  nodes: [
    { id: 'task-1', subject: '周销售 SQL 汇总', state: 'IN_PROGRESS', ownerName: '取数助手' },
    { id: 'task-2', subject: '口径核对', state: 'READY', ownerName: '数据核对助手' },
    { id: 'task-3', subject: '渠道归因', state: 'COMPLETED', ownerName: '分析师', result: '下滑 18.4%' }
  ],
  edges: []
}
const pending = [{ approvalId: 'a1', memberSessionId: 'm2', memberName: '数据核对助手', tool: 'w_q_sql_query', createdAt: Date.now() }]
const feed = [
  { kind: 'task', taskId: 'task-1', subject: '周销售 SQL 汇总', ekind: 'claimed', detail: '开始执行：读取 sales_order.csv', at: '2026-12-22 22:00:00' },
  { kind: 'message', from: '取数助手', to: '数据核对助手', text: '明细已拉到', at: '2026-12-22 22:01:00' }
]

test('状态词单一真源：WAITING 视为执行中、STOPPED 非忙碌', () => {
  assert.equal(memberIsBusy('WAITING'), true)
  assert.equal(memberIsBusy('STOPPED'), false)
  assert.equal(memberStateLabel('SUSPENDED'), '已暂停')
  assert.equal(taskStateLabel('IN_PROGRESS'), '执行中')
  assert.equal(taskStateBarClass('PENDING'), 'wait')
})

test('输入框团队 chip：仅显式开启展示，聊天意图静默开启不展示', () => {
  assert.equal(teamChipVisible({ ready: true, enabled: true, chip: true }), true)
  assert.equal(teamChipVisible({ ready: true, enabled: true, chip: false }), false)
  assert.equal(teamChipVisible({ ready: false, enabled: true, chip: true }), false)
  assert.equal(teamChipVisible(null), false)
})

test('总览正在发生：忙碌或有待确认的成员入选，副行给出待确认/当前事件', () => {
  const items = buildWorkItems(members, tasks, pending, feed)
  assert.deepEqual(items.map(i => i.member.sessionId), ['m1', 'm2'])
  assert.equal(items[0].title, '周销售 SQL 汇总')
  assert.equal(items[0].step, '开始执行：读取 sales_order.csv')
  assert.equal(items[1].kind, 'wait')
  assert.equal(items[1].step, '等待确认：w_q_sql_query')
})

test('任务流程与汇总：完成项带结果、计数与分段色正确', () => {
  const flow = buildTaskFlow(tasks, members, feed)
  assert.equal(flow[2].node.result, '下滑 18.4%')
  assert.equal(flow[2].owner.sessionId, 'm3')
  const s = teamSummary(members, tasks, pending)
  assert.equal(s.memberCount, 4)
  assert.equal(s.busy, 2)
  assert.equal(s.stopped, 1)
  assert.equal(s.pending, 1)
  assert.equal(s.total, 3)
  assert.equal(s.done, 1)
  assert.deepEqual(s.segments, ['prog', 'ready', 'done'])
})

test('动态与成员归属：消息/任务统一形状，owner 精确匹配成员键', () => {
  const items = feedDisplayItems(feed)
  assert.equal(items[0].kind, 'task')
  assert.equal(items[1].kind, 'msg')
  assert.equal(items[1].tag, '消息')
  assert.equal(currentTaskOf(members[0], tasks).id, 'task-1')
  assert.equal(pendingOfMember(members[1], pending).length, 1)
  assert.equal(displayNameOf(members[0]), '取数助手')
})

test('成员头像：问渠品牌标/无图标回退首字，仅带自己图标的智能体才用头像', () => {
  const agents = [
    { id: 'a-wenqu', name: '问渠', isBuiltin: 1, icon: '' },
    { id: 'a-brand', name: '品牌', isBuiltin: 1, icon: 'wenqu' },
    { id: 'a-emoji', name: '分析师', icon: '🧑‍💻' }
  ]
  assert.equal(avatarAgentOfMember({ agentId: 'a-wenqu' }, agents), null)
  assert.equal(avatarAgentOfMember({ agentId: 'a-brand' }, agents), null)
  assert.equal(avatarAgentOfMember({ agentId: 'a-emoji' }, agents), agents[2])
  assert.equal(avatarAgentOfMember({ agentId: 'unknown' }, agents), null)
})
