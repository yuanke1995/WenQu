// @ts-check
// 定时任务「列表与操作」域（从 ScheduledPanel.vue 抽出）：加载与轮询、筛选排序、总览统计，
// 以及批量启停/删除与撤销、单任务的执行/启停/跳过/删除。
//
// 抽出理由：约 300 行，只关心「这一屏列表怎么来、怎么筛、点了做什么」；
// 与编辑器表单、执行历史抽屉无关。摊在 1600 行 SFC 里时，改一条筛选口径要翻整页。
//
// 内部再拆成两个工厂：createListState（列表/筛选/轮询）+ createActions（写操作），
// 避免单函数超过 150 行。

import { computed, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  listScheduledJobs, getScheduledOverview, deleteScheduledJob, toggleScheduledJob,
  runScheduledJob, batchDeleteScheduledJobs, batchToggleScheduledJobs,
  skipScheduledJobNext, restoreScheduledJob
} from '../../api'
import { reportBatchResult, useBatchSelect } from '../../utils/useBatchSelect'

/** 需关注：连续失败 ≥2 或上次失败（「需关注」筛选与卡片徽标同一判据） */
export const isAttention = r => r.health?.consecutiveFailures >= 2 || r.lastRun?.status === 'failed'

/**
 * 列表状态：数据、筛选、总览、轮询
 * @param {object} deps
 * @param {() => void} deps.onLoaded 每次加载完成后的收尾（抽屉跟着同步）
 */
function createListState({ onLoaded }) {
  const rows = ref([])
  const overview = ref(/** @type {any} */ (null))
  const loading = ref(false)
  const keyword = ref('')
  const statusFilter = ref('all')
  const sortBy = ref('next')
  const nowTick = ref(Date.now())

  const stats = computed(() => {
    if (overview.value) return overview.value
    const list = rows.value
    return {
      total: list.length,
      enabled: list.filter(r => r.enabled).length,
      running: list.filter(r => r.running).length,
      todayRuns: 0,
      todayDue: 0,
      runs7d: list.reduce((n, r) => n + (r.health?.runs7d || 0), 0),
      successRate7d: null,
      attention: list.filter(isAttention).length
    }
  })
  const rateText = computed(() => stats.value.successRate7d == null ? '—' : stats.value.successRate7d + '%')
  const attentionCount = computed(() => rows.value.filter(isAttention).length)

  const filters = computed(() => [
    { key: 'all', label: '全部', count: rows.value.length },
    { key: 'enabled', label: '启用', count: rows.value.filter(r => r.enabled).length },
    { key: 'disabled', label: '停用', count: rows.value.filter(r => !r.enabled).length },
    { key: 'attention', label: '需关注', count: attentionCount.value, warn: true },
    { key: 'running', label: '运行中', count: rows.value.filter(r => r.running).length }
  ])
  const sortLabel = computed(() => ({ next: '按下次运行', last: '按最近执行', created: '按创建时间' }[sortBy.value]))
  const setFilter = k => { statusFilter.value = k }

  const matchesKeyword = r => {
    const k = keyword.value.trim().toLowerCase()
    if (!k) return true
    return [r.name, r.prompt, r.agentName, r.projectName].some(v => String(v || '').toLowerCase().includes(k))
  }
  const filteredRows = computed(() => {
    let list = rows.value.filter(matchesKeyword)
    if (statusFilter.value === 'enabled') list = list.filter(r => r.enabled)
    else if (statusFilter.value === 'disabled') list = list.filter(r => !r.enabled)
    else if (statusFilter.value === 'attention') list = list.filter(isAttention)
    else if (statusFilter.value === 'running') list = list.filter(r => r.running)
    const sorted = [...list]
    sorted.sort((a, b) => {
      if (sortBy.value === 'created') return String(b.createTime || '').localeCompare(String(a.createTime || ''))
      if (sortBy.value === 'last') return String(b.lastRun?.startedAt || '').localeCompare(String(a.lastRun?.startedAt || ''))
      if (a.enabled !== b.enabled) return a.enabled ? -1 : 1
      return String(a.nextRunAt || '9999').localeCompare(String(b.nextRunAt || '9999'))
    })
    return sorted
  })
  const nextRail = computed(() => rows.value
    .filter(r => r.enabled && r.nextRunAt)
    .sort((a, b) => String(a.nextRunAt).localeCompare(String(b.nextRunAt)))
    .slice(0, 3))

  const cardClass = (r, batchMode, selected) => ({
    'is-running': r.running,
    'is-attention': isAttention(r),
    'is-disabled': !r.enabled && !r.running,
    'is-selected': batchMode && selected.includes(r.id)
  })
  const dotClass = r => r.running ? 'run' : (!r.enabled ? 'muted' : (isAttention(r) ? 'bad' : 'ok'))

  // ==================== 轮询与倒计时 ====================
  let pollTimer = null
  const hasRunning = computed(() => rows.value.some(r => r.running))
  const schedulePoll = () => {
    clearTimeout(pollTimer)
    const delay = hasRunning.value ? 10000 : 60000
    pollTimer = setTimeout(async () => {
      if (!document.hidden) await load(true)
      schedulePoll()
    }, delay)
  }
  const onVisibility = () => {
    if (!document.hidden) { load(true); schedulePoll() }
  }
  const stopPoll = () => clearTimeout(pollTimer)

  /** 只重拉列表（不翻 loading）：轮询与启停这类原地动作后整页会闪一次骨架屏 */
  async function load(silent = false) {
    if (!silent) loading.value = true
    try {
      const r = await listScheduledJobs()
      rows.value = ((r && r.data) || []).map(x => ({ ...x, running: !!x.running }))
      try {
        const o = await getScheduledOverview()
        if (o && o.success !== false) overview.value = o.data || null
      } catch (e) { /* 总览失败不挡列表 */ }
    } catch (e) {
      if (!silent) message.error('定时任务加载失败：' + (e.message || '请刷新重试'))
      rows.value = []
    } finally {
      if (!silent) loading.value = false
    }
    if (onLoaded) onLoaded()
  }

  return {
    rows, loading, keyword, statusFilter, sortBy, nowTick,
    stats, rateText, attentionCount, filters, sortLabel, setFilter,
    filteredRows, nextRail, cardClass, dotClass,
    load, schedulePoll, stopPoll, onVisibility
  }
}

