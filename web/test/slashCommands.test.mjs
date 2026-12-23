import test from 'node:test'
import assert from 'node:assert/strict'
import { ref } from 'vue'
import { useSlashCommands } from '../src/chat/useSlashCommands.js'

const flush = async () => {
  await Promise.resolve()
  await Promise.resolve()
  await new Promise(r => setTimeout(r, 0))
}

const teamVo = {
  name: 'team', aliases: ['团队'], title: '智能体团队', description: '开启当前会话的智能体团队',
  argsHint: '', executor: 'server', requiresSession: true, mutates: true, icon: 'team'
}

const make = (over = {}) => {
  const calls = { list: [], exec: [], teamRefresh: [] }
  const notes = { info: [], success: [], error: [] }
  const sid = ref('s1')
  const loading = ref(false)
  const ctx = {
    api: {
      listSlashCommands: s => { calls.list.push(s); return over.list ? over.list(s) : Promise.resolve([teamVo]) },
      executeSlashCommand: (s, line) => {
        calls.exec.push([s, line])
        return over.exec ? over.exec(s, line)
          : Promise.resolve({ kind: 'success', text: '已开启智能体团队', effects: { team: true } })
      }
    },
    sessionId: () => sid.value,
    loading: () => loading.value,
    notify: {
      info: t => notes.info.push(t),
      success: t => notes.success.push(t),
      error: t => notes.error.push(t)
    },
    icons: { RobotOutlined: 'RobotIcon', ThunderboltOutlined: 'BoltIcon' },
    onTeamRefresh: s => calls.teamRefresh.push(s)
  }
  return { ctx, calls, notes, sid, loading }
}

test('目录拉取后映射为面板命令（含默认图标与 run）', async () => {
  const { ctx } = make()
  const slash = useSlashCommands(ctx)
  await flush()
  const list = slash.serverCommands.value
  assert.equal(list.length, 1)
  assert.equal(list[0].cmd, 'team')
  assert.equal(list[0].name, '智能体团队')
  assert.deepEqual(list[0].aliases, ['团队'])
  assert.equal(list[0].args, false)
  assert.equal(list[0].icon, 'RobotIcon')
  assert.equal(typeof list[0].run, 'function')
})

test('面板执行：调 executeSlashCommand；有 effects 的成功不弹 toast，只触发 team 刷新', async () => {
  const { ctx, calls, notes } = make()
  const slash = useSlashCommands(ctx)
  await flush()
  slash.serverCommands.value[0].run('')
  await flush()
  assert.deepEqual(calls.exec, [['s1', '/team']])
  assert.deepEqual(notes.success, [])
  assert.deepEqual(calls.teamRefresh, ['s1'])
})

test('无 effects 的成功命令仍弹成功提示', async () => {
  const { ctx, notes } = make({ exec: () => Promise.resolve({ kind: 'success', text: '已执行', effects: {} }) })
  const slash = useSlashCommands(ctx)
  await flush()
  slash.tryRunInline('/team')
  await flush()
  assert.deepEqual(notes.success, ['已执行'])
})

test('inline 拦截：/team 无参即开启；别名 /团队 同样命中', async () => {
  const { ctx, calls } = make()
  const slash = useSlashCommands(ctx)
  await flush()
  assert.equal(slash.tryRunInline('/team'), true)
  await flush()
  assert.deepEqual(calls.exec[0], ['s1', '/team'])

  assert.equal(slash.tryRunInline('/团队'), true)
  await flush()
  assert.deepEqual(calls.exec[1], ['s1', '/team'])
})

test('inline 未命中：路径/未知命令返回 false，不执行也不提示', async () => {
  const { ctx, calls, notes } = make()
  const slash = useSlashCommands(ctx)
  await flush()
  for (const t of ['/Users/a/b', '/plan 出计划', '普通问题', '/']) {
    assert.equal(slash.tryRunInline(t), false, t)
  }
  await flush()
  assert.equal(calls.exec.length, 0)
  assert.equal(notes.error.length, 0)
  assert.equal(notes.info.length, 0)
})

test('inline 生成中拦截：提示并返回 true，不执行命令', async () => {
  const { ctx, calls, notes, loading } = make()
  const slash = useSlashCommands(ctx)
  await flush()
  loading.value = true
  assert.equal(slash.tryRunInline('/team on'), true)
  await flush()
  assert.equal(calls.exec.length, 0)
  assert.ok(notes.info.some(t => /生成中/.test(t)))
})

test('执行结果 kind=error / 接口抛错都转 error 提示', async () => {
  const { ctx, notes } = make({ exec: () => Promise.resolve({ kind: 'error', text: '用法：/team（无需参数）', effects: {} }) })
  const slash = useSlashCommands(ctx)
  await flush()
  slash.tryRunInline('/team xx')
  await flush()
  assert.deepEqual(notes.error, ['用法：/team（无需参数）'])

  const failing = make({ exec: () => Promise.reject(new Error('网络请求没有成功，请检查网络后重试')) })
  const slash2 = useSlashCommands(failing.ctx)
  await flush()
  slash2.tryRunInline('/team on')
  await flush()
  assert.deepEqual(failing.notes.error, ['网络请求没有成功，请检查网络后重试'])
})

test('目录拉取失败降级为仅本地命令（不抛错，未命中照常发问）', async () => {
  const { ctx, calls, notes } = make({ list: () => Promise.reject(new Error('boom')) })
  const slash = useSlashCommands(ctx)
  await flush()
  assert.deepEqual(slash.serverCommands.value, [])
  assert.equal(slash.tryRunInline('/team on'), false)
  assert.equal(calls.exec.length, 0)
  assert.equal(notes.error.length, 0)
})

test('会话出现后重新拉目录；同一种目录态不重复请求', async () => {
  const { ctx, calls, sid } = make({ list: s => Promise.resolve(s ? [teamVo] : []) })
  const slash = useSlashCommands(ctx)
  await flush()
  assert.deepEqual(calls.list, ['s1'])
  assert.equal(slash.serverCommands.value.length, 1)
  await slash.load('s1')
  assert.equal(calls.list.length, 1)

  sid.value = ''
  await flush()
  assert.deepEqual(calls.list, ['s1', ''])
  assert.equal(slash.serverCommands.value.length, 0)
})
