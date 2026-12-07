// @ts-check
// 文档页「列表与队列」域（从 DocumentsPage.vue 抽出）：文档列表拉取/轮询、状态筛选、
// 标签筛选、作废任务抽屉、概览文案。
//
// 抽出理由：这一域是「一份文档列表 + 若干纯派生（计数/筛选/概览）+ 一个 3s 轮询」，
// 与上传、知识块、回收站互不相干；摊在 1700 行 SFC 里时，改一条轮询口径要在模板与
// 十几个函数之间翻找。
//
// 依赖注入：api / message / route / currentKbId / 是否管理员都由调用方传入。

import { ref, computed } from 'vue'

/** 文件大小展示（列表概览与行内共用） */
export const fmtSize = s => !s ? '-' : s < 1024 ? s + ' B' : s < 1048576 ? (s / 1024).toFixed(1) + ' KB' : (s / 1048576).toFixed(1) + ' MB'

/** 作废（终态失败）解析任务抽屉：下钻明细 + 重解析 / 清理孤儿任务 */
function createDeadTasks({ api, message, currentKbId, route, fetchQueueStats }) {
  /** 「作废」抽屉：下钻看终态失败任务的明细（文档名/原因/完成时间），可重解析或清理孤儿任务 */
  const deadDrawerVisible = ref(false)
  const deadLoading = ref(false)
  const deadList = ref(/** @type {any[]} */ ([]))
  async function openDeadDrawer () {
    deadDrawerVisible.value = true
    await fetchDeadList()
  }
  async function fetchDeadList () {
    deadLoading.value = true
    try {
      const r = await api.getDocumentDeadTasks(currentKbId.value || route.params.kbId)
      deadList.value = (r && r.success ? (r.data || []) : []).map((it) => ({
        taskId: it.task_id,
        docId: it.doc_id,
        kbId: it.kb_id,
        fileName: it.file_name || '（文档已删除/缺失）',
        attempt: Number(it.attempt || 0),
        maxAttempt: Number(it.max_attempt || 0),
        error: it.error || '',
        finishTime: it.finish_time || ''
      }))
    } catch (e) { message.error(e.message || '加载作废任务失败') }
    finally { deadLoading.value = false }
  }
  const deadReparsingId = ref('')
  async function reparseFromDead (row) {
    deadReparsingId.value = row.taskId
    try {
      const r = await api.reparseDocument(row.docId)
      if (r.success) { message.success('已重新提交解析'); await fetchDeadList(); fetchQueueStats() }
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
    finally { deadReparsingId.value = '' }
  }
  const deadDeletingId = ref('')
  async function deleteDeadTask (row) {
    deadDeletingId.value = row.taskId
    try {
      const r = await api.deleteParseTask(row.taskId)
      if (r.success) { message.success(r.msg || '已删除任务'); await fetchDeadList(); fetchQueueStats() }
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
    finally { deadDeletingId.value = '' }
  }

  return {
    deadDrawerVisible, deadLoading, deadList, deadReparsingId, deadDeletingId,
    openDeadDrawer, fetchDeadList, reparseFromDead, deleteDeadTask
  }
}

/**
 * @param {object} deps
 * @param {any} deps.api 文档接口集合
 * @param {any} deps.message antd message
 * @param {any} deps.route vue-router 当前路由
 * @param {any} deps.currentKbId 当前库 id computed
 * @param {boolean} deps.isAdmin 是否管理员（命中统计是管理端点）
 */
export function useDocList({ api, message, route, currentKbId, isAdmin }) {
  const list = ref(/** @type {any[]} */ ([]))
  const loading = ref(false)
  const statusFilter = ref('all')
  const docSearch = ref('')
  const expandedDocId = ref('')
  const selectedKeys = ref(/** @type {any[]} */ ([]))
  let pollTimer = null
  let pollTicks = 0

  /** 解析队列计数（后端 c_ai_parse_task 统计，非 table_rows 估算）；按当前库过滤，别的库在跑不在本页显数 */
  const queueStats = ref({ queued: 0, running: 0, dead: 0 })
  const queueText = computed(() => {
    const q = queueStats.value
    const total = Number(q.queued || 0) + Number(q.running || 0)
    return total > 0 ? `队列 ${total} 个解析任务` : ''
  })
  async function fetchQueueStats () {
    try {
      const r = await api.getDocumentQueueStats(currentKbId.value || route.params.kbId)
      const d = r && r.success ? r.data : null
      if (d) {
        queueStats.value = {
          queued: Number(d.queued || 0),
          running: Number(d.running || 0),
          dead: Number(d.dead || 0)
        }
      }
    } catch (e) { /* 队列统计是附加信息，失败不影响列表主流程 */ }
  }

  /** 是否还在等队列：有文档在解析中，或队列里还有没消化的任务。
   *  封顶 tick 数——队列长时间不消化（如闸门卡死）时不再空转刷新。 */
  function shouldPoll () {
    if (list.value.some((d) => d.status === 2)) return true
    if (pollTicks >= 400) return false
    return queueStats.value.queued > 0 || queueStats.value.running > 0
  }

  const dead = createDeadTasks({ api, message, currentKbId, route, fetchQueueStats })

  const summaryText = computed(() => {
    const total = list.value.length
    const chunks = list.value.reduce((n, d) => n + (d.chunkCount || 0), 0)
    const active = list.value.filter((d) => d.status === 0).length
    // 文件区概览（5.4）：源文件总占用，让"存了多少"可见
    const bytes = list.value.reduce((n, d) => n + (d.fileSize || 0), 0)
    return `${total} 个文档 · ${active} 个生效 · ${chunks} 片段 · 占用 ${fmtSize(bytes)}`
  })
  const statusCounts = computed(() => ({
    all: list.value.length,
    ok: list.value.filter((d) => d.status === 0).length,
    parsing: list.value.filter((d) => d.status === 2).length,
    failed: list.value.filter((d) => d.status === 3).length,
    disabled: list.value.filter((d) => d.status === 1).length
  }))
  const statusText = s => ({ 0: '已入库', 1: '已弃用', 2: '解析中', 3: '解析失败' }[Number(s)] || '—')

  function toggleDoc (d) {
    expandedDocId.value = expandedDocId.value === d.id ? '' : d.id
  }
  /** 整行都是展开热区：行内勾选、按钮、下拉各自处理，点击不抢展开 */
  function onRowClick (d, e) {
    if (e.target.closest('button, a, input, label, .ant-checkbox-wrapper, .ant-dropdown-trigger')) return
    toggleDoc(d)
  }
  const toggleSelect = (id, e) => {
    const at = selectedKeys.value.indexOf(id)
    if (e.target.checked) { if (at < 0) selectedKeys.value.push(id) }
    else if (at >= 0) selectedKeys.value.splice(at, 1)
  }

  // ── 文档标签：展示/编辑/筛选（与智能体「检索标签收窄」同一套元数据） ──
  const docTags = d => String(d.tags || '').split(',').map((s) => s.trim()).filter(Boolean)
  const tagFilter = ref('')
  const tagOptions = computed(() => {
    const s = new Set()
    for (const d of list.value) for (const t of docTags(d)) s.add(t)
    return [...s].map((t) => ({ value: t, label: t }))
  })
  const shownList = computed(() => {
    // 按文件名自然排序（10 排在 9 之后）：手册类文档的名前序号即章节次序，
    // 后端按更新时间返回会把 01–16 打散
    let arr = [...list.value].sort((a, b) =>
      String(a.fileName || '').localeCompare(String(b.fileName || ''), 'zh', { numeric: true }))
    if (tagFilter.value) arr = arr.filter((d) => docTags(d).includes(tagFilter.value))
    if (statusFilter.value === 'ok') arr = arr.filter((d) => d.status === 0)
    else if (statusFilter.value === 'parsing') arr = arr.filter((d) => d.status === 2)
    else if (statusFilter.value === 'failed') arr = arr.filter((d) => d.status === 3)
    else if (statusFilter.value === 'disabled') arr = arr.filter((d) => d.status === 1)
    const q = docSearch.value.trim().toLowerCase()
    if (q) {
      arr = arr.filter((d) =>
        String(d.fileName || '').toLowerCase().includes(q) ||
        String(d.description || '').toLowerCase().includes(q) ||
        String(d.tags || '').toLowerCase().includes(q))
    }
    return arr
  })

  /**
   * 拉取当前库文档列表并合并命中列。
   * kbId 必传语义：不传后端返回全部库的文档，会让别的库文档混进当前库列表。
   */
  async function loadDocs (kbId) {
    // 命中统计是管理端点：普通用户不调（命中列显示 0），避免 403 触发全局误报提示
    const statsP = isAdmin ? api.getDocumentStats() : Promise.resolve(null)
    const [r, stats] = await Promise.all([api.listDocuments(kbId), statsP])
    if (!r.success) return null
    const hitMap = (stats && stats.success && stats.data) ? stats.data : {}
    return (r.data || []).map((d) => ({ ...d, hitCount: hitMap[d.id] || 0 }))
  }
  async function fetchList () {
    loading.value = true
    try {
      const docs = await loadDocs(currentKbId.value || route.params.kbId)
      if (docs) {
        list.value = docs
        fetchQueueStats()
        if (shouldPoll()) startPolling()
        else stopPolling()
      }
    } catch (e) { message.error(e.message || '获取列表失败') }
    finally { loading.value = false }
  }
  function startPolling () {
    if (pollTimer) return
    pollTicks = 0
    pollTimer = setInterval(async () => {
      try {
        // 轮询必须带当前库 ID：listDocuments() 不传参=全库，会把别的库文档灌进当前库列表
        const docs = await loadDocs(currentKbId.value || route.params.kbId)
        if (!docs) return
        list.value = docs
        fetchQueueStats()
        if (!shouldPoll()) { stopPolling(); return }
        pollTicks++
      } catch (e) { /* 轮询失败忽略 */ }
    }, 3000)
  }
  function stopPolling () {
    if (pollTimer) { clearInterval(pollTimer); pollTimer = null }
  }

  return {
    list, loading, statusFilter, docSearch, expandedDocId, selectedKeys,
    queueStats, queueText, fetchQueueStats,
    ...dead, shouldPoll,
    summaryText, statusCounts, statusText, toggleDoc, onRowClick, toggleSelect,
    docTags, tagFilter, tagOptions, shownList,
    fetchList, startPolling, stopPolling
  }
}
