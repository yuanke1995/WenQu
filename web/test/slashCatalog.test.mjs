import test from 'node:test'
import assert from 'node:assert/strict'
import {
  parseSlashLine, matchSlashCommand, serverCommandShape, mergeSlashCommands
} from '../src/chat/slashCatalog.js'

test('parseSlashLine：/name [args]，保留参数原文并 trim 两端', () => {
  assert.deepEqual(parseSlashLine('/team'), { name: 'team', args: '' })
  assert.deepEqual(parseSlashLine('  /team on  '), { name: 'team', args: 'on' })
  assert.deepEqual(parseSlashLine('/team   关  '), { name: 'team', args: '关' })
  assert.deepEqual(parseSlashLine('/deep 把这份材料整理成报告'), { name: 'deep', args: '把这份材料整理成报告' })
})

test('parseSlashLine：非 / 开头、空命令名都返回 null', () => {
  for (const raw of ['team on', '/', '  /  ', '', null, undefined]) {
    assert.equal(parseSlashLine(raw), null, String(raw))
  }
})

test('matchSlashCommand：按名字/别名大小写不敏感匹配，未命中返回 null', () => {
  const cmds = [
    { cmd: 'team', aliases: ['团队'] },
    { cmd: 'deep', aliases: ['深度'] },
    { name: '导出会话 Markdown' }
  ]
  assert.equal(matchSlashCommand({ name: 'TEAM', args: '' }, cmds).cmd, 'team')
  assert.equal(matchSlashCommand({ name: '团队', args: 'on' }, cmds).cmd, 'team')
  assert.equal(matchSlashCommand({ name: '深度', args: '' }, cmds).cmd, 'deep')
  assert.equal(matchSlashCommand({ name: 'Users', args: 'x' }, cmds), null)
  assert.equal(matchSlashCommand({ name: 'plan', args: '' }, cmds), null)
  assert.equal(matchSlashCommand(null, cmds), null)
  assert.equal(matchSlashCommand({ name: 'team' }, null), null)
})

test('serverCommandShape：VO → 面板命令形状', () => {
  const shape = serverCommandShape({
    name: 'team', aliases: ['团队'], title: '智能体团队', description: '开关',
    argsHint: '', requiresSession: true, mutates: true, icon: 'team'
  })
  assert.deepEqual(shape, {
    key: 'srv-team', cmd: 'team', aliases: ['团队'], name: '智能体团队', desc: '开关',
    args: false, icon: 'team', requiresSession: true, mutates: true
  })
  const bare = serverCommandShape({ name: 'x' })
  assert.equal(bare.name, 'x')
  assert.equal(bare.args, false)
  assert.deepEqual(bare.aliases, [])
})

test('mergeSlashCommands：服务端命令在前，重名/别名时本地优先', () => {
  const local = [
    { key: 'a', cmd: 'compact', run() {} },
    { key: 'b', cmd: 'deep', aliases: ['深度'], run() {} },
    { key: 'c', name: '新建会话', run() {} }
  ]
  const server = [
    { key: 'srv-team', cmd: 'team', aliases: ['团队'] },
    { key: 'srv-dup', cmd: 'compact', aliases: [] },
    { key: 'srv-dup2', cmd: 'foo', aliases: ['深度'] }
  ]
  const merged = mergeSlashCommands(server, local)
  assert.deepEqual(merged.map(c => c.key), ['srv-team', 'a', 'b', 'c'])
  assert.equal(mergeSlashCommands(undefined, local).length, 3)
  assert.equal(mergeSlashCommands(server, undefined).length, 3)
})
