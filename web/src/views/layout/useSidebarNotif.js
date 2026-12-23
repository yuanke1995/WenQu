// @ts-check
// 侧栏「通知铃铛」域（从 AppLayout.vue 抽出）：未读数、列表、待处理分档、点开跳转。
//
// 抽出理由：约 60 行，只关心铃铛 popover 的呈现与「点开跳哪」的路由语义；
// 取数口径（30s 轮询 / 乐观置已读）在 chat/useNotifications.js 共用，这里只是接线。
// H5 外壳的通知 sheet 经 provide 拿同一份实例——各调一次 useNotifications
// 会造出两份未读数，角标与列表会各说各话。

import { ref, computed } from 'vue'
import { EVENTS } from '../../utils/events.js'
import { useNotifications, notifBucket, notifTarget } from '../../chat/useNotifications'

/**
 * @param {object} deps
 * @param {any} deps.router vue-router
 * @param {(to: any) => void} deps.goChat 切会话（窄屏 replace / 宽屏 push）
 */
export function useSidebarNotif({ router, goChat }) {
  const notifOpen = ref(false)
  // 默认落在「全部」：打开先看全部通知，「待处理」按需切换
  const notifTab = ref('all')
  const notif = useNotifications()
  const { items: notifItems, loading: notifLoading, unreadCount, error: notifError,
    loadList: loadNotifs, markRead, markAllRead: markAllReadApi, markUnread, remove } = notif
  const onNotifOpen = open => { if (open) loadNotifs() }
  const markAllRead = () => markAllReadApi()
  // 「待处理」只算还真的在等人的：actionable=false 的已处理项留在「全部」里做历史
  const isPendingAction = n => notifBucket(n.type) === 'action' && n.actionable !== false
  const notifActionCount = computed(() => notifItems.value.filter(isPendingAction).length)
  const notifVisibleItems = computed(() => notifTab.value === 'all'
    ? notifItems.value
    : notifItems.value.filter(isPendingAction))
  const markNotifUnread = n => markUnread(n)
  const deleteNotif = n => remove(n)
  // 点击通知：置已读（乐观更新，失败回滚在共用单元里），再按共享深链跳转
  const openNotif = n => {
    markRead(n)
    const to = notifTarget(n)
    if (to) {
      if (typeof to === 'object' && to.path === '/chat') goChat(to)
      else router.push(to).catch(() => {})
    }
    notifOpen.value = false
  }

  // 铃铛 → 通知中心页 / 通知设置
  // 「查看全部通知」语义落在「全部」页签；直接进 /notifications 仍是默认「待处理」。
  // 已在通知中心且地址完全一致时 vue-router 判重复导航（resolve 出 failure），派事件让页内兜底重置
  const goNotifCenter = () => {
    notifOpen.value = false
    router.push('/notifications?bucket=all').then(failure => {
      if (failure) window.dispatchEvent(new CustomEvent(EVENTS.NOTIF_GOTO, { detail: { bucket: 'all' } }))
    })
  }
  const goNotifSettings = () => { notifOpen.value = false; router.push('/profile?panel=notify') }

  return {
    notif, notifOpen, notifTab, notifItems, notifLoading, unreadCount, notifError,
    notifActionCount, notifVisibleItems, onNotifOpen, markAllRead, markNotifUnread, deleteNotif,
    openNotif, goNotifCenter, goNotifSettings
  }
}
