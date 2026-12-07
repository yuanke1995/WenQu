// @ts-check
// 工作区页「页头与布局」域（从 ProjectPage.vue 抽出）：改名、外观、工作区隔离开关、
// 新建对话、两栏/右栏折叠的宽度测量。
//
// 抽出理由：约 150 行，只关心「页头怎么显示、两栏摆不摆得下」；
// 与目录绑定、文件预览、事项记忆无关。

import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { message } from 'ant-design-vue'
import { updateProject, setNewSessionProject } from '../../api'
import { sessionStore, loadSessions as refreshSidebarSessions } from './../store'
import { isNarrow } from '../../h5/mobile'

const SIDE_COLLAPSE_KEY = 'app_pj_side_collapsed'

/**
 * @param {object} deps
 * @param {any} deps.id 工作区 id computed
 * @param {any} deps.form 工作区表单 ref
 * @param {any} deps.router vue-router
 */
export function useProjectLayout({ id, form, router }) {
  // ---------- 页头：改名 ----------
  const nameEditing = ref(false)
  const nameDraft = ref('')
  const nameInput = ref(/** @type {any} */ (null))
  const savingName = ref(false)

  const startRename = () => {
    nameDraft.value = form.value.name || ''
    nameEditing.value = true
    nextTick(() => nameInput.value && nameInput.value.focus({ cursor: 'all' }))
  }
  const cancelRename = () => { nameEditing.value = false }

  async function saveName() {
    const name = nameDraft.value.trim()
    if (!name) { message.warning('工作区名不能为空'); return }
    savingName.value = true
    try {
      await updateProject(id.value, { name })
      form.value.name = name
      nameEditing.value = false
      message.success('名字已更新')
      refreshSidebarSessions(undefined, { refreshProjects: true }).catch(() => {})
    } catch (e) {
      message.error('保存失败：' + (e.message || '请重试'))
    } finally {
      savingName.value = false
    }
  }

  // ---------- 页头：外观 ----------
  const lookOpen = ref(false)
  async function saveLook(patch) {
    const next = {
      icon: patch.icon !== undefined ? patch.icon : form.value.icon,
      color: patch.color !== undefined ? patch.color : form.value.color
    }
    const prev = { icon: form.value.icon, color: form.value.color }
    form.value.icon = next.icon
    form.value.color = next.color
    try {
      await updateProject(id.value, next)
    } catch (e) {
      form.value.icon = prev.icon
      form.value.color = prev.color
      message.error('外观保存失败：' + (e.message || '请重试'))
      return
    }
    refreshSidebarSessions(undefined, { refreshProjects: true }).catch(() => {})
  }

  // ---------- 页头：隔离 ----------
  const isoSaving = ref(false)
  async function saveMemoryIsolated(v) {
    const next = v === true ? 1 : 0
    const prev = form.value.memoryIsolated
    form.value.memoryIsolated = next
    isoSaving.value = true
    try {
      await updateProject(id.value, { memoryIsolated: next })
      message.success(next ? '已开启：这个工作区的对话不带入也不写入个人记忆' : '已关闭：对话照常使用个人记忆')
    } catch (e) {
      form.value.memoryIsolated = prev
      message.error('保存失败：' + (e.message || '请重试'))
    } finally {
      isoSaving.value = false
    }
  }

  // ---------- 新建对话 ----------
  const goChat = () => {
    setNewSessionProject(id.value)
    sessionStore.newChatAgent = ''
    sessionStore.newChatTick++
    router.push('/chat')
  }

  // ---------- 两栏布局 ----------
  // 是否摆两栏按内容区实测宽度判：侧栏可折叠（232/56px）、窗口可缩放，只看视口会算错
  const pjWrapEl = ref(/** @type {any} */ (null))
  const pjWrapW = ref(Math.max(0, (typeof window !== 'undefined' ? window.innerWidth : 0) - 232))
  const inlinePreview = computed(() => !isNarrow.value && pjWrapW.value >= 880)
  let pjRO = null
  // 右栏收起：按本机记忆，刷新后保持；只有摆得下两栏时才有这个动作
  const sideCollapsed = ref((() => {
    try { return localStorage.getItem(SIDE_COLLAPSE_KEY) === '1' } catch (e) { return false }
  })())
  const toggleSideCollapsed = () => {
    sideCollapsed.value = !sideCollapsed.value
    try { localStorage.setItem(SIDE_COLLAPSE_KEY, sideCollapsed.value ? '1' : '0') } catch (e) { /* 忽略 */ }
  }
  const showSide = computed(() => !inlinePreview.value || !sideCollapsed.value)

  function observeWrap() {
    if (!pjWrapEl.value || typeof ResizeObserver === 'undefined') return
    pjRO = new ResizeObserver(es => {
      const w = es[0] && es[0].contentRect ? es[0].contentRect.width : 0
      if (w) pjWrapW.value = Math.round(w)
    })
    pjRO.observe(pjWrapEl.value)
  }
  function disconnectWrap() {
    if (pjRO) pjRO.disconnect()
    pjRO = null
  }
  // 模板 ref 是 v-if 后出现的：挂载后观察一次，卸载时断开
  onMounted(() => nextTick(observeWrap))
  onUnmounted(disconnectWrap)

  return {
    nameEditing, nameDraft, nameInput, savingName, startRename, cancelRename, saveName,
    lookOpen, saveLook, isoSaving, saveMemoryIsolated, goChat,
    pjWrapEl, inlinePreview, sideCollapsed, toggleSideCollapsed, showSide,
    observeWrap, disconnectWrap
  }
}
