// @ts-check
// 个人设置「归档管理」域：已归档会话的搜索、按工作区分组、恢复、永久删除、全部永久删除，
// 以及自动归档开关与不活跃天数（config-schema personal 键 session.autoArchiveEnabled/Days）。
//
// 归档是非破坏操作（deleted 保持 0），恢复无需确认；永久删除是破坏操作，必须二次确认。

import { computed, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  getUserPreference, setUserPreference,
  listArchivedSessions, countArchivedSessions, unarchiveSessionApi, purgeArchivedSessions
} from '../../api'
import { fmtTime } from './profileFormat'

// 自动归档是个人偏好（c_ai_user 列，走 /user/preference 读写），不是系统设置项
const ARCHIVE_DAYS_OPTIONS = [
  { value: 3, label: '3 天' }, { value: 7, label: '7 天' },
  { value: 15, label: '15 天' }, { value: 30, label: '30 天' }
]

/**
 * @param {object} deps
 * @param {any} deps.router vue-router（恢复后跳回该会话）
 */
export function useProfileArchives({ router }) {
  // ---- 已归档会话 ----
  const archives = ref(/** @type {any[]} */ ([]))
  const archLoading = ref(false)
  const archBusy = ref('')
  const archKeyword = ref('')
  const archHasMore = ref(false)
  const archCursor = ref(/** @type {number|null} */ (null))

  async function loadArchives() {
    archLoading.value = true
    try {
      const r = await listArchivedSessions(archKeyword.value.trim(), null)
      const d = (r && r.data) || {}
      archives.value = d.items || []
      archHasMore.value = !!d.hasMore
      archCursor.value = d.nextCursor ?? null
    } catch (e) { message.error(e.message || '归档列表加载失败') }
    finally { archLoading.value = false }
  }

  async function searchArchives() {
    await loadArchives()
  }

  async function loadMoreArchives() {
    if (!archHasMore.value || archLoading.value) return
    archLoading.value = true
    try {
      const r = await listArchivedSessions(archKeyword.value.trim(), archCursor.value)
      const d = (r && r.data) || {}
      archives.value = [...archives.value, ...(d.items || [])]
      archHasMore.value = !!d.hasMore
      archCursor.value = d.nextCursor ?? null
    } catch (e) { message.error(e.message || '加载更多失败') }
    finally { archLoading.value = false }
  }

  /** 按工作区分组展示（工作区名由后端 workspaceId 语义决定；未挂工作区的归到「未归类」）。 */
  const archGroups = computed(() => {
    const groups = /** @type {Record<string, any[]>} */ ({})
    for (const s of archives.value) {
      const key = s.projectName || '未归类'
      if (!groups[key]) groups[key] = []
      groups[key].push(s)
    }
    return Object.entries(groups).map(([name, items]) => ({ name, items }))
  })

  /** 恢复：非破坏操作即时生效，回到主列表；当前会话页若停在同一路由则跳到该会话。 */
  const restoreSession = async s => {
    if (archBusy.value) return
    archBusy.value = s.id
    try {
      await unarchiveSessionApi(s.id)
      message.success('已恢复到会话列表')
      archives.value = archives.value.filter(x => x.id !== s.id)
      router.push({ path: '/chat', query: { sid: s.id } }).catch(() => {})
    } catch (e) { message.error(e.message || '恢复失败') }
    finally { archBusy.value = '' }
  }

  const purgeOne = s => {
    Modal.confirm({
      title: '永久删除该会话？',
      content: `「${s.title || '未命名会话'}」及其消息将被永久删除，不可恢复。`,
      okText: '永久删除', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        try {
          await purgeArchivedSessions([s.id])
          message.success('已永久删除')
          archives.value = archives.value.filter(x => x.id !== s.id)
        } catch (e) { message.error(e.message || '永久删除失败') }
      }
    })
  }

  const purgeAll = () => {
    Modal.confirm({
      title: '全部永久删除？',
      content: '所有归档会话及其消息将被永久删除，不可恢复。',
      okText: '全部永久删除', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        try {
          await purgeArchivedSessions([], true)
          message.success('已永久删除全部归档会话')
          archives.value = []
        } catch (e) { message.error(e.message || '永久删除失败') }
      }
    })
  }

  // ---- 自动归档设置（个人偏好 c_ai_user 列，走 /user/preference 读写，改动即时保存） ----
  const autoOn = ref(false)
  const autoDays = ref(7)
  const autoSaving = ref(false)

  async function loadAutoSettings() {
    try {
      const r = await getUserPreference()
      const d = (r && r.data) || {}
      autoOn.value = !!d.autoArchiveEnabled
      const raw = Number(d.autoArchiveDays)
      autoDays.value = ARCHIVE_DAYS_OPTIONS.some(o => o.value === raw) ? raw : 7
    } catch (e) { /* 读失败按关闭渲染，切换开关时会重新落库 */ }
  }

  async function saveAutoOn(checked) {
    autoSaving.value = true
    try {
      await setUserPreference({ autoArchiveEnabled: checked })
      autoOn.value = checked
      message.success('已保存')
    } catch (e) {
      message.error(e.message || '保存失败')
    } finally { autoSaving.value = false }
  }

  async function saveAutoDays(days) {
    autoSaving.value = true
    try {
      await setUserPreference({ autoArchiveDays: days })
      autoDays.value = days
      message.success('已保存')
    } catch (e) {
      message.error(e.message || '保存失败')
    } finally { autoSaving.value = false }
  }

  const autoHint = computed(() => autoOn.value
    ? `超过 ${autoDays.value} 天没有新消息的普通会话会移入归档（置顶和收藏的会话除外）`
    : '已关闭，已归档的会话保持不变')

  async function openArchives() {
    await Promise.all([loadArchives(), loadAutoSettings(), countArchivedSessions().catch(() => null)])
  }

  return {
    archives, archLoading, archBusy, archKeyword, archHasMore, archCursor, archGroups,
    loadArchives, searchArchives, loadMoreArchives, restoreSession, purgeOne, purgeAll,
    autoOn, autoDays, autoSaving, autoHint, ARCHIVE_DAYS_OPTIONS,
    loadAutoSettings, saveAutoOn, saveAutoDays, openArchives,
    fmtTime
  }
}
