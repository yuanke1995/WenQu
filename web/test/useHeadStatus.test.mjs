import test from 'node:test'
import assert from 'node:assert/strict'
import { ref } from 'vue'
import { useHeadStatus, TAB_STORAGE_KEY } from '../src/chat/useHeadStatus.js'

const makeStorage = (init = {}) => {
  const map = new Map(Object.entries(init))
  return {
    getItem: k => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => { map.set(k, String(v)) },
    raw: () => map.get(TAB_STORAGE_KEY)
  }
}

const setup = ({ narrow = false, open = true, tab = null, storage = null } = {}) => {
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
    messages: ref([]),
    storage
  })
  if (tab) p.railTab.value = tab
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

test('页签：拖动排序按 before/after 落点移动实例，不改激活项', () => {
  const { p } = setup()
  p.openTab('files')
  p.openTab('browser')
  p.openTab('team')
  const ids = p.openTabs.value.map(t => t.id)
  p.activateTab(ids[2])   // browser 是当前页签

  assert.equal(p.moveTab(ids[1], ids[0], false), true)   // files → process 之前
  assert.deepEqual(p.openTabs.value.map(t => t.key), ['files', 'process', 'browser', 'team'])
  assert.equal(p.activeId.value, ids[2])
  assert.equal(p.railTab.value, 'browser')

  assert.equal(p.moveTab(ids[0], ids[3], true), true)    // process → team 之后
  assert.deepEqual(p.openTabs.value.map(t => t.key), ['files', 'browser', 'team', 'process'])
  assert.equal(p.activeId.value, ids[2])

  assert.equal(p.moveTab(ids[2], ids[3], true), true)    // browser → team 之后
  assert.deepEqual(p.openTabs.value.map(t => t.key), ['files', 'team', 'browser', 'process'])
})

test('页签：拖动排序对原位、未知实例不生效，也不丢实例对象', () => {
  const { p } = setup()
  p.openTab('browser')
  p.openTab('files')
  const ids = p.openTabs.value.map(t => t.id)
  const before = p.openTabs.value

  assert.equal(p.moveTab(ids[0], ids[0]), false)
  assert.equal(p.moveTab(999, ids[0]), false)
  assert.equal(p.moveTab(ids[0], 999), false)
  assert.equal(p.moveTab(ids[1], ids[0], true), true)    // browser 本来就在 process 后面，落点等于原位
  assert.equal(p.openTabs.value.length, before.length)
  assert.ok(p.openTabs.value.every((t, i) => t === before.find(x => x.id === ids[i])))
})

test('页签：拖到末尾复用实例，已在末尾则不动；顺序会持久化', () => {
  const storage = makeStorage()
  const { p } = setup({ storage })
  p.openTab('files')
  p.openTab('browser')
  const ids = p.openTabs.value.map(t => t.id)
  const browser = p.openTabs.value[2]
  p.activateTab(ids[0])   // 激活 process，挪到末尾后 active 下标应跟着变

  p.moveTabToEnd(ids[0])
  assert.deepEqual(p.openTabs.value.map(t => t.key), ['files', 'browser', 'process'])
  assert.equal(p.openTabs.value[2], p.openTabs.value.find(t => t.key === 'process'))
  assert.ok(p.openTabs.value.some(t => t.id === browser.id))
  const saved = JSON.parse(storage.raw())
  assert.deepEqual(saved.keys, ['files', 'browser', 'process'])
  assert.equal(saved.active, 2)

  const unchanged = p.openTabs.value
  p.moveTabToEnd(ids[0])   // 已在末尾
  assert.equal(p.openTabs.value, unchanged)
})

