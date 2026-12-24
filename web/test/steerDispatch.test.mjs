import test from 'node:test'
import assert from 'node:assert/strict'
import { ref } from 'vue'
import { useSteerDispatch } from '../src/chat/useSteerDispatch.js'

const setup = ({ loading = false, currentSid = 's1', dropOk = true } = {}) => {
  const messages = ref([])
  const currentSessionId = ref(currentSid)
  const isLoading = ref(loading)
  const steerQueue = ref([])
  const steerResend = ref([])
  const streamCalls = []
  const dropCalls = []
  const d = useSteerDispatch({
    messages, currentSessionId, loading: isLoading, text: ref(''),
    steerQueue, steerResend, dropApplied: () => {}, pushTimelineSteer: () => {},
    streamAnswer: (...args) => streamCalls.push(args), notify: () => {},
    dropQueuedApi: (sid, id) => {
      dropCalls.push([sid, id])
      return { data: { ok: dropOk } }
    }
  })
  return { d, messages, currentSessionId, isLoading, steerQueue, streamCalls, dropCalls }
}

const queued = (text = '卡了吗') => ({
  id: 'q1', text, sid: 's1', images: [], atts: [], attsMeta: [],
  key: '', server: true, local: false, queued: true, awaiting: false, sending: false,
  deepThink: false, planMode: false, skills: [], mentions: [], historyRefs: []
})

test('没送进本轮的排队插话当新一轮发：普通落库，不能带 fromSteer 跳过消息保存', () => {
  const a = setup()
  a.d.sendSteerRound(queued())

  assert.equal(a.messages.value[0].fromSteer, false)
  assert.equal(a.streamCalls[0][15], false)
})

test('收尾补发前先认领服务端 PENDING 行，防止新轮 run/start 再 drain 一遍', async () => {
  const a = setup()
  a.steerQueue.value = [queued()]

  await a.d.flushPendingSteers()

  assert.deepEqual(a.dropCalls, [['s1', 'q1']])
  assert.equal(a.steerQueue.value.length, 0)
  assert.equal(a.streamCalls.length, 1)
})

test('服务端行已被别的设备取走：本页不重复开新一轮', async () => {
  const a = setup({ dropOk: false })
  a.steerQueue.value = [queued()]

  await a.d.flushPendingSteers()

  assert.deepEqual(a.dropCalls, [['s1', 'q1']])
  assert.equal(a.steerQueue.value.length, 0)
  assert.equal(a.streamCalls.length, 0)
})
