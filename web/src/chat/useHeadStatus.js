// @ts-check
import { computed, ref } from 'vue'

// 右栏页签的固定顺序：页签栏与「+」菜单都按这个顺序渲染
export const RAIL_TABS = ['process', 'sources', 'files', 'browser', 'team']

/**
 * ChatPage 顶栏状态胶囊 + 右栏分段计数：只读最后一条 AI 消息算过程步，
 * 不另起一套判据。从 ChatPage.vue 搬出，逻辑逐字不变。
 *
 * @param processMsg 最后一条 AI 消息 getter
 * @param roundSteps 过程步投影函数
 * @param panelOpen/mPanelOpen/isNarrow 右栏开合与窄屏判定 getter
 * @param togglePanel 开合右栏动作
 * @param deliveryPackages/sandboxCount/procs/sandboxErr/sandboxLoading/procCardVisible/messages 右栏各页签计数源
 */
export function useHeadStatus ({
  processMsg, roundSteps, panelOpen, mPanelOpen, isNarrow, togglePanel,
  deliveryPackages, sandboxCount, procs, sandboxErr, sandboxLoading, procCardVisible, messages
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
  const railTab = ref('process')
  const openTabs = ref([{ id: 1, key: 'process' }])
  const activeId = ref(1)
  let nextTabId = 2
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
    closeTab, closeOtherTabs, closeAllTabs, ensureTab,
    fileTabCount, filesTabEmpty, processMsgIndex, headStatusClick
  }
}
