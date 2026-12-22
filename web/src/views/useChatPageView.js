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

  // 成员会话页里「团队」页签不适用（团队是根会话的概念）：进入时自动让位到「过程」
  watch(memberViewRoot, (v) => {
    try { if (v && railTab.value === 'team') openOrActivateTab('process') } catch (e) { /* 忽略 */ }
  })

  return { backToRootSession, openTeamPanel }
}
