// @ts-check
// 「会话与工作区动作」域（从 AppLayout.vue 抽出）：会话重命名/置顶/收藏/删除/批量删除、
// 移动到工作区、工作区重命名/归档/删除、这台电脑（设备选择）、侧栏右键菜单。
//
// 抽出理由：约 330 行，只关心「对一条会话或一个工作区做什么」；与菜单编辑、侧栏分组无关。
// 摊在 1900 行外壳里时，改一条删除口径要在模板与十几处函数之间翻找。

import { ref, reactive, computed, nextTick, onUnmounted } from 'vue'
import {
  deleteSessionApi, renameSessionApi, pinSession, favoriteSession, batchDeleteSessionsApi,
  archiveSessionApi, setNewSessionProject, updateProject, deleteProject, setProjectStatus,
  listProjects, moveSessionProject, openProjectFolder, listExecutors
} from '../../api'
import { localExecutorId, setLocalExecutorId } from '../../utils/localExecutor'
import { sessionStore, loadSessions, chatStreams } from '../store'
import { exportSessionMarkdown } from '../exportMd'

// ==================== 移动到工作区（会话归属可改） ====================
// 会话归属可事后整理：产物由后端随会话一起走，文件本身留在旧工作区（弹窗里说清）。
export const MOVE_SESSION_NOTE = '移动后，此前在旧工作区目录里产生的文件仍留在原处；之后新写的文件才进新工作区。该对话交出的产物会跟着一起走。'

/**
 * @param {object} deps
 * @param {any} deps.route vue-router 当前路由
 * @param {any} deps.router vue-router
 * @param {any} deps.message antd message
 * @param {any} deps.Modal antd Modal
 * @param {any} deps.searchKw 会话搜索词 ref（批量删除后按当前搜索重拉）
 * @param {any} deps.allVisibleSessions 当前可见会话列表 computed
 * @param {(sid: string) => void} deps.requestShareOpen 打开分享面板
 * @param {(sid: string) => void} deps.openShareManage 打开分享管理
 */
