import test from 'node:test'
import assert from 'node:assert/strict'
import { nextTick, ref } from 'vue'
import { useChatPageView } from '../src/views/useChatPageView.js'

const setup = ({ member = '', tab = 'process', panelOpen = true } = {}) => {
  const memberViewRoot = ref(member)
  const railTab = ref(tab)
  const panelRef = ref(panelOpen)
  const pushed = []
  const opened = []
  const view = useChatPageView({
    router: { push: arg => { pushed.push(arg); return Promise.resolve() } },
    memberViewRoot,
    railTab,
    openOrActivateTab: key => { opened.push(key); railTab.value = key },
    setPanelOpen: v => { panelRef.value = !!v }
  })
  return { view, memberViewRoot, railTab, panelRef, pushed, opened }
}

test('成员会话：挂载时已在成员会话且停在团队页签，初始化即让位到过程', () => {
  const { railTab, opened } = setup({ tab: 'team', member: 'root-1' })
  assert.deepEqual(opened, ['process'])
  assert.equal(railTab.value, 'process')
})

test('成员会话：进入时若停在团队页签则让位到过程', async () => {
  const { memberViewRoot, railTab, opened } = setup({ tab: 'team' })
  memberViewRoot.value = 'root-1'
  await nextTick()
  assert.deepEqual(opened, ['process'])
  assert.equal(railTab.value, 'process')
})

test('成员会话：返回主会话切回团队页签并展开右栏', async () => {
  const { memberViewRoot, railTab, panelRef, opened } = setup({ tab: 'team' })
  memberViewRoot.value = 'root-1'
  await nextTick()
  assert.equal(railTab.value, 'process')
  memberViewRoot.value = ''
  await nextTick()
  assert.equal(railTab.value, 'team')
  assert.deepEqual(opened, ['process', 'team'])
  assert.equal(panelRef.value, true)
})

test('成员会话：返回主会话即使右栏原本收起也切到团队并展开', async () => {
  const { memberViewRoot, railTab, panelRef } = setup({ member: 'root-1', tab: 'files', panelOpen: false })
  memberViewRoot.value = ''
  await nextTick()
  assert.equal(railTab.value, 'team')
  assert.equal(panelRef.value, true)
})

test('成员会话：返回主会话跳回根会话路径', () => {
  const { view, pushed } = setup({ member: 'root-1' })
  view.backToRootSession()
  assert.deepEqual(pushed, [{ path: '/chat', query: { sid: 'root-1' } }])
})

test('团队胶囊：打开团队页签并展开右栏', () => {
  const { view, railTab, panelRef } = setup({ tab: 'process', panelOpen: false })
  view.openTeamPanel()
  assert.equal(railTab.value, 'team')
  assert.equal(panelRef.value, true)
})
