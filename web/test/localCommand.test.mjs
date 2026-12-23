import test from 'node:test'
import assert from 'node:assert/strict'
import { parseLocalCommand } from '../src/chat/localCommand.js'

test('/goal 与别名 /目标：同一入口，可带任务原文', () => {
  for (const raw of ['/goal', '/目标']) {
    assert.deepEqual(parseLocalCommand(raw), { kind: 'goal', task: '' }, raw)
  }
  assert.deepEqual(parseLocalCommand('/goal 把这份材料整理成报告'), { kind: 'goal', task: '把这份材料整理成报告' })
  assert.deepEqual(parseLocalCommand('/目标   整理报告  '), { kind: 'goal', task: '整理报告' })
  assert.deepEqual(parseLocalCommand('/GOAL 大小写不敏感'), { kind: 'goal', task: '大小写不敏感' })
})

test('/plan 与 /计划：可带任务原文', () => {
  assert.deepEqual(parseLocalCommand('/plan'), { kind: 'plan', task: '' })
  assert.deepEqual(parseLocalCommand('/计划 先出个方案'), { kind: 'plan', task: '先出个方案' })
  assert.deepEqual(parseLocalCommand('/PLAN  Case Keep'), { kind: 'plan', task: 'Case Keep' })
})

test('非命令、相似词与已退役的 /deep、/深度 不命中', () => {
  for (const raw of ['/deep 做个调研', '/深度 整理', '/DEEP', '/deepseek 不是命令', '/planning 不是命令', '/Users/a/b', '/foo', 'goal 没有斜杠', '', '/']) {
    assert.equal(parseLocalCommand(raw), null, raw)
  }
})
