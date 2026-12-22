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

test('页签：默认只开「过程」，其余按需加入并按固定顺序排列', () => {
  const { p } = setup()
  assert.deepEqual(p.openTabs.value, ['process'])
  p.openTab('files')
  p.openTab('sources')
  assert.deepEqual(p.openTabs.value, ['process', 'sources', 'files'])
  assert.equal(p.railTab.value, 'sources')
  p.activateTab('files')
  assert.equal(p.railTab.value, 'files')
})

test('页签：智能体事件静默加页签，不切当前页签、不展开右栏', () => {
  const { p, panelOpenRef, toggles } = setup({ open: false })
  p.ensureTab('browser')
  p.ensureTab('browser')
  assert.deepEqual(p.openTabs.value, ['process', 'browser'])
  assert.equal(p.railTab.value, 'process')
  assert.equal(panelOpenRef.value, false)
  assert.equal(toggles.length, 0)
})

test('页签：关闭当前页签切到相邻页签，关闭非当前页签不动当前页签', () => {
  const { p } = setup()
  p.openTab('sources')
  p.openTab('files')
  p.openTab('browser')
  p.activateTab('files')
  p.closeTab('sources')
  assert.equal(p.railTab.value, 'files')
  p.closeTab('files')
  assert.equal(p.railTab.value, 'browser')   // 先靠右
  p.closeTab('browser')
  assert.equal(p.railTab.value, 'process')   // 没有右边就靠左
  assert.deepEqual(p.openTabs.value, ['process'])
})

test('页签：关闭最后一个页签时整栏收起', () => {
  const { p, panelOpenRef, toggles } = setup({ open: true })
  p.closeTab('process')
  assert.deepEqual(p.openTabs.value, [])
  assert.equal(p.railTab.value, '')
  assert.equal(panelOpenRef.value, false)
  assert.equal(toggles.length, 1)
})

test('页签：窄屏 sheet 关闭最后一个页签同样收起', () => {
  const { p, mPanelOpenRef, toggles } = setup({ narrow: true, open: false })
  mPanelOpenRef.value = true
  p.closeTab('process')
  assert.equal(mPanelOpenRef.value, false)
  assert.equal(toggles.length, 1)
})