export function useSidebarActions(deps) {
  const {
    route, router, message, Modal, searchKw, allVisibleSessions, requestShareOpen, openShareManage
  } = deps

  const batch = createBatchDelete({ route, router, message, Modal, searchKw, allVisibleSessions })

  // ---- 会话：置顶 / 收藏 / 重命名 ----
  const togglePin = async s => {
    try {
      await pinSession(s.id, s.isPinned !== 1)
      await loadSessions()
    } catch (e) { message.error(e.message || '操作失败') }
  }
  const toggleFavorite = async s => {
    try {
      await favoriteSession(s.id, s.isFavorite !== 1)
      await loadSessions()
    } catch (e) { message.error(e.message || '操作失败') }
  }

  // 会话重命名就地改：与工作区同一套 UX——名字换输入框，回车/失焦保存、Esc 取消。
  // 同一时刻只允许一行进入编辑态；不做空标题/同名提交，直接当取消处理（和工作区一样静默）。
  const renameSessionId = ref('')
  const renameSessionDraft = ref('')
  const renameSessionInputEl = ref(/** @type {any} */ (null))
  const setRenameSessionInputEl = el => { renameSessionInputEl.value = el }
  // 重命名用多行输入：标题在 232px 的侧栏里一行放不下，input 只能横向滚到末尾。
  // textarea 按内容自动撑高（最多 96px，再多内部滚动），整段文字始终在视野里，点哪删哪。
  const autoGrowRenameInput = () => {
    const el = renameSessionInputEl.value
    if (!el) return
    el.style.height = 'auto'
    el.style.height = Math.min(el.scrollHeight, 96) + 'px'
  }
  const startSessionRename = s => {
    renameSessionId.value = s.id
    renameSessionDraft.value = s.title || ''
    nextTick(() => {
      const el = renameSessionInputEl.value
      if (!el) return
      el.focus()
      el.select()
      autoGrowRenameInput()
      // 全选后浏览器常把光标停在末尾（长标题会停在最后一行），拉回顶部：从第一个字开始看
      el.scrollTop = 0
    })
  }
  const endSessionRename = () => { renameSessionId.value = '' }
  const cancelSessionRename = () => { endSessionRename() }
  const commitSessionRename = async s => {
    if (renameSessionId.value !== s.id) return
    const name = (renameSessionDraft.value || '').trim()
    endSessionRename()
    if (!name || name === (s.title || '')) return
    try {
      await renameSessionApi(s.id, name)
      message.success('已重命名')
      await loadSessions()
    } catch (e) { message.error(e.message || '重命名失败') }
  }

  // ---- 删除会话 ----
  const delSession = async sid => {
    try {
      // 删除流式中的会话：先中止其后台流（连接断开后后端在下次 SSE 发送失败时取消本轮，
      // 不再往已删除的会话落库回答），并移除记录防止切回时把死消息接回视图
      const st = chatStreams.get(sid)
      if (st) {
        chatStreams.delete(sid)
        st.abort.abort()
      }
      await deleteSessionApi(sid)
      message.success('会话已删除')
      await loadSessions()
      if (route.query.sid === sid) {
        router.push('/chat').catch(() => {})
        sessionStore.autoPickTick++
      }
    } catch (e) { message.error(e.message || '删除失败') }
  }
  const confirmDelete = s => {
    Modal.confirm({
      title: '删除该会话？',
      content: '会话与消息记录会被删除，不可恢复。',
      okText: '删除', okType: 'danger', cancelText: '取消',
      onOk: () => delSession(s.id)
    })
  }

  // ---- 移动到工作区 ----
  const moveOpen = ref(false)
  const moveTarget = ref(/** @type {any} */ (null))
  const moveProjects = ref(/** @type {any[]} */ ([]))
  const moveSaving = ref(false)
  const openMoveSession = async s => {
    moveTarget.value = s
    moveOpen.value = true
    try {
      const r = await listProjects()
      moveProjects.value = (r && r.data) || []
    } catch (e) {
      moveProjects.value = []
      message.error('工作区列表加载失败，暂时无法移动')
    }
  }
  const doMoveSession = async projectId => {
    const s = moveTarget.value
    if (!s) return
    moveSaving.value = true
    try {
      await moveSessionProject(s.id, projectId)
      message.success(projectId ? '已移动到该工作区' : '已摘掉工作区归属')
      moveOpen.value = false
      await loadSessions(undefined, { refreshProjects: true })
    } catch (e) {
      message.error('移动失败：' + (e.message || '请重试'))
    } finally {
      moveSaving.value = false
    }
  }

  // ---- 归档会话：移出主列表（非破坏操作，到个人设置「归档管理」可恢复），无需确认弹窗 ----
  const archiveSession = async s => {
    try {
      const st = chatStreams.get(s.id)
      if (st) {
        chatStreams.delete(s.id)
        st.abort.abort()
      }
      await archiveSessionApi(s.id)
      message.success('已归档，到个人设置「归档管理」可找回')
      await loadSessions()
      if (route.query.sid === s.id) {
        router.push('/chat').catch(() => {})
        sessionStore.autoPickTick++
      }
    } catch (e) { message.error(e.message || '归档失败') }
  }

  // ---- 会话 ⋯ 菜单分派 ----
  const sessionMenu = (s, key) => {
    if (key === 'rename') startSessionRename(s)
    else if (key === 'favorite') toggleFavorite(s)
    else if (key === 'export') exportSessionMarkdown(s.id, s.title || 'AI对话')
    else if (key === 'share') requestShareOpen(s)
    else if (key === 'share-manage') openShareManage(s.id)
    else if (key === 'move') openMoveSession(s)
    else if (key === 'archive') archiveSession(s)
    else if (key === 'batch') batch.enterBatchMode()
    else if (key === 'delete') confirmDelete(s)
  }

  return {
    togglePin, toggleFavorite, archiveSession,
    renameSessionId, renameSessionDraft, setRenameSessionInputEl, autoGrowRenameInput,
    startSessionRename, cancelSessionRename, commitSessionRename, sessionMenu,
    delSession, confirmDelete,
    ...batch,
    moveOpen, moveTarget, moveProjects, moveSaving, openMoveSession, doMoveSession
  }
}

