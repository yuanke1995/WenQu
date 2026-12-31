import test from 'node:test'
import assert from 'node:assert/strict'
import { qaTickVisual, QA_TICK_FOCUS_BG, QA_TICK_MUTED_BG } from '../src/chat/qaRailVisual.js'

test('锚点刻度：无悬浮时只点亮当前轮，其余静止', () => {
  const idle = qaTickVisual({ index: 1, activeIdx: 0 })
  assert.equal(idle.opacity, 0.58)
  assert.equal(idle.transform, 'scaleX(1)')
  assert.equal(idle.background, QA_TICK_MUTED_BG)

  const active = qaTickVisual({ index: 0, activeIdx: 0 })
  assert.equal(active.opacity, 0.9)
  assert.equal(active.transform, 'scaleX(1)')
  assert.equal(active.background, QA_TICK_FOCUS_BG)
})

test('锚点刻度：悬浮形成山峰，近邻按距离依次变大变亮', () => {
  const peak = qaTickVisual({ index: 2, focusIdx: 2 })
  assert.equal(peak.opacity, 1)
  assert.equal(peak.transform, 'scaleX(3)')
  assert.equal(peak.background, QA_TICK_FOCUS_BG)

  assert.equal(qaTickVisual({ index: 1, focusIdx: 2 }).transform, 'scaleX(2.55)')
  assert.equal(qaTickVisual({ index: 1, focusIdx: 2 }).opacity, 0.86)
  assert.equal(qaTickVisual({ index: 0, focusIdx: 2 }).transform, 'scaleX(1.875)')
  assert.equal(qaTickVisual({ index: 0, focusIdx: 2 }).opacity, 0.72)

  const far = qaTickVisual({ index: 5, focusIdx: 2 })
  assert.equal(far.transform, 'scaleX(1)')
  assert.equal(far.opacity, 0.58)
  assert.equal(far.background, QA_TICK_MUTED_BG)
})

test('锚点刻度：悬浮期当前轮不再独占焦点色，生成中的轮次保底亮度 0.72', () => {
  const focusedElsewhere = qaTickVisual({ index: 0, focusIdx: 3, activeIdx: 0 })
  assert.equal(focusedElsewhere.background, QA_TICK_MUTED_BG)
  assert.equal(focusedElsewhere.opacity, 0.58)

  const running = qaTickVisual({ index: 0, focusIdx: 3, loading: true })
  assert.equal(running.opacity, 0.72)

  const runningIdle = qaTickVisual({ index: 0, activeIdx: 1, loading: true })
  assert.equal(runningIdle.opacity, 0.72)
})