/**
 * 写操作：批量启停/删除与撤销、单任务的执行/启停/跳过/删除
 * @param {object} deps
 * @param {any} deps.rows 任务行 ref
 * @param {(silent?: boolean) => Promise<void>} deps.load 重拉列表
 * @param {any} deps.batchMode 批量模式 ref
 * @param {any} deps.selected 勾选 id ref
 * @param {any} deps.busyId 单任务请求中的 id ref
 * @param {any} deps.router vue-router
 */
function createActions({ rows, load, batchMode, selected, busyId, router }) {
  const batchBusy = ref(false)
  const undo = ref(/** @type {any} */ (null))
  let undoTimer = null
  const reportBatch = (r, verb) => reportBatchResult(r, verb, '个任务', { message, Modal })

  const showUndo = ids => {
    if (undoTimer) clearTimeout(undoTimer)
    undo.value = { ids, count: ids.length }
    undoTimer = setTimeout(() => { undo.value = null }, 8000)
  }
  const clearUndoTimer = () => clearTimeout(undoTimer)

  const undoDelete = async () => {
    if (!undo.value) return
    const ids = [...undo.value.ids]
    undo.value = null
    if (undoTimer) clearTimeout(undoTimer)
    try {
      const rs = await Promise.all(ids.map(id => restoreScheduledJob(id)))
      const failed = rs.filter(r => r && r.success === false)
      if (failed.length) message.warning(`已恢复 ${ids.length - failed.length} 个；${failed.length} 个恢复失败`)
      else message.success(`已恢复 ${ids.length} 个任务（停用态）`)
      await load()
    } catch (e) {
      message.error('撤销失败：' + (e.message || ''))
    }
  }

  const doBatchEnabled = async on => {
    if (!selected.value.length) return
    batchBusy.value = true
    try {
      const r = await batchToggleScheduledJobs([...selected.value], on)
      reportBatch(r, on ? '启用' : '停用')
      await load()
    } catch (e) {
      message.error((on ? '批量启用' : '批量停用') + '失败：' + (e.message || ''))
    } finally { batchBusy.value = false }
  }
  const doBatchDelete = () => {
    const names = rows.value.filter(r => selected.value.includes(r.id)).map(r => r.name)
    Modal.confirm({
      title: `删除选中的 ${names.length} 个定时任务？`,
      content: `将删除：${names.slice(0, 5).join('、')}${names.length > 5 ? ' 等' : ''}。任务不再触发，已产生的执行记录与结果会话保留；删除后 8 秒内可撤销。`,
      okText: '删除', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        batchBusy.value = true
        try {
          const r = await batchDeleteScheduledJobs([...selected.value])
          const data = (r && r.data) || {}
          const okIds = data.succeeded || []
          reportBatch(r, '删除')
          selected.value = []
          if (okIds.length) showUndo(okIds)
          batchMode.value = false
          await load()
        } catch (e) {
          message.error('批量删除失败：' + (e.message || ''))
        } finally { batchBusy.value = false }
      }
    })
  }

  // ==================== 单任务操作 ====================
  const doRun = async row => {
    if (!row || busyId.value === row.id) return
    busyId.value = row.id
    try {
      const r = await runScheduledJob(row.id)
      if (r && r.success !== false) {
        message.success('已触发执行，跑完可在执行历史里看结果')
        await load(true)
      } else {
        message.error((r && r.msg) || '触发失败')
      }
    } catch (e) {
      message.error('触发失败：' + (e.message || ''))
    } finally { busyId.value = '' }
  }
  const onToggle = async (row, enabled) => {
    busyId.value = row.id
    try {
      const r = await toggleScheduledJob(row.id, enabled)
      if (r && r.success !== false) {
        message.success(enabled ? '已启用' : '已停用')
        await load(true)
      } else {
        message.error((r && r.msg) || '操作失败')
      }
    } catch (e) {
      message.error('操作失败：' + (e.message || ''))
    } finally { busyId.value = '' }
  }
  const doSkip = async row => {
    busyId.value = row.id
    try {
      const r = await skipScheduledJobNext(row.id)
      if (r && r.success !== false) {
        message.success('已跳过下一次')
        await load()
      } else {
        message.error((r && r.msg) || '跳过失败')
      }
    } catch (e) {
      message.error('跳过失败：' + (e.message || ''))
    } finally { busyId.value = '' }
  }

  /**
   * 单条删除（8 秒内可撤销）。
   * @param {any} row 任务行
   * @param {() => void} [onDeleted] 删除成功后的收尾（抽屉里正看着这条时要关掉）
   */
  const removeOne = (row, onDeleted) => {
    Modal.confirm({
      title: `删除定时任务「${row.name}」？`,
      content: '任务不再触发；已产生的执行记录与结果会话保留。删除后 8 秒内可撤销。',
      okText: '删除', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        try {
          const r = await deleteScheduledJob(row.id)
          if (r && r.success !== false) {
            message.success('已删除')
            showUndo([row.id])
            if (onDeleted) onDeleted()
            await load()
          } else {
            message.error((r && r.msg) || '删除失败')
          }
        } catch (e) { message.error('删除失败：' + (e.message || '')) }
      }
    })
  }

  const openSession = sid => { if (sid) router.push({ path: '/chat', query: { sid } }) }

  return {
    batchBusy, undo, clearUndoTimer, undoDelete,
    doBatchEnabled, doBatchDelete,
    doRun, onToggle, doSkip, removeOne, openSession, showUndo
  }
}

/**
 * @param {object} deps
 * @param {any} deps.router vue-router
 * @param {() => void} deps.onLoaded 每次加载完成后的收尾（抽屉跟着同步）
 */
export function useScheduleList({ router, onLoaded }) {
  const list = createListState({ onLoaded })
  const busyId = ref('')
  // 本页没有「全选」，只做逐条勾选；可勾选集合随列表变化，供退出时收敛无效勾选用
  const { batchMode, selected, toggleSelect, toggleBatchMode } = useBatchSelect(
    computed(() => list.rows.value.map(r => r.id)))
  const actions = createActions({
    rows: list.rows, load: list.load, batchMode, selected, busyId, router
  })
  return { ...list, busyId, batchMode, selected, toggleSelect, toggleBatchMode, ...actions }
}
