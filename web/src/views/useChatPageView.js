// @ts-check
// 页面视图导航：成员会话「返回主会话」、顶栏团队胶囊打开右栏团队页签、
// 成员会话进入时让位到「过程」页签。从 ChatPage.vue 抽出，纯 ref 操作、无副作用。
import { watch } from 'vue'

export function useChatPageView ({ router, memberViewRoot, railTab, openOrActivateTab, setPanelOpen }) {
  function backToRootSession () {
    const sid = memberViewRoot.value
    if (sid) router.push({ path: '/chat', query: { sid } }).catch(() => {})
  }

  // 顶栏团队胶囊 → 打开右栏「团队」页签（宽屏占位列 / 窄屏 sheet）
  function openTeamPanel () {
    try {
      openOrActivateTab('team')
      setPanelOpen(true)
    } catch (e) { /* 忽略 */ }
  }

  // 成员会话页里「团队」页签不适用（团队是根会话的概念）：进入时自动让位到「过程」；
  // 返回主会话时切回「团队」页签并保证右栏展开，从哪来回到哪去。
  // immediate：初始直接进成员会话（刷新/书签）时也要让位，恢复出来的「团队」激活页签归这里管。
  watch(memberViewRoot, (v, old) => {
    try {
      if (v) {
        if (railTab.value === 'team') openOrActivateTab('process')
      } else if (old) {
        openOrActivateTab('team')
        setPanelOpen(true)
      }
    } catch (e) { /* 忽略 */ }
  }, { immediate: true })

  return { backToRootSession, openTeamPanel }
}
