import test from 'node:test'
import assert from 'node:assert/strict'
import { ref } from 'vue'
import { useHeadStatus } from '../src/chat/useHeadStatus.js'

const setup = ({ narrow = false, open = true, tab = 'process' } = {}) => {
  const panelOpenRef = ref(open)
  const mPanelOpenRef = ref(false)
  const narrowRef = ref(narrow)
  const toggles = []
  const togglePanel = () => {
    toggles.push(narrowRef.value ? mPanelOpenRef.value : panelOpenRef.value)
    if (narrowRef.value) mPanelOpenRef.value = !mPanelOpenRef.value
    else panelOpenRef.value = !panelOpenRef.value
  }
  const p = useHeadStatus({
    processMsg: () => null,
    roundSteps: () => [],
    panelOpen: () => panelOpenRef.value,
    mPanelOpen: () => mPanelOpenRef.value,
    isNarrow: () => narrowRef.value,
    togglePanel,
    deliveryPackages: ref([]),
    sandboxCount: ref(0),
    procs: ref([]),
    sandboxErr: ref(''),
    sandboxLoading: ref(false),
    procCardVisible: ref(false),
    messages: ref([])
  })
  p.railTab.value = tab
  return { p, panelOpenRef, mPanelOpenRef, narrowRef, toggles }
}

test('状态胶囊：右栏展开停在浏览页签时点它直接收起，不再只切到过程', () => {
  const { p, panelOpenRef, toggles } = setup({ open: true, tab: 'browser' })
  p.headStatusClick()
  assert.equal(panelOpenRef.value, false)
  assert.equal(p.railTab.value, 'browser')   // 收起不改写当前页签
  assert.equal(toggles.length, 1)
})

test('状态胶囊：展开态在任意页签都收起', () => {
  for (const tab of ['process', 'sources', 'files', 'browser']) {
    const { p, panelOpenRef, toggles } = setup({ open: true, tab })
    p.headStatusClick()
    assert.equal(panelOpenRef.value, false, tab)
    assert.equal(p.railTab.value, tab)
    assert.equal(toggles.length, 1, tab)
  }
})

test('状态胶囊：收起态点它开栏并回到过程页签', () => {
  const { p, panelOpenRef, toggles } = setup({ open: false, tab: 'sources' })
  p.headStatusClick()
  assert.equal(panelOpenRef.value, true)
  assert.equal(p.railTab.value, 'process')
  assert.equal(toggles.length, 1)
})

test('状态胶囊：窄屏按移动栏开合判定，浏览页签展开时同样收起', () => {
  const { p, mPanelOpenRef, panelOpenRef, toggles } = setup({ narrow: true, open: false, tab: 'browser' })
  mPanelOpenRef.value = true
  p.headStatusClick()
  assert.equal(mPanelOpenRef.value, false)
  assert.equal(panelOpenRef.value, false)
  assert.equal(p.railTab.value, 'browser')
  assert.equal(toggles.length, 1)
})

test('状态胶囊：tooltip 与开合态一致', () => {
  const open = setup({ open: true })
  assert.equal(open.p.headStatusTitle.value, '收起状态栏')
  const closed = setup({ open: false })
  assert.equal(closed.p.headStatusTitle.value, '展开状态栏')
})

test('页签：默认只有一个「过程」实例', () => {
  const { p } = setup()
  assert.deepEqual(p.openTabs.value, [{ id: 1, key: 'process' }])
  assert.equal(p.activeId.value, 1)
  assert.equal(p.railTab.value, 'process')
})

test('页签：加号每次新建实例，同类型可重复打开并切过去', () => {
  const { p } = setup()
  p.openTab('files')
  p.openTab('sources')
  p.openTab('files')
  assert.deepEqual(p.openTabs.value.map(t => t.key), ['process', 'files', 'sources', 'files'])
  assert.equal(p.openTabs.value.length, 4)
  assert.equal(p.railTab.value, 'files')
  const lastId = p.openTabs.value[3].id
  assert.equal(p.activeId.value, lastId)
  // 激活第一个实例
  p.activateTab(2)
  assert.equal(p.railTab.value, 'files')
  assert.equal(p.activeId.value, 2)
})

test('页签：智能体事件静默加页签（同类型不重复），不切当前页签、不展开右栏', () => {
  const { p, panelOpenRef, toggles } = setup({ open: false })
  p.ensureTab('browser')
  p.ensureTab('browser')
  assert.deepEqual(p.openTabs.value.map(t => t.key), ['process', 'browser'])
  assert.equal(p.railTab.value, 'process')
  assert.equal(p.activeId.value, 1)
  assert.equal(panelOpenRef.value, false)
  assert.equal(toggles.length, 0)
})

test('页签：关闭当前页签切到相邻实例，关闭非当前页签不动当前页签', () => {
  const { p } = setup()
  p.openTab('sources')
  p.openTab('files')
  p.openTab('browser')
  const ids = p.openTabs.value.map(t => t.id)
  p.activateTab(ids[2])   // files
  p.closeTab(ids[1])      // 关闭非当前的 sources
  assert.equal(p.railTab.value, 'files')
  assert.equal(p.activeId.value, ids[2])
  p.closeTab(ids[2])      // 关闭当前 files → 先靠右 browser
  assert.equal(p.railTab.value, 'browser')
  p.closeTab(ids[3])
  assert.equal(p.railTab.value, 'process')   // 没有右边就靠左
  assert.deepEqual(p.openTabs.value.map(t => t.key), ['process'])
})

test('状态胶囊：默认只开一个「过程」实例，重复点不重复加', () => {
  const { p, panelOpenRef } = setup({ open: false })
  p.headStatusClick()
  assert.equal(panelOpenRef.value, true)
  assert.deepEqual(p.openTabs.value.map(t => t.key), ['process'])
  p.headStatusClick()   // 收起
  p.headStatusClick()   // 再展开：过程实例仍在，激活它而不是再建一个
  assert.deepEqual(p.openTabs.value.map(t => t.key), ['process'])
  assert.equal(p.railTab.value, 'process')
})

test('页签：关闭最后一个页签时整栏收起', () => {
  const { p, panelOpenRef, toggles } = setup({ open: true })
  p.closeTab(1)
  assert.deepEqual(p.openTabs.value, [])
  assert.equal(p.railTab.value, '')
  assert.equal(p.activeId.value, 0)
  assert.equal(panelOpenRef.value, false)
  assert.equal(toggles.length, 1)
})

test('页签：窄屏 sheet 关闭最后一个页签同样收起', () => {
  const { p, mPanelOpenRef, toggles } = setup({ narrow: true, open: false })
  mPanelOpenRef.value = true
  p.closeTab(1)
  assert.equal(mPanelOpenRef.value, false)
  assert.equal(toggles.length, 1)
})

test('页签：右键关闭其他页签只留目标实例并切过去', () => {
  const { p } = setup()
  p.openTab('files')
  p.openTab('files')
  const files2 = p.openTabs.value[2].id
  p.activateTab(1)
  p.closeOtherTabs(files2)
  assert.deepEqual(p.openTabs.value.map(t => t.key), ['files'])
  assert.equal(p.activeId.value, files2)
  assert.equal(p.railTab.value, 'files')
})

test('页签：右键关闭所有页签清空并收起整栏', () => {
  const { p, panelOpenRef, toggles } = setup({ open: true })
  p.openTab('sources')
  p.openTab('files')
  p.closeAllTabs()
  assert.deepEqual(p.openTabs.value, [])
  assert.equal(p.railTab.value, '')
  assert.equal(panelOpenRef.value, false)
  assert.equal(toggles.length, 1)
})
