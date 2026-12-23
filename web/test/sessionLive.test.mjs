import test from 'node:test'
import assert from 'node:assert/strict'
import { parseSessionLiveLine, sessionRetryDelay, createSessionLiveStream } from '../src/chat/sessionLive.js'

const frameLine = obj => `data:${JSON.stringify(obj)}\n\n`
const bodyOf = chunks => {
  const enc = new TextEncoder()
  const parts = chunks.map(c => enc.encode(c))
  let i = 0
  return {
    getReader () {
      return {
        read () {
          if (i >= parts.length) return Promise.resolve({ done: true, value: undefined })
          return Promise.resolve({ done: false, value: parts[i++] })
        }
      }
    }
  }
}
const flush = () => new Promise(r => setTimeout(r, 0))

test('解析 SSE 行与重试退避', () => {
  assert.deepEqual(parseSessionLiveLine('data:{"type":"team_task","seq":1}'), { type: 'team_task', seq: 1 })
  assert.equal(parseSessionLiveLine(': keepalive'), null)
  assert.equal(parseSessionLiveLine('data:bad'), null)
  assert.deepEqual([0, 1, 2, 3, 4, 9].map(sessionRetryDelay), [1000, 2000, 5000, 10000, 15000, 15000])
})

test('连接：snapshot 设 seq 基准，后续按 seq 去重，断线重连带 afterSeq', async () => {
  const streams = [
    [
      frameLine({ type: 'snapshot', seq: 5, content: '{"running":false,"resync":false}' }),
      frameLine({ type: 'team_task', seq: 6, content: '{}' }),
      frameLine({ type: 'team_task', seq: 6, content: '{}' }),
      frameLine({ type: 'turn_started', seq: 7, content: '{"turnId":"t1"}' }),
      frameLine({ type: 'ping', seq: 0, content: '{}' })
    ],
    [
      frameLine({ type: 'snapshot', seq: 9, content: '{"running":true,"resync":true}' })
    ]
  ]
  const seen = []
  const urls = []
  const delays = []
  const fetchImpl = url => Promise.resolve({ status: 200, ok: true, body: bodyOf(streams[urls.push(url) - 1] || []) })
  const stream = createSessionLiveStream({
    sid: 's1', baseUrl: 'http://x/api', authHeaders: () => ({ Authorization: 'Bearer t' }), authToken: () => 't',
    raiseUnauthorized: () => {}, fetchImpl,
    onFrame: f => seen.push(f),
    setDelay: fn => { delays.push(fn); return delays.length },
    clearDelay: () => {}, setIdle: () => 1, clearIdleTimer: () => {}
  })
  stream.start()
  await flush(); await flush(); await flush()
  assert.deepEqual(seen.map(f => `${f.type}:${f.seq}`), ['snapshot:5', 'team_task:6', 'turn_started:7'])
  assert.equal(urls.length, 1)
  assert.ok(!urls[0].includes('afterSeq'))
  assert.equal(delays.length, 1)
  delays.shift()()
  await flush(); await flush(); await flush()
  assert.equal(urls.length, 2)
  assert.ok(urls[1].endsWith('/session/s1/live?afterSeq=7'))
  assert.deepEqual(seen.map(f => f.type), ['snapshot', 'team_task', 'turn_started', 'snapshot'])
  stream.stop()
})
