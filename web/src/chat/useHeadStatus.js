// @ts-check
import { computed, ref, watch } from 'vue'

// 右栏页签的固定顺序：页签栏与「+」菜单都按这个顺序渲染
export const RAIL_TABS = ['process', 'sources', 'files', 'browser', 'team']
// 页签集合与当前激活页签落 localStorage（刷新/重挂页面后恢复）；页签是页面级布局，不按会话分
export const TAB_STORAGE_KEY = 'app_rail_tabs'
const MAX_OPEN_TABS = 12

const resolveStorage = storage => {
  if (storage !== undefined) return storage
  try { return typeof localStorage !== 'undefined' ? localStorage : null } catch (e) { return null }
}

// 读盘并清洗：只认 RAIL_TABS 里的类型、限制数量、active 越界回退首项。
// 返回 null 表示没有可用记录（走默认单个「过程」）；返回空数组表示用户确实关光了所有页签。
const readStoredTabs = storage => {
  try {
    const raw = storage && storage.getItem(TAB_STORAGE_KEY)
    if (!raw) return null
    const data = JSON.parse(raw)
    if (!data || !Array.isArray(data.keys)) return null
    const rawActive = Number(data.active)
    const keys = []
    let active = -1
    data.keys.forEach((k, i) => {
      if (keys.length >= MAX_OPEN_TABS || !RAIL_TABS.includes(k)) return
      if (i === rawActive) active = keys.length
      keys.push(k)
    })
    // 有记录但一条有效页签都没有（脏数据/旧类型）：按无记录处理，避免右栏空着
    if (data.keys.length && !keys.length) return null
    if (active < 0 && keys.length) active = 0
    return { keys, active }
  } catch (e) { return null }
}

/**
 * ChatPage 顶栏状态胶囊 + 右栏分段计数：只读最后一条 AI 消息算过程步，
 * 不另起一套判据。从 ChatPage.vue 搬出，逻辑逐字不变。
 *
 * @param processMsg 最后一条 AI 消息 getter
 * @param roundSteps 过程步投影函数
 * @param panelOpen/mPanelOpen/isNarrow 右栏开合与窄屏判定 getter
 * @param togglePanel 开合右栏动作
 * @param deliveryPackages/sandboxCount/procs/sandboxErr/sandboxLoading/procCardVisible/messages 右栏各页签计数源
 * @param storage localStorage 等价物（测试注入；不传用全局 localStorage，null 关闭持久化）
 */
