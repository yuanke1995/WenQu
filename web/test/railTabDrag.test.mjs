import test from 'node:test'
import assert from 'node:assert/strict'
import { dropSideOf, resolveDropIndicator } from '../src/chat/railTabDrag.js'

const rect = (left, width) => ({ left, right: left + width, top: 0, bottom: 28, width, height: 28 })
const box = (id, left, width = 60) => ({ id, el: { getBoundingClientRect: () => rect(left, width) } })

test('页签落点：左半边插前、右半边插后', () => {
  assert.equal(dropSideOf(rect(100, 60), 110), 'before')
  assert.equal(dropSideOf(rect(100, 60), 129), 'before')
  assert.equal(dropSideOf(rect(100, 60), 130), 'after')
  assert.equal(dropSideOf(rect(100, 60), 180), 'after')
})

test('页签落点提示：跨过相邻页签才显示，原位与未知实例不显示', () => {
  const ids = ['a', 'b', 'c', 'd']
  const indexOf = id => ids.indexOf(id)

  assert.deepEqual(
    resolveDropIndicator({ id: 'a' }, box('b', 0), 50, indexOf),
    { id: 'b', side: 'after' }
  )
  assert.deepEqual(
    resolveDropIndicator({ id: 'c' }, box('b', 0), 10, indexOf),
    { id: 'b', side: 'before' }
  )
  assert.equal(resolveDropIndicator({ id: 'a' }, box('b', 0), 10, indexOf), null)
  assert.equal(resolveDropIndicator({ id: 'b' }, box('b', 0), 50, indexOf), null)
  assert.equal(resolveDropIndicator({ id: 'b' }, box('c', 60), 70, indexOf), null)
  assert.equal(resolveDropIndicator({ id: 'zzz' }, box('b', 0), 50, indexOf), null)
  assert.equal(resolveDropIndicator({ id: 'a' }, { id: 'b', el: null }, 50, indexOf), null)
})