/** 会话批量删除：勾选集合 + 确认 + 中止后台流后批量删 */
function createBatchDelete({ route, router, message, Modal, searchKw, allVisibleSessions }) {
  // ---- 批量删除 ----
  const batchMode = ref(false)
  const batchSel = ref(new Set())
  const allSelected = computed(() =>
    allVisibleSessions.value.length > 0 && allVisibleSessions.value.every(s => batchSel.value.has(s.id)))
  const enterBatchMode = () => { batchMode.value = true; batchSel.value = new Set() }
  const exitBatchMode = () => { batchMode.value = false; batchSel.value = new Set() }
  const toggleBatchSel = id => {
    const next = new Set(batchSel.value)
    if (next.has(id)) next.delete(id); else next.add(id)
    batchSel.value = next
  }
  const toggleSelectAll = () => {
    batchSel.value = allSelected.value ? new Set() : new Set(allVisibleSessions.value.map(s => s.id))
  }
  const confirmBatchDelete = () => {
    const ids = [...batchSel.value]
    if (!ids.length) return
    Modal.confirm({
      title: `删除选中的 ${ids.length} 个会话？`,
      content: '会话与消息记录会被删除，不可恢复。',
      okText: '删除', okType: 'danger', cancelText: '取消',
      onOk: () => doBatchDelete(ids)
    })
  }
  const doBatchDelete = async ids => {
    try {
      // 与单个删除一致：先中止选中会话的后台流，防止往已删除的会话落库回答
      ids.forEach(sid => {
        const st = chatStreams.get(sid)
        if (st) { chatStreams.delete(sid); st.abort.abort() }
      })
      const res = await batchDeleteSessionsApi(ids)
      message.success(`已删除 ${res?.deleted ?? ids.length} 个会话`)
      exitBatchMode()
      await loadSessions(searchKw.value.trim())
      // 当前打开的会话在被删列表里 → 回对话页重新挑会话
      if (route.query.sid && ids.includes(route.query.sid)) {
        router.push('/chat').catch(() => {})
        sessionStore.autoPickTick++
      }
    } catch (e) { message.error(e.message || '批量删除失败') }
  }

  return {
    batchMode, batchSel, allSelected, enterBatchMode, exitBatchMode, toggleBatchSel, toggleSelectAll,
    confirmBatchDelete, doBatchDelete
  }
}

/**
 * 工作区（Project）动作 + 「这台电脑」设备选择 + 侧栏右键菜单。
 * 与会话动作分开：这一段只碰工作区与设备，不碰会话。
 *
 * @param {object} deps
 * @param {any} deps.router vue-router
 * @param {any} deps.message antd message
 * @param {() => void} deps.onLocalWsCreated 新建工作区后的落点（由页面提供）
 */
