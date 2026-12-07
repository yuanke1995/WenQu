// @ts-check
// 定时任务「执行历史抽屉」域（从 ScheduledPanel.vue 抽出）：执行记录、分组、筛选、
// 展开收起、失败原因与建议、平均耗时。
//
// 抽出理由：约 120 行，只关心「这条任务的历次执行长什么样」；
// 与列表筛选、编辑器表单无关。

import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import { listScheduledRuns } from '../../api'
import { dayLabel, parseTs } from './scheduleFormat'

/**
 * @param {object} deps
 * @param {any} deps.rows 任务行 ref（抽屉里的任务行要跟着列表刷新同步）
 * @param {(sid: string) => void} deps.openSession 跳到结果会话
 */
export function useScheduleRuns({ rows, openSession }) {
  const showRuns = ref(false)
  const runsJob = ref(/** @type {any} */ (null))
  const runs = ref([])
  const runsLoading = ref(false)
  const runsFilter = ref('all')
  const drawerTab = ref('runs')
  const expandedRuns = ref([])

  const failedCount = computed(() => runs.value.filter(x => x.status === 'failed').length)
  const manualCount = computed(() => runs.value.filter(x => x.trigger === 'manual').length)
  const filteredRuns = computed(() => {
    if (runsFilter.value === 'failed') return runs.value.filter(x => x.status === 'failed')
    if (runsFilter.value === 'manual') return runs.value.filter(x => x.trigger === 'manual')
    return runs.value
  })
  const runGroups = computed(() => {
    const out = []
    const byKey = new Map()
    for (const x of filteredRuns.value) {
      const d = parseTs(x.startedAt) || new Date()
      const key = d.toDateString()
      if (!byKey.has(key)) {
        const g = { key, label: dayLabel(d), items: [] }
        byKey.set(key, g)
        out.push(g)
      }
      byKey.get(key).items.push(x)
    }
    return out
  })
  const avgOf = () => {
    const done = runs.value.filter(x => x.durationMs != null && x.status !== 'running' && x.status !== 'skipped')
    if (!done.length) return null
    return done.reduce((n, x) => n + Number(x.durationMs || 0), 0) / done.length
  }
  const avgDurationText = computed(() => {
    const avg = avgOf()
    if (avg == null) return '—'
    return avg >= 60000 ? (avg / 60000).toFixed(1) : String(Math.round(avg / 1000))
  })
  const avgDurationUnit = computed(() => {
    const avg = avgOf()
    if (avg == null) return ''
    return avg >= 60000 ? '分' : '秒'
  })

  const loadRuns = async (row, silent = false) => {
    if (!row) return
    if (!silent) runsLoading.value = true
    try {
      const r = await listScheduledRuns(row.id, 100)
      runs.value = (r && r.data) || []
      if (!expandedRuns.value.length) {
        const firstFailed = runs.value.find(x => x.status === 'failed')
        if (firstFailed) expandedRuns.value = [firstFailed.id]
      }
    } catch (e) {
      if (!silent) message.error('执行历史加载失败：' + (e.message || ''))
      runs.value = []
    } finally {
      if (!silent) runsLoading.value = false
    }
  }
  const openRuns = async row => {
    runsJob.value = row
    runs.value = []
    expandedRuns.value = []
    runsFilter.value = 'all'
    drawerTab.value = 'runs'
    showRuns.value = true
    await loadRuns(row)
  }
  const toggleRun = id => {
    expandedRuns.value = expandedRuns.value.includes(id)
      ? expandedRuns.value.filter(x => x !== id)
      : [...expandedRuns.value, id]
  }

  /** 列表刷新后：抽屉里的任务行同步成最新（执行中要能看到进度），并重拉记录 */
  const syncWithList = () => {
    if (!showRuns.value || !runsJob.value) return
    const fresh = rows.value.find(x => x.id === runsJob.value.id)
    if (fresh) runsJob.value = fresh
    if (drawerTab.value === 'runs') loadRuns(runsJob.value, true)
  }

  /** 单条删除时若正看着这条，关掉抽屉 */
  const closeIfWatching = id => {
    if (showRuns.value && runsJob.value?.id === id) showRuns.value = false
  }

  return {
    showRuns, runsJob, runs, runsLoading, runsFilter, drawerTab, expandedRuns,
    failedCount, manualCount, filteredRuns, runGroups,
    avgDurationText, avgDurationUnit,
    openRuns, loadRuns, toggleRun, syncWithList, closeIfWatching, openSession
  }
}