test('页签持久化：新开/激活/关闭都会写入存储，重挂后恢复页签集合与激活页签', () => {
  const storage = makeStorage()
  const first = setup({ storage })
  first.p.openTab('files')
  first.p.openTab('sources')
  first.p.openTab('files')
  first.p.activateTab(first.p.openTabs.value[2].id)   // sources
  assert.equal(storage.raw(), JSON.stringify({ keys: ['process', 'files', 'sources', 'files'], active: 2 }))

  const reloaded = setup({ storage })
  assert.deepEqual(reloaded.p.openTabs.value.map(t => t.key), ['process', 'files', 'sources', 'files'])
  assert.equal(reloaded.p.railTab.value, 'sources')
  assert.equal(reloaded.p.activeId.value, 3)
  // 恢复后新建实例：id 继续递增，不与恢复出来的实例撞号
  reloaded.p.openTab('browser')
  assert.equal(reloaded.p.openTabs.value[4].id, 5)
})

test('页签持久化：关闭页签也会落盘，刷新后不复活', () => {
  const storage = makeStorage()
  const first = setup({ storage })
  first.p.openTab('sources')
  first.p.openTab('files')
  first.p.closeTab(first.p.openTabs.value[1].id)   // 关掉 sources
  assert.equal(storage.raw(), JSON.stringify({ keys: ['process', 'files'], active: 1 }))

  const reloaded = setup({ storage })
  assert.deepEqual(reloaded.p.openTabs.value.map(t => t.key), ['process', 'files'])
  assert.equal(reloaded.p.railTab.value, 'files')
})

test('页签持久化：无存储记录时走默认单「过程」，且不主动写盘', () => {
  const storage = makeStorage()
  const { p } = setup({ storage })
  assert.deepEqual(p.openTabs.value, [{ id: 1, key: 'process' }])
  assert.equal(p.activeId.value, 1)
  assert.equal(p.railTab.value, 'process')
  assert.equal(storage.raw(), undefined)
})

test('页签持久化：恢复时过滤未知类型、限制数量、active 越界回退首项', () => {
  const storage = makeStorage({
    [TAB_STORAGE_KEY]: JSON.stringify({
      keys: ['bogus', 'files', 'sources', 'files', ...Array(15).fill('team')],
      active: 99
    })
  })
  const { p } = setup({ storage })
  assert.equal(p.openTabs.value.length, 12)
  assert.deepEqual(p.openTabs.value.slice(0, 3).map(t => t.key), ['files', 'sources', 'files'])
  assert.equal(p.railTab.value, 'files')
  assert.equal(p.activeId.value, 1)
})

test('页签持久化：脏数据/无有效类型回退默认；恢复空列表保持为空不复活', () => {
  const broken = makeStorage({ [TAB_STORAGE_KEY]: '{not json' })
  assert.deepEqual(setup({ storage: broken }).p.openTabs.value.map(t => t.key), ['process'])

  const allInvalid = makeStorage({ [TAB_STORAGE_KEY]: JSON.stringify({ keys: ['bogus'], active: 0 }) })
  assert.deepEqual(setup({ storage: allInvalid }).p.openTabs.value.map(t => t.key), ['process'])

  const empty = makeStorage({ [TAB_STORAGE_KEY]: JSON.stringify({ keys: [], active: -1 }) })
  const { p } = setup({ storage: empty })
  assert.deepEqual(p.openTabs.value, [])
  assert.equal(p.railTab.value, '')
  assert.equal(p.activeId.value, 0)
  // 空列表下点状态胶囊：按既有逻辑补开「过程」并展开
  const { p: clicked, panelOpenRef } = setup({ storage: makeStorage({ [TAB_STORAGE_KEY]: JSON.stringify({ keys: [], active: -1 }) }), open: false })
  clicked.headStatusClick()
  assert.equal(panelOpenRef.value, true)
  assert.deepEqual(clicked.openTabs.value.map(t => t.key), ['process'])
})

test('页签持久化：关闭所有页签写空列表，刷新后整栏仍收起', () => {
  const storage = makeStorage()
  const first = setup({ storage, open: true })
  first.p.openTab('sources')
  first.p.closeAllTabs()
  assert.equal(storage.raw(), JSON.stringify({ keys: [], active: -1 }))
  const reloaded = setup({ storage, open: false })
  assert.deepEqual(reloaded.p.openTabs.value, [])
  assert.equal(reloaded.p.railTab.value, '')
})