export function useProjectActions({ router, message }) {
  // ---- 这台电脑（工作区按设备归属显示） ----
  // 同一个账号在多台电脑登录时，服务端按账号返回全部工作区；页面记住当前这台电脑的设备 id，
  // store 才只列它名下的工作区。本地开发态由启动脚本注入，线上页面在这里选一次。
  const localDeviceOpen = ref(false)
  const localDevicePicked = ref('')
  // 只放在线设备：历年授权留下的离线设备不能当「这台电脑」，也不该混进候选里
  const localDevices = ref(/** @type {any[]} */ ([]))
  const localDeviceSaving = ref(false)
  const currentDeviceId = ref(localExecutorId())
  // 已认出本机设备就只读锁定；界面不提供把它改成另一台电脑的入口
  const needPick = computed(() => !currentDeviceId.value)
  const currentDevice = computed(() => localDevices.value.find(d => d.id === currentDeviceId.value) || null)
  const currentDeviceName = computed(() => currentDevice.value
    ? (currentDevice.value.name || currentDeviceId.value)
    : '这台电脑的执行器不在线')
  const currentDeviceOnline = computed(() => !!currentDevice.value && !!currentDevice.value.online)
  const localDeviceOptions = computed(() => localDevices.value.map(d => ({
    value: d.id, label: d.name || d.id
  })))
  const openLocalDevice = async () => {
    localDeviceOpen.value = true
    currentDeviceId.value = localExecutorId()
    localDevicePicked.value = currentDeviceId.value
    try {
      const r = await listExecutors()
      const all = (r && r.data) || []
      // 本机设备被撤销/删除后自动清掉旧身份，回到一次性选择，不需要用户手动「重新选」
      if (currentDeviceId.value && !all.some(d => d.id === currentDeviceId.value)) {
        setLocalExecutorId('')
        currentDeviceId.value = ''
        localDevicePicked.value = ''
      }
      localDevices.value = all.filter(d => d.online)
    } catch (e) { localDevices.value = [] }
  }
  const saveLocalDevice = async () => {
    if (!localDevicePicked.value) { message.warning('先选一台执行器'); return }
    localDeviceSaving.value = true
    try {
      setLocalExecutorId(localDevicePicked.value)
      currentDeviceId.value = localDevicePicked.value
      localDeviceOpen.value = false
      await loadSessions(undefined, { refreshProjects: true })
    } finally { localDeviceSaving.value = false }
  }

  // ---- 工作区重命名就地编辑：同一时刻只允许一行进入编辑态 ----
  const newWsOpen = ref(false)
  const renameProjectId = ref('')
  const renameDraft = ref('')
  const renameInputEl = ref(/** @type {any} */ (null))
  const setRenameInputEl = el => { renameInputEl.value = el }
  const startProjectRename = space => {
    renameProjectId.value = space.id
    renameDraft.value = space.name || ''
    nextTick(() => {
      const el = renameInputEl.value
      if (el) { el.focus(); el.select() }
    })
  }
  const cancelProjectRename = () => { renameProjectId.value = '' }
  const commitProjectRename = async row => {
    if (renameProjectId.value !== row.id) return
    const name = (renameDraft.value || '').trim()
    renameProjectId.value = ''
    if (!name || name === (row.name || '')) return
    try {
      await updateProject(row.id, { name })
      row.name = name
      message.success('已重命名')
      loadSessions(undefined, { refreshProjects: true }).catch(() => {})
    } catch (e) {
      message.error('重命名失败：' + (e.message || '请重试'))
    }
  }

  // ---- 删除工作区（只摘归属，本机文件不动） ----
  const delOpen = ref(false)
  const delTarget = ref(/** @type {any} */ (null))
  const delSaving = ref(false)
  const doDeleteProject = async () => {
    const space = delTarget.value
    if (!space) return
    delSaving.value = true
    try {
      await deleteProject(space.id)
      message.success('已删除')
      delOpen.value = false
      // 删掉的正是「下次新对话」的目标工作区 → 清掉，否则新会话会带一个不存在的 projectId
      setNewSessionProject('')
      await loadSessions(undefined, { refreshProjects: true })
    } catch (e) {
      message.error('删除失败：' + (e.message || '请重试'))
    } finally {
      delSaving.value = false
    }
  }

  const spaceMenu = (space, key) => {
    if (!space) return
    if (key === 'new-ws') { newWsOpen.value = true; return }
    if (key === 'device') { openLocalDevice(); return }
    if (key === 'open') {
      if (space.id) router.push('/project/' + space.id).catch(() => {})
      return
    }
    if (key === 'folder') {
      if (!space.id) return
      openProjectFolder(space.id)
        .catch(e => message.warning(e.message || '打开失败：先确认那台电脑上的执行器在线'))
      return
    }
    if (key === 'rename') { startProjectRename(space); return }
    if (key === 'archive' || key === 'restore') {
      const next = key === 'archive' ? 'archived' : 'active'
      setProjectStatus(space.id, next).then(async () => {
        // 归档后这个工作区不再有「新建对话」入口；如果它正是新会话的落点，清掉，
        // 否则下一次「新建对话」会悄悄落进一个已经收起的工作区
        if (next === 'archived') setNewSessionProject('')
        message.success(next === 'archived' ? '已归档' : '已恢复')
        await loadSessions(undefined, { refreshProjects: true })
      }).catch(e => message.error('操作失败：' + (e.message || '请重试')))
      return
    }
    if (key === 'delete') {
      // 删除二选一弹窗与工作区页共用一套：保留文件（默认）/ 连文件一起删
      delTarget.value = space
      delOpen.value = true
    }
  }

  return {
    localDeviceOpen, localDevicePicked, localDevices, localDeviceSaving, needPick,
    currentDeviceName, currentDeviceOnline, localDeviceOptions, openLocalDevice, saveLocalDevice,
    newWsOpen, renameProjectId, renameDraft, setRenameInputEl,
    startProjectRename, cancelProjectRename, commitProjectRename,
    delOpen, delTarget, delSaving, doDeleteProject, spaceMenu
  }
}

