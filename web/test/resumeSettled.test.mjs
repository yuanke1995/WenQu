// 接流协议终态：/chat/resume 首帧 snapshot 说这一轮不在跑（running:false）时，服务端发完即关流，
// 这是正常收场而非断线——传输层不能把它判成 interrupted 再触发无限重挂。
import test from 'node:test'
import assert from 'node:assert/strict'
import { streamChatSse } from '../src/api/sse.js'
import { resumeChat } from '../src/api/chat.js'
import { createFrameHandlers } from '../src/chat/streamAnswerHandlers.js'

globalThis.document = {
  visibilityState: 'visible',
  addEventListener () {},
  removeEventListener () {},
}

const encoder = new TextEncoder()
const makeResponse = chunks => ({
  ok: true,
  status: 200,
  body: new ReadableStream({
    start (c) {
      for (const ch of chunks) c.enqueue(encoder.encode(ch))
      c.close()
    },
  }),
})

const tick = () => new Promise(r => setTimeout(r, 20))

test('SSE 内核：命中协议终态帧后关流，不回调 onDone/onError', async () => {
  const dones = []
  const errors = []
  const snaps = []
  streamChatSse(
    () => Promise.resolve(makeResponse(['data:{"type":"snapshot","content":"{\\"running\\":false}"}\n'])),
    {
      onDone: p => dones.push(p),
      onError: (e, kind) => errors.push([e, kind]),
      onSnapshot: p => snaps.push(p),
      isTerminalEvent: d => d.type === 'snapshot',
    }
  )
  await tick()
  assert.equal(snaps.length, 1)
  assert.deepEqual(errors, [], '终态帧后的关流不应报 interrupted')
  assert.deepEqual(dones, [], '也不应被当成正常 done 载荷回调')
})

test('resumeChat 传输契约：snapshot running:false 是终态帧，空跑收场不报断线', async () => {
  const errors = []
  const dones = []
  const snaps = []
  globalThis.fetch = () => Promise.resolve(makeResponse([
    'data:{"type":"snapshot","content":"{\\"running\\":false}"}\n',
  ]))
  resumeChat('s1', {
    onDone: p => dones.push(p),
    onError: (e, kind) => errors.push([e, kind]),
    onSnapshot: p => snaps.push(p),
  })
  await tick()
  assert.equal(snaps.length, 1)
  assert.deepEqual(errors, [])
  assert.deepEqual(dones, [])
})

test('SSE 内核：未命中终态帧的空关流仍按断线上报（原行为不变）', async () => {
  const errors = []
  streamChatSse(
    () => Promise.resolve(makeResponse([])),
    { onDone: () => {}, onError: (e, kind) => errors.push([e, kind]) }
  )
  await tick()
  assert.equal(errors.length, 1)
  assert.equal(errors[0][1], 'interrupted')
})

test('接流快照 running:false：处理层按历史收场（清掉气泡重试态、摘掉流）', () => {
  const msg = { loading: true, retrying: true }
  const st = { msg }
  const chatStreams = new Map([['s1', st]])
  const turn = {
    abort: { signal: 'sig' },
    buildTurnRequest: () => ({}),
    reasoningLevelParam: { value: 0 },
    msg,
    sid: 's1',
    st,
    thought: { setOpen () {}, closeRound () {} },
    currentSessionId: { value: 's1' },
    messages: { value: [] },
    reduceTurnSnapshot: () => false,
    finishResumedShell: (m, s2, sid) => {
      if (s2 && chatStreams.get(sid) === s2) chatStreams.delete(sid)
      m.loading = false
      m.retrying = false
    },
    resetFromContent () {},
    replaySnapshotExtras () {},
    dropSteeredUserRows: list => list,
    linkPlanLineage () {},
    liveScroll () {},
    handlers: null,
  }
  const handlers = createFrameHandlers(turn)
  handlers.onSnapshot(JSON.stringify({ running: false }))
  assert.equal(msg.loading, false)
  assert.equal(msg.retrying, false)
  assert.equal(chatStreams.has('s1'), false)
})
