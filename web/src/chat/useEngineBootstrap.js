// @ts-check
// 引擎的挂载初始化与产物签名续签（从 useChatEngine 抽出）。
// ready：先 loadSessions，再拉智能体/技能候选（不阻塞首屏），按 sid / newChatTick / autoPick
// 三分支落位，聚焦输入框，最后拉配置类数据。
// 签名续签：产物 URL 的 HMAC 签名 1 小时过期，页面长开需每 30 分钟换一批。
import { onUnmounted } from 'vue'
import { isAdminSync, isLoggedIn } from '../utils/auth'
import {
  getConfig, getRuntimeConfig, getUserPreference, getThinkLevels,
} from '../api'
import { loadModelIndex } from '../utils/modelRef'

export const useEngineBootstrap = ({
  loadSessions, loadAgents, loadSkills, route, switchSession, sessionStore,
  createNewSession, takeNewSessionAgent, autoPick, hooks,
  debugEntryVisible, debugDisplayVisible, showRelatedSuggestions,
  userDefaultModel, userDefaultModelIssue, modelIndex, refreshArtifactSigns, artifactSignsStale,
  hydrateThinkLevels,
}) => {
  // ==================== 挂载初始化 ====================
  const ready = async () => {
    await loadSessions()
    loadAgents()       // 智能体下拉候选（不阻塞首屏）
    loadSkills()       // 技能菜单候选（输入框「+」菜单，不阻塞首屏）
    const sid = route.query.sid
    if (sid) {
      await switchSession(sid)
    } else if (sessionStore.newChatTick > sessionStore.newChatSeen) {
      // 其它页面点过「新建对话」后跳转过来：消费该信号，直接进空会话；
      // 「试一试」带的预选智能体一并消费，落进新会话的下一问待选值
      sessionStore.newChatSeen = sessionStore.newChatTick
      await createNewSession(takeNewSessionAgent())
    } else {
      await autoPick()
    }
    hooks.focusInput?.()
    // 检索调试入口是管理员调参（chat.retrievalDebugEnabled，配置里标 debug）：只有管理员才拉 /config
    // ——/config 是管理端点，普通用户调它会 403，触发全局 403 提示（角色未授权），故只对管理员读
    if (isAdminSync()) {
      getConfig().then(r => {
        if (!r.success) return
        debugEntryVisible.value = r.data?.chat?.retrievalDebugEnabled?.value === 'true'
      }).catch(() => {})
    }
    // 同一个开关的「显示」语义走公开端点：归属徽标/派遣提示/引用分值的显隐对所有人生效（含普通用户）
    getRuntimeConfig().then(r => {
      if (!r.success) return
      debugDisplayVisible.value = r.data?.ui?.debugEntry === true
      // 个人显示偏好：缺省/未下发时保持默认开
      showRelatedSuggestions.value = r.data?.ui?.showRelatedSuggestions !== false
    }).catch(() => {})
    getUserPreference().then(r => {
      userDefaultModel.value = (r && r.data && r.data.defaultModel) || ''
      userDefaultModelIssue.value = (r && r.data && r.data.defaultModelIssue) || ''
    }).catch(() => {})
    // 模型清单先落位：思考档位回灌拿它校验「本机独有的引用」是否仍在可用清单里（失效引用不上行），
    // 清单还没到就回灌会把旧引用当有效值补写，每次都撞服务端的「模型已不存在」拒绝。
    const indexReady = loadModelIndex().then(idx => { modelIndex.value = idx || {} }).catch(() => {})
    // 个人按模型的思考档位：登录后回灌本人记忆（服务端为准，跨设备）；未登录/分享页保持纯本机记忆
    if (isLoggedIn()) {
      getThinkLevels().then(r => {
        if (!r || !r.success) return
        indexReady.then(() => hydrateThinkLevels((r.data && r.data.levels) || {}))
      }).catch(() => {})
    }
  }

  // 产物签名临期续签：签名有效期 1 小时，仅当距上次换签已超 45 分钟且页面可见时才换发；
  // 回前台/聚焦也顺手检查一次，不再固定 30 分钟盲刷（无产物的会话 refresh 直接空转、不发请求）。
  const SIGN_STALE_MS = 45 * 60 * 1000
  let signTimer = null
  const stopSignTimer = () => {
    if (signTimer) { window.clearTimeout(signTimer); signTimer = null }
    if (typeof window !== 'undefined') {
      window.removeEventListener('focus', checkSigns)
      document.removeEventListener('visibilitychange', onVisibleCheck)
    }
  }
  const checkSigns = () => {
    if (document.visibilityState === 'hidden') return
    if (!artifactSignsStale || artifactSignsStale(SIGN_STALE_MS)) refreshArtifactSigns()
  }
  const onVisibleCheck = () => { if (document.visibilityState === 'visible') checkSigns() }
  const armSignCheck = () => {
    if (typeof window === 'undefined') return
    stopSignTimer()
    signTimer = window.setTimeout(() => {
      checkSigns()
      armSignCheck()
    }, 15 * 60 * 1000)
    window.addEventListener('focus', checkSigns)
    document.addEventListener('visibilitychange', onVisibleCheck)
  }
  armSignCheck()
  // 视图卸载时清掉，避免定时器随会话累积（引擎每进一次聊天页就 new 一个）。
  try { onUnmounted(stopSignTimer) } catch (e) { /* 无当前实例：定时器随页面存活，可接受 */ }

  return { ready, stopSignTimer }
}