/**
 * 侧栏右键菜单（会话行 / 工作区头）：一份浮层服务两种目标。
 *
 * 右键时记下光标坐标（fixed 定位即 clientX/Y），kind 决定铺哪套菜单项；
 * 点选后直接复用 sessionMenu / spaceMenu。
 *
 * @param {object} deps
 * @param {any} deps.batchMode 批量模式 ref（批量态整行是勾选热区，右键不抢语义）
 * @param {any} deps.sessionMenu 会话菜单分派
 * @param {any} deps.spaceMenu 工作区菜单分派
 */
export function useContextMenu({ batchMode, sessionMenu, spaceMenu }) {
  const ctxMenu = reactive({ open: false, kind: '', x: 0, y: 0, target: /** @type {any} */ (null) })
  // 浮层本体：开出来先按光标摆，下一帧量到真实尺寸再把贴边的那一侧翻回来（右键在屏幕右下角时不会出屏）
  const ctxMenuEl = ref(/** @type {any} */ (null))
  // 右键浮层没有 trigger，点外/滚动/Esc/失焦全靠这三条监听自己收口。
  // 点菜单项时 pointerdown 落在浮层内（.ctx-menu），这里放行，让 a-menu 的 click 正常执行。
  const ctxOnPointerDown = ev => {
    if (ev.target && ev.target.closest && ev.target.closest('.ctx-menu')) return
    closeCtxMenu()
  }
  const ctxOnKeyDown = ev => { if (ev.key === 'Escape') closeCtxMenu() }
  const ctxOnScroll = () => closeCtxMenu()
  const bindCtxClose = () => {
    unbindCtxClose()
    document.addEventListener('pointerdown', ctxOnPointerDown, true)
    document.addEventListener('keydown', ctxOnKeyDown, true)
    window.addEventListener('scroll', ctxOnScroll, true)
    window.addEventListener('blur', ctxOnScroll)
  }
  const unbindCtxClose = () => {
    document.removeEventListener('pointerdown', ctxOnPointerDown, true)
    document.removeEventListener('keydown', ctxOnKeyDown, true)
    window.removeEventListener('scroll', ctxOnScroll, true)
    window.removeEventListener('blur', ctxOnScroll)
  }
  const openCtxMenu = async (ev, kind, target) => {
    ctxMenu.kind = kind
    ctxMenu.target = target
    ctxMenu.x = ev.clientX
    ctxMenu.y = ev.clientY
    ctxMenu.open = true
    bindCtxClose()
    await nextTick()
    const el = ctxMenuEl.value
    if (!el) return
    const r = el.getBoundingClientRect()
    const maxX = window.innerWidth - r.width - 8
    const maxY = window.innerHeight - r.height - 8
    ctxMenu.x = Math.min(ev.clientX, Math.max(8, maxX))
    ctxMenu.y = Math.min(ev.clientY, Math.max(8, maxY))
  }
  const closeCtxMenu = () => {
    ctxMenu.open = false
    unbindCtxClose()
  }
  // 组件销毁时别把全局监听留下（否则换页后仍会对着已卸载的浮层调用 close）
  onUnmounted(unbindCtxClose)

  const onSessionCtxMenu = (ev, s) => {
    // 批量态整行是勾选热区，右键不抢语义（也避免和批量全选打架）
    if (batchMode.value) return
    openCtxMenu(ev, 'session', s)
  }
  const onSpaceCtxMenu = (ev, space) => {
    // 与行尾 ⋯ 同一判据：不可选（隐式兜底/归档组占位）的工作区不提供操作
    if (!space.selectable) return
    openCtxMenu(ev, 'space', space)
  }
  const onCtxSessionMenu = ({ key }) => {
    const s = ctxMenu.target
    closeCtxMenu()
    if (s) sessionMenu(s, key)
  }
  const onCtxSpaceMenu = ({ key }) => {
    const space = ctxMenu.target
    closeCtxMenu()
    if (space) spaceMenu(space, key)
  }

  return {
    ctxMenu, ctxMenuEl, onSessionCtxMenu, onSpaceCtxMenu, onCtxSessionMenu, onCtxSpaceMenu
  }
}
