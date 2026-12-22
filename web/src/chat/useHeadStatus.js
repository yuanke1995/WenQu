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
  const headStatusText = computed(() => {
    if (processFailCount.value) return `本轮 ${processFailCount.value} 步失败`
    if (processMsg() && processMsg().loading) return '正在执行'
    return '状态'
  })
  const headStatusTitle = computed(() => {
    if (processFailCount.value) return `本轮有 ${processFailCount.value} 步失败，点开右栏看过程`
    if (processMsg() && processMsg().loading) return '本轮正在执行，点开右栏看过程'
    return panelOpen() ? '收起状态栏' : '展开状态栏'
  })
  // 右栏页签：openedTabs 只有「过程」默认打开，其余按需（用户点加号 / 既有入口 / 智能体事件）加入；
  // railTab 是当前激活页签。关闭最后一个页签时整栏收起（与顶栏状态胶囊同一套开合状态）。
  const railTab = ref('process')
  const openTabs = ref(['process'])
  const hasTab = key => openTabs.value.includes(key)
  // 按固定顺序维护已打开页签，避免页签栏随着打开先后乱跳
  const addTab = key => {
    if (!RAIL_TABS.includes(key) || hasTab(key)) return
    openTabs.value = RAIL_TABS.filter(k => k === key || hasTab(k))
  }
  // 用户主动打开：加入页签栏并切过去
  const openTab = key => {
    addTab(key)
    if (hasTab(key)) railTab.value = key
  }
  // 智能体事件驱动：静默加入页签栏，不切当前页签、不自动展开右栏
  const ensureTab = key => addTab(key)
  const activateTab = key => { if (hasTab(key)) railTab.value = key }
  const closeTab = key => {
    if (!hasTab(key)) return
    const idx = openTabs.value.indexOf(key)
    const rest = openTabs.value.filter(k => k !== key)
    openTabs.value = rest
    if (railTab.value !== key) return
    if (rest.length) {
      // 关闭当前页签后先靠右再靠左，保持位置直觉
      railTab.value = rest[idx] || rest[idx - 1]
      return
    }
    railTab.value = ''
    if (isNarrow() ? mPanelOpen() : panelOpen()) togglePanel()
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
    openTab('process')
    togglePanel()
  }

  return {
    processSteps, processFailCount, headStatusClass, headStatusText, headStatusTitle,
    railTab, openTabs, openTab, activateTab, closeTab, ensureTab,
    fileTabCount, filesTabEmpty, processMsgIndex, headStatusClick
  }
}