export function useHeadStatus ({
  processMsg, roundSteps, panelOpen, mPanelOpen, isNarrow, togglePanel,
  deliveryPackages, sandboxCount, procs, sandboxErr, sandboxLoading, procCardVisible, messages,
  storage
}) {
  // processMsg / panelOpen / mPanelOpen / isNarrow 用 getter 注入：它们有的定义在 useChatChrome 之后，
  // getter 延迟到调用时才解引用，避开 setup 期的 TDZ。
  const processSteps = computed(() => (processMsg() ? roundSteps(processMsg()) : []))
  const processFailCount = computed(() => processSteps.value.filter(t => t.status === 'error').length)
  const headStatusClass = computed(() => ({
    bad: processFailCount.value > 0,
    run: !!(processMsg() && processMsg().loading),
    on: panelOpen()
  }))
  // 常态留空：顶栏只留图标，执行中/失败才在图标左侧露出文字
  const headStatusText = computed(() => {
    if (processFailCount.value) return `${processFailCount.value} 步失败`
    if (processMsg() && processMsg().loading) return '正在执行'
    return ''
  })
  const headStatusTitle = computed(() => {
    if (processFailCount.value) return `本轮有 ${processFailCount.value} 步失败，点开右栏看过程`
    if (processMsg() && processMsg().loading) return '本轮正在执行，点开右栏看过程'
    return panelOpen() ? '收起状态栏' : '展开状态栏'
  })
  // 右栏页签：openTabs 是实例列表（{id, key}），同类型可重复打开（如多个「文件」）；
  // 默认只开一个「过程」。railTab 是当前激活实例的类型（内容区按类型渲染），
  // activeId 标记页签栏里哪个实例亮着。关闭最后一个页签时整栏收起。
  // 初始化优先恢复上次的页签集合与激活页签（见 TAB_STORAGE_KEY）。
  const tabStorage = resolveStorage(storage)
  const restored = readStoredTabs(tabStorage)
  let initTabs
  let initActive
  if (restored) {
    initTabs = restored.keys.map((key, i) => ({ id: i + 1, key }))
    initActive = restored.active
  } else {
    initTabs = [{ id: 1, key: 'process' }]
    initActive = 0
  }
  const railTab = ref(initActive >= 0 ? initTabs[initActive].key : '')
  const openTabs = ref(initTabs)
  const activeId = ref(initActive >= 0 ? initTabs[initActive].id : 0)
  let nextTabId = initTabs.length + 1
  // 落盘只存页签类型序列与激活下标（id 是运行期实例编号，恢复时重排）
  const persistTabs = () => {
    try {
      if (!tabStorage) return
      const keys = openTabs.value.map(t => t.key)
      const active = openTabs.value.findIndex(t => t.id === activeId.value)
      tabStorage.setItem(TAB_STORAGE_KEY, JSON.stringify({ keys, active }))
    } catch (e) { /* 隐私模式等存储不可用：本次会话内页签照常可用 */ }
  }
  watch([openTabs, activeId], persistTabs, { flush: 'sync' })
  const findTab = id => openTabs.value.find(t => t.id === id)
  const tabsOfKey = key => openTabs.value.filter(t => t.key === key)
  const activateInstance = tab => {
    activeId.value = tab.id
    railTab.value = tab.key
  }
  const addInstance = (key, activate = true) => {
    if (!RAIL_TABS.includes(key)) return null
    const tab = { id: nextTabId++, key }
    openTabs.value = [...openTabs.value, tab]
    if (activate) activateInstance(tab)
    return tab
  }
  // 用户从 + 菜单点开：每次新建一个实例并切过去（同类型可重复打开）
  const openTab = key => addInstance(key, true)
  // 既有入口（顶栏状态 / 团队胶囊）：同类型已有实例就激活第一个，没有才新建
  const openOrActivateTab = key => {
    const existing = tabsOfKey(key)[0]
    if (existing) activateInstance(existing)
    else addInstance(key, true)
  }
  // 智能体事件驱动：静默加入页签栏（同类型已有实例就不重复加），不切当前页签、不自动展开右栏
  const ensureTab = key => {
    if (!RAIL_TABS.includes(key) || tabsOfKey(key).length) return
    addInstance(key, false)
  }
  const activateTab = id => {
    const tab = findTab(id)
    if (tab) activateInstance(tab)
  }
  // 拖动排序：把 fromId 页签挪到 toId 之前（after=false）或之后（after=true），
  // 复用同一个实例对象，不重建、不改 activeId，最后落盘（watch 同步触发）。
  const moveTab = (fromId, toId, after = false) => {
    if (fromId === toId) return false
    const list = [...openTabs.value]
    const fromIdx = list.findIndex(t => t.id === fromId)
    const toIdx = list.findIndex(t => t.id === toId)
    if (fromIdx < 0 || toIdx < 0) return false
    const [tab] = list.splice(fromIdx, 1)
    const restIdx = list.findIndex(t => t.id === toId)
    list.splice(after ? restIdx + 1 : restIdx, 0, tab)
    openTabs.value = list
    return true
  }
  // 拖到页签栏末尾（越过最后一个页签）
  const moveTabToEnd = fromId => {
    const list = [...openTabs.value]
    const fromIdx = list.findIndex(t => t.id === fromId)
    if (fromIdx < 0) return
    if (fromIdx === list.length - 1) return
    const [tab] = list.splice(fromIdx, 1)
    list.push(tab)
    openTabs.value = list
  }
  // 页签全关光了就收起整栏（宽屏占位列 / 窄屏 sheet 同一判定）
  const collapseIfEmpty = () => {
    railTab.value = ''
    activeId.value = 0
    if (isNarrow() ? mPanelOpen() : panelOpen()) togglePanel()
  }
  const closeTab = id => {
    const tab = findTab(id)
    if (!tab) return
    const idx = openTabs.value.indexOf(tab)
    const rest = openTabs.value.filter(t => t.id !== id)
    openTabs.value = rest
    if (activeId.value !== id) return
    if (rest.length) {
      // 关闭当前页签后先靠右再靠左，保持位置直觉
      activateInstance(rest[idx] || rest[idx - 1])
      return
    }
    collapseIfEmpty()
  }
  // 右键菜单：只留这一个实例并切过去
  const closeOtherTabs = id => {
    const tab = findTab(id)
    if (!tab) return
    openTabs.value = [tab]
    activateInstance(tab)
  }
  // 右键菜单：全关并收起整栏
  const closeAllTabs = () => {
    if (!openTabs.value.length) return
    openTabs.value = []
    collapseIfEmpty()
  }
  const fileTabCount = computed(() => (deliveryPackages.value?.length || 0)
    + (Number(sandboxCount.value) || 0) + (procs.value?.length || 0))
  // 文件页签的空态不能只看计数：读取失败/正在读时 count 可能是 0，但下面确实有错误卡要显示
  const filesTabEmpty = computed(() => !fileTabCount.value && !sandboxErr.value && !sandboxLoading.value && !procCardVisible.value)
  // 最后一条 AI 消息的下标：右栏「重新生成本轮」要按这条消息重跑整轮
  const processMsgIndex = computed(() => {
    const list = messages.value || []
    for (let i = list.length - 1; i >= 0; i--) if (list[i].role === 'ai') return i
    return -1
  })

  // 顶栏状态胶囊：点它开合右栏。展开态不论停在哪个页签都先收起——与 tooltip
  // 「收起状态栏」一致；收起态再点则开栏并回到过程页签，让「状态」落到本轮过程上。
  const headStatusClick = () => {
    const openNow = isNarrow() ? mPanelOpen() : panelOpen()
    if (openNow) { togglePanel(); return }
    openOrActivateTab('process')
    togglePanel()
  }

  return {
    processSteps, processFailCount, headStatusClass, headStatusText, headStatusTitle,
    railTab, openTabs, activeId, openTab, openOrActivateTab, activateTab,
    closeTab, closeOtherTabs, closeAllTabs, ensureTab, moveTab, moveTabToEnd,
    fileTabCount, filesTabEmpty, processMsgIndex, headStatusClick
  }
}
