// @ts-check
// 产物页「列表状态与筛选」域（从 ArtifactsPage.vue 抽出）：加载、分组、筛选排序视图、
// 选择模式、重命名。
//
// 抽出理由：约 250 行，只关心「这份列表怎么来、怎么筛、怎么勾、怎么改名」；
// 与缩略图机制、下载删除移动等破坏性动作分开。

import { computed, nextTick, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import { getArtifactStats, listArtifacts, listProjects, renameArtifact } from '../../api'
import { projectOnThisComputer } from '../../utils/localExecutor'
import { SearchOutlined, FileTextOutlined } from '@ant-design/icons-vue'
import { baseName } from './artifactFormat'

const VIEW_KEY = 'artifacts.view'
const SORT_KEY = 'artifacts.sort'
const readView = () => {
  try { return localStorage.getItem(VIEW_KEY) === 'grid' ? 'grid' : 'list' } catch (e) { return 'list' }
}
const readSort = () => {
  try {
    const v = localStorage.getItem(SORT_KEY)
    return ['time_desc', 'time_asc', 'size_desc', 'size_asc', 'name_asc'].includes(v) ? v : 'time_desc'
  } catch (e) { return 'time_desc' }
}

/**
 * 加载：列表（带请求序号防串）、概览统计、工作区清单。
 * @param {object} deps
 * @param {any} deps.filters 筛选条件（reactive）
 * @param {any} deps.rows 产物行 ref
 * @param {any} deps.stats 概览统计 ref
 * @param {any} deps.projects 工作区清单 ref
 * @param {any} deps.selectedIds 勾选 id ref
 * @param {any} deps.visibleRows 当前展示的产物 computed
 * @param {any} deps.loading 加载中 ref
 * @param {any} deps.error 错误文案 ref
 * @param {(ids: Set<string>) => void} deps.onRowsPruned 列表刷新后清掉不在结果里的缩略帧
 */
function createLoader({ filters, rows, stats, projects, selectedIds, visibleRows, loading, error, onRowsPruned }) {
  let reqSeq = 0
  const load = async () => {
    const seq = ++reqSeq
    loading.value = true
    error.value = ''
    try {
      const r = await listArtifacts({
        keyword: filters.keyword.trim(),
        workspaceId: filters.workspaceId,
        kind: filters.kind,
        timeRange: filters.timeRange,
        expiring: filters.expiring,
        sort: filters.sort
      })
      if (seq !== reqSeq) return
      rows.value = (r && r.data) || []
      // 勾选只保留当前列表里仍存在的产物（搜索/刷新后失效的勾选自动剔除）
      const ids = new Set(visibleRows.value.map(x => x.id))
      selectedIds.value = selectedIds.value.filter(id => ids.has(id))
      // 已挂载的 iframe 也按同一份 id 收敛：被筛掉的卡片不再占名额
      if (onRowsPruned) onRowsPruned(ids)
    } catch (e) {
      if (seq !== reqSeq) return
      // 列表失败要说清；已有结果时保留上一次结果，由页内错误条提示重试
      error.value = e.message || '请刷新重试'
      if (!rows.value.length) rows.value = []
    } finally {
      if (seq === reqSeq) loading.value = false
    }
  }
  const loadStats = async () => {
    try {
      const r = await getArtifactStats()
      stats.value = (r && r.data) || null
    } catch (e) {
      // 统计是辅助信息，失败只隐藏概览，不影响列表
      stats.value = null
    }
  }
  const loadProjects = async () => {
    try {
      const r = await listProjects()
      projects.value = (r && r.data) || []
    } catch (e) {
      projects.value = []
    }
  }
  return { load, retry: () => { load(); loadStats() }, loadStats, loadProjects }
}

/**
 * 选择模式与重命名：勾选/全选/退出、行内改名。
 * 单独成厂是因为这两块都是「就地改一条」的小交互，与列表加载筛选分开更好改。
 * @param {object} deps
 * @param {any} deps.visibleRows 当前展示的产物 computed
 * @param {any} deps.allChecked 是否全选 computed
 * @param {any} deps.selectedIds 勾选 id ref
 * @param {any} deps.selectionMode 选择模式 ref
 * @param {() => Promise<void>} deps.load 重拉列表
 * @param {() => Promise<void>} deps.loadStats 重拉统计
 */
function createSelectOps({ visibleRows, allChecked, selectedIds, selectionMode, load, loadStats }) {
  const renameId = ref('')
  const renameDraft = ref('')
  const renameSaving = ref(false)
  let renameInputEl = /** @type {any} */ (null)
  const setRenameInput = el => { renameInputEl = el }
  const startRename = r => {
    renameId.value = r.id
    renameDraft.value = r.displayName || baseName(r.filename)
    nextTick(() => {
      const inst = renameInputEl
      inst?.focus?.()
      inst?.select?.()
    })
  }
  const cancelRename = () => { renameId.value = ''; renameDraft.value = '' }
  const saveRename = async r => {
    if (renameSaving.value) return
    renameSaving.value = true
    try {
      await renameArtifact(r.id, renameDraft.value.trim())
      message.success(renameDraft.value.trim() ? '已重命名' : '已恢复原文件名')
      cancelRename()
      await Promise.all([load(), loadStats()])
    } catch (e) {
      message.error('重命名失败：' + (e.message || '请重试'))
    } finally {
      renameSaving.value = false
    }
  }

  const enterSelection = () => { selectionMode.value = true }
  const exitSelection = () => {
    selectionMode.value = false
    selectedIds.value = []
  }
  const toggleSelect = (id, checked) => {
    if (!selectionMode.value) selectionMode.value = true
    selectedIds.value = checked
      ? [...selectedIds.value, id]
      : selectedIds.value.filter(x => x !== id)
  }
  const toggleAll = e => {
    // 两个入口共用：勾选框事件带 target.checked，底部「全选」按钮是普通点击事件
    const fromCheckbox = !!(e && e.target && typeof e.target.checked === 'boolean')
    const checked = fromCheckbox ? e.target.checked : !allChecked.value
    selectedIds.value = checked ? visibleRows.value.map(x => x.id) : []
  }
  const onRowClick = r => {
    if (!selectionMode.value) return
    toggleSelect(r.id, !selectedIds.value.includes(r.id))
  }
  const onCardClick = r => {
    if (!selectionMode.value) return
    toggleSelect(r.id, !selectedIds.value.includes(r.id))
  }

  return {
    enterSelection, exitSelection, toggleSelect, toggleAll, onRowClick, onCardClick,
    renameId, renameDraft, renameSaving, setRenameInput, startRename, cancelRename, saveRename
  }
}

/**
 * @param {object} deps
 * @param {(ids: Set<string>) => void} deps.onRowsPruned 列表刷新后清掉不在结果里的缩略帧
 */
export function useArtifactList({ onRowsPruned }) {
  const rows = ref([])
  const projects = ref([])
  const stats = ref(/** @type {any} */ (null))
  const loading = ref(false)
  const error = ref('')
  const viewMode = ref(readView())
  const selectionMode = ref(false)
  const selectedIds = ref([])
  const searchRef = ref(/** @type {any} */ (null))
  const filters = reactive({
    keyword: '',
    workspaceId: '',
    kind: 'all',
    timeRange: 'all',
    expiring: false,
    sort: readSort()
  })

  // 工作区容器：产物按工作区分组展示。空数组时退化成单列表（接口挂掉也不该让页面白屏）
  const realProjects = computed(() => projects.value.filter(p =>
    p.purpose !== 'conversation' && projectOnThisComputer(p)))
  /** 别的电脑上的工作区：产物仍属账号，但这一页不列（否则同名工作区会出现两档分不清的 chip） */
  const otherComputerIds = computed(() => new Set(
    projects.value.filter(p => p.purpose !== 'conversation' && !projectOnThisComputer(p)).map(p => p.id)))
  /** 当前要展示的产物：接口按账号返回，这里剔掉属于别的电脑工作区的那部分（勾选/全选也据此算） */
  const visibleRows = computed(() => rows.value.filter(r => !otherComputerIds.value.has(r.workspaceId)))
  /** conversation 工作区（快速对话）的 id：它的产物在分组时并入「会话」栏，不再单独出一个兜底容器分组 */
  const conversationProjectId = computed(() => (projects.value.find(p => p.purpose === 'conversation') || {}).id || '')

  const hasFilters = computed(() => !!filters.keyword.trim() || !!filters.workspaceId
    || filters.kind !== 'all' || filters.timeRange !== 'all' || filters.expiring)
  const resultCount = computed(() => visibleRows.value.length)
  const resultSize = computed(() => visibleRows.value.reduce((n, r) => n + (Number(r.size) || 0), 0))

  const selectedRows = computed(() => visibleRows.value.filter(r => selectedIds.value.includes(r.id)))
  const selectedSize = computed(() => selectedRows.value.reduce((n, r) => n + (Number(r.size) || 0), 0))
  const allChecked = computed(() => visibleRows.value.length > 0 && selectedIds.value.length === visibleRows.value.length)
  const someChecked = computed(() => selectedIds.value.length > 0 && selectedIds.value.length < visibleRows.value.length)

  const emptyTitle = computed(() => {
    if (hasFilters.value) return '没有匹配的产物'
    return rows.value.length ? '产物在别的电脑的工作区里' : '还没有产物'
  })
  const emptyHint = computed(() => {
    if (hasFilters.value) return '试试更短的关键词，或清除类型/时间筛选'
    return rows.value.length
      ? '「我的产物」只列这台电脑上的工作区，换到那台电脑后可见'
      : '在对话里让 AI 把结果整理成一份清单、表格或网页，生成的文件会自动出现在这里。'
  })
  const emptyIcon = computed(() => (hasFilters.value ? SearchOutlined : FileTextOutlined))

  // ==================== 列表 / 分组 ====================
  const groups = computed(() => {
    const byKey = new Map()
    for (const r of visibleRows.value) {
      const raw = r.workspaceId || ''
      const k = raw && raw === conversationProjectId.value ? '' : raw
      if (!byKey.has(k)) byKey.set(k, [])
      byKey.get(k).push(r)
    }
    const out = []
    for (const p of realProjects.value) {
      if (byKey.has(p.id)) out.push({ key: p.id, title: p.displayName || p.name || '未命名工作区', rows: byKey.get(p.id) })
    }
    // 接口里已经不存在的工作区（被删）单独兜住，不让这些产物的分组凭空消失
    for (const [k, list] of byKey) {
      if (!k) continue
      if (!projects.value.some(p => p.id === k)) out.push({ key: k, title: '已删除的工作区', rows: list })
    }
    if (byKey.has('')) out.push({ key: '', title: '会话', rows: byKey.get('') })
    return out
  })

  const loader = createLoader({ filters, rows, stats, projects, selectedIds, visibleRows, loading, error, onRowsPruned })
  const { load, loadStats } = loader

  // ==================== 筛选 / 排序 / 视图 ====================
  const applyFilters = () => {
    if (selectionMode.value) exitSelection()
    load()
  }
  const resetAll = () => {
    filters.keyword = ''
    filters.workspaceId = ''
    filters.kind = 'all'
    filters.timeRange = 'all'
    filters.expiring = false
    applyFilters()
  }
  const clearFilters = resetAll
  const selectProject = id => {
    if (filters.workspaceId === id) return
    filters.workspaceId = id
    applyFilters()
  }
  const selectKind = k => {
    if (filters.kind === k) return
    filters.kind = k
    applyFilters()
  }
  const toggleExpiring = () => {
    filters.expiring = !filters.expiring
    applyFilters()
  }
  const selectMonth = () => {
    filters.timeRange = filters.timeRange === 'mtd' ? 'all' : 'mtd'
    applyFilters()
  }
  const onSortChange = () => {
    try { localStorage.setItem(SORT_KEY, filters.sort) } catch (e) { /* 隐私模式 */ }
    applyFilters()
  }
  const setView = mode => {
    if (viewMode.value === mode) return
    viewMode.value = mode
    try { localStorage.setItem(VIEW_KEY, mode) } catch (e) { /* 隐私模式 */ }
  }
  // 搜索防抖：300ms；清空立即恢复（不然用户以为产物少了）
  let keywordTimer = null
  const onKeywordInput = () => {
    clearTimeout(keywordTimer)
    if (!filters.keyword.trim()) { applyFilters(); return }
    keywordTimer = setTimeout(applyFilters, 300)
  }
  const stopKeywordTimer = () => clearTimeout(keywordTimer)

  const sel = createSelectOps({ visibleRows, allChecked, selectedIds, selectionMode, load, loadStats })
  const { exitSelection } = sel

  return {
    rows, projects, stats, loading, error, viewMode, selectionMode, selectedIds, searchRef, filters,
    realProjects, visibleRows, conversationProjectId, hasFilters, resultCount, resultSize,
    selectedRows, selectedSize, allChecked, someChecked, emptyTitle, emptyHint, emptyIcon,
    groups, ...loader,
    applyFilters, resetAll, clearFilters, selectProject, selectKind, toggleExpiring, selectMonth,
    onSortChange, setView, onKeywordInput, stopKeywordTimer,
    ...sel
  }
}
