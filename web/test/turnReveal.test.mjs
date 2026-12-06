import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { revealMargin, scrollerOf } from '../src/chat/turnReveal.js'

test('展开过程块的顶距 = 容器上内边距 + 吸顶头高 + 留白', () => {
  assert.equal(revealMargin(20, 46), '78px')
  assert.equal(revealMargin(10, 32, 8), '50px')
  // 取不到高度时按 0 算，仍留呼吸位，不会贴死在头上
  assert.equal(revealMargin(0, 0), '12px')
})

test('scrollerOf：向上找第一个真正可滚的 overflow 容器', () => {
  const mk = (oy, scrollHeight, clientHeight) => ({ parentElement: null, scrollHeight, clientHeight, oy })
  const head = mk('visible', 100, 100)
  const bubble = mk('visible', 100, 100)
  const box = mk('auto', 900, 400)       // 真正在滚的 .messages
  const outer = mk('auto', 100, 100)     // 更外层 overflow 但没溢出
  head.parentElement = bubble
  bubble.parentElement = box
  box.parentElement = outer
  const styleOf = el => ({ overflowY: el.oy })
  assert.equal(scrollerOf(head, styleOf), box)
})

test('scrollerOf：没有可滚容器返回 null', () => {
  const head = { parentElement: { parentElement: null, scrollHeight: 100, clientHeight: 100, oy: 'auto' }, scrollHeight: 100, clientHeight: 100, oy: 'visible' }
  assert.equal(scrollerOf(head, el => ({ overflowY: el.oy })), null)
})

// 装配对账：AnswerHeader 是「按钮在吸顶头、内容在正文顶」的现场。lint/build 抓不住
// 「收起也滚」「滚错轮次」这类静默失效，这里照 chatpageWiring 的口径做源码对账。
const headerSrc = readFileSync('src/components/AnswerHeader.vue', 'utf8')
const toggleBody = /const onToggle = \(\) => \{([\s\S]*?)\n\}/.exec(headerSrc)?.[1] || ''
const revealBody = /const revealProcess = async \(\) => \{([\s\S]*?)\n\}/.exec(headerSrc)?.[1] || ''

test('过程按钮：只在展开时滚，收起不滚', () => {
  assert.ok(headerSrc.includes('ref="headEl"'), '回答头没有 ref，revealProcess 拿不到吸顶头量高度')
  assert.match(toggleBody, /const wasOpen = open\.value/, 'onToggle 没记录点击前的开合态')
  assert.match(toggleBody, /toggleTurn\(props\.m\)/, 'onToggle 没切换开合态')
  assert.match(toggleBody, /if \(!wasOpen\) revealProcess\(\)/, '收起时也会滚，正文会被拽回过程块')
})

test('过程按钮：滚的是本条消息的 .tl-turn-process，不是别轮的', () => {
  assert.match(revealBody, /await nextTick\(\)/, '没等 DOM 更新就查块，展开的块还不存在')
  assert.match(revealBody, /data-msg-index="\$\{props\.msgIndex\}"[\s\S]*?\.tl-turn-process/,
    '定位没按 msgIndex 限定，同屏别轮的过程块会被误滚')
  assert.match(revealBody, /scrollMarginTop = revealMargin\(padTop, headNode\.getBoundingClientRect\(\)\.height\)/,
    '没按吸顶头高度让出顶距，过程块顶部会被头压住')
  assert.match(revealBody, /scrollIntoView\(\{ behavior: 'smooth', block: 'start' \}\)/,
    '没有把过程块滚到视口顶部')
})
