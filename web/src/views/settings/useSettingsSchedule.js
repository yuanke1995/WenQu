// @ts-check
// 系统设置页「定时任务运维」域（从 SettingsPage.vue 抽出）：任务快照、间隔就地编辑、
// 暂停/恢复、立即执行、执行日志、共用节拍与内置节拍折叠、运行状态表高度。
//
// 抽出理由：约 300 行，只关心「定时任务现在跑得怎么样、怎么调」；
// 与配置表单、折叠视图、索引运维无关。

import { ref, computed, watch, nextTick, onMounted, onUnmounted, h } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { getScheduleTasks, triggerScheduleTask, getScheduleRuns, clearScheduleRuns, saveConfig } from '../../api'
import { openTaskStream } from '../../api/taskEvents.js'
import { FIELDS, TIPS, readForm, writeForm } from '../../configSchema'
import { fmtInterval } from './settingsFormat'

/**
 * @param {object} deps
 * @param {any} deps.form 配置表单 ref（暂停/改间隔要同步本地值，避免脏计数误报）
 * @param {any} deps.initialPayload 已保存基线 ref
 * @param {any} deps.buildPayload 载荷构造函数
 * @param {any} deps.current 当前面板 key ref
 */
/**
 * 执行日志（从 useSettingsSchedule 再拆）：分页查询、清空、保留天数回显。
 * @param {object} deps
 * @param {any} deps.form 配置表单 ref（保留天数从这里读）
 */
function createRunLogs({ form }) {
  const runLogRows = ref([])
  const runLogTotal = ref(0)
  const runLogPage = ref(1)
  const runLogSize = 20
  const runLogLoading = ref(false)
  const runLogFilter = ref(/** @type {any} */ ({ taskName: null, success: null }))


  const loadRunLogs = async (resetPage = false) => {
    if (resetPage) runLogPage.value = 1
    runLogLoading.value = true
    try {
      const r = await getScheduleRuns({
        taskName: runLogFilter.value.taskName, success: runLogFilter.value.success,
        page: runLogPage.value, size: runLogSize
      })
      if (r.success && r.data) {
        runLogRows.value = r.data.rows || []
        runLogTotal.value = r.data.total || 0
      } else message.error(r.msg || '执行日志加载失败')
    } catch (e) { message.error(e.message || '执行日志加载失败') }
    finally { runLogLoading.value = false }
  }
  const onRunLogPage = p => { runLogPage.value = p; loadRunLogs(false) }

  /** 清空全部执行日志：确认后立即删除（不等保留期清理任务） */
  const confirmClearRunLogs = () => {
    Modal.confirm({
      title: '清空全部执行日志？',
      content: '物理删除 c_ai_schedule_run 全部行，立即生效且不可恢复；保留期内的日志也会一并删除。',
      okText: '清空', cancelText: '取消',
      onOk: async () => {
        try {
          const r = await clearScheduleRuns()
          if (r.success) {
            message.success(`已清空 ${r.data ?? 0} 条执行日志`)
            loadRunLogs(true)
          } else message.error(r.msg || '清空失败')
        } catch (e) { message.error(e.message || '清空失败') }
      }
    })
  }

  /** 执行日志的保留天数（临时件档 cleanup.tempFileRetentionDays，随配置加载回显） */
  const runLogRetentionDays = computed(() => {
    const v = readForm(form.value, 'cleanup.tempFileRetentionDays')
    return v == null || v === '' ? 7 : v
  })


  return {
    runLogRows, runLogTotal, runLogPage, runLogSize, runLogLoading, runLogFilter,
    loadRunLogs, onRunLogPage, confirmClearRunLogs, runLogRetentionDays
  }
}

/** 手动触发一次：异步执行，订阅任务状态流在完成时刷新状态与日志 */
function createTrigger({ loadSchedule, loadRunLogs }) {
  /** @type {{ close: () => void } | null} */
  let triggerStream = null
  const stopTriggerStream = () => { if (triggerStream) { triggerStream.close(); triggerStream = null } }
  const doTrigger = async record => {
    stopTriggerStream()
    try {
      const stream = openTaskStream('/schedule/stream', {
        onEvent: ev => {
          if (ev.type === 'ready') {
            loadSchedule()
          } else if (ev.type === 'schedule' && ev.payload?.name === record.name) {
            loadSchedule()
            loadRunLogs(false)
            stopTriggerStream()
          }
        }
      })
      triggerStream = stream
      await stream.ready
      if (!triggerStream) return
      const r = await triggerScheduleTask(record.name)
      if (r.success && r.data?.accepted) {
        message.success(`「${record.name}」已提交执行`)
        loadSchedule()
      } else {
        stopTriggerStream()
        message.warning(r.data?.reason || r.msg || '触发被拒绝（上一轮可能还在执行）')
      }
    } catch (e) { stopTriggerStream(); message.error(e.message || '触发失败') }
  }
  return { doTrigger, stopTriggerStream }
}

export function useSettingsSchedule({ contentEl, form, initialPayload, buildPayload, current }) {
  const maintTab = ref('config')
  const scheduleTasks = ref([])
  const schedLoading = ref(false)
  const schedToggling = ref('')
  /** 正在保存间隔的任务配置键（表格内联编辑的 loading 态） */
  const schedSavingKey = ref('')

  /**
   * 共用同一个间隔键的任务：只保留成员 >1 的项。清理/回收类任务共用一个 cleanup.intervalMs，
   * 改一个键会同时改掉全部——必须让界面说清「这一行管的不止这一行」。
   */
  const sharedCadence = computed(() => {
    const by = {}
    for (const t of scheduleTasks.value) {
      if (!t.configKey) continue
      ;(by[t.configKey] ||= []).push(t.name)
    }
    return Object.fromEntries(Object.entries(by).filter(([, names]) => names.length > 1))
  })

  /** 该间隔键被几个任务共用时的一句话说明（不共用回空） */
  const cadenceShareNote = key => {
    const names = sharedCadence.value[key || '']
    if (!names) return ''
    return `这个间隔被 ${names.length} 个任务共用（${names.join('、')}）：改它、或把它写 0 暂停，这些任务一起变。`
  }

  /** 内置节拍任务（无间隔配置键）：间隔是代码常量、不可暂停，默认折叠成一行开关 */
  const showBuiltin = ref(false)
  const builtinTasks = computed(() => scheduleTasks.value.filter(t => !t.configKey))
  const builtinFailedCount = computed(() => builtinTasks.value.filter(t => t.lastSuccess === false).length)
  const visibleScheduleTasks = computed(() => (
    showBuiltin.value ? scheduleTasks.value : scheduleTasks.value.filter(t => !!t.configKey)
  ))

  /**
   * 运行状态表格体的最大高度：按容器真实高度算，不按 window.innerHeight 算——
   * `.set-content` 是 flex:1 但没有固定高度，它随内容长高，窗口估算对不上。
   */
  const isFillPanel = computed(() => current.value === 'maintenance' && maintTab.value === 'status')
  const TABLE_CHROME_H = 268
  const tableScrollY = ref(520)
  const computeTableScrollY = () => {
    const el = contentEl && contentEl.value
    const avail = el ? el.clientHeight : window.innerHeight - 51
    tableScrollY.value = Math.max(320, avail - TABLE_CHROME_H)
  }
  onMounted(() => {
    computeTableScrollY()
    window.addEventListener('resize', computeTableScrollY)
  })
  onUnmounted(() => { window.removeEventListener('resize', computeTableScrollY); stopTriggerStream() })
  watch(() => current.value, v => { if (v === 'maintenance') nextTick(computeTableScrollY) })
  watch(maintTab, v => { if (v === 'status') nextTick(computeTableScrollY) })

  const loadSchedule = async () => {
    schedLoading.value = true
    try {
      const r = await getScheduleTasks()
      if (r.success && r.data) scheduleTasks.value = r.data
      else message.error(r.msg || '定时任务状态加载失败')
    } catch (e) { message.error(e.message || '定时任务状态加载失败') }
    finally { schedLoading.value = false }
  }

  const logs = createRunLogs({ form })
  const {
    runLogRows, runLogTotal, runLogPage, runLogSize, runLogLoading, runLogFilter,
    loadRunLogs, onRunLogPage, confirmClearRunLogs, runLogRetentionDays
  } = logs

  /* ==================== 任务行内编辑 ==================== */
  /** 配置键 → schema 字段定义（按 backendKey 索引，全局唯一） */
  const fieldByKey = key => FIELDS.find(f => f.backendKey === key)

  /** 该任务在运行状态行内展示的「专属参数」 */
  const taskParamsOf = record => (record.relatedKeys || [])
    .map(fieldByKey)
    .filter(Boolean)

  /** 专属参数的悬浮说明：schema 的 tips 长说明 + note 短备注，口径与「参数配置」页签一致 */
  const paramTip = field => {
    const t = (field.tips ? TIPS[field.tips] : '') || ''
    return [t, field.note || ''].filter(Boolean).join('\n') || field.path
  }

  /** 展开行状态按任务名记（不用索引：刷新后行序可能变）；切面板时清空 */
  const expandedTasks = ref([])
  const onExpandChange = keys => { expandedTasks.value = keys.slice() }
  watch(() => current.value, () => { expandedTasks.value = [] })

  /**
   * 间隔就地保存：与「暂停/恢复」同一条链路——写间隔配置键本身。
   * 保存后同步本地表单与基线，否则顶部「N 项已修改未保存」会把这次已生效的改动算成脏项。
   */
  const saveInterval = async (record, ms) => {
    const field = fieldByKey(record.configKey)
    if (!field) { message.error('配置定义中找不到 ' + record.configKey); return }
    schedSavingKey.value = record.configKey
    try {
      const r = await saveConfig({ [field.group]: { [field.submitKey || field.key]: String(ms) } })
      if (r.success) {
        const others = (sharedCadence.value[record.configKey] || []).length
        message.success(`「${record.name}」间隔已改为 ${fmtInterval(ms)}`
          + (others > 1 ? `（同键的 ${others} 个任务一起改）` : ''))
        writeForm(form.value, field.path || (field.group + '.' + field.key), ms)
        initialPayload.value = buildPayload()
        loadSchedule()
      } else message.error(r.msg || '间隔保存失败')
    } catch (e) { message.error(e.message || '间隔保存失败') }
    finally { schedSavingKey.value = '' }
  }

  /** 暂停/恢复：写间隔配置 0 / 默认值；同步本地表单与基线，避免顶部脏计数误报 */
  const toggleTaskPause = record => {
    const field = FIELDS.find(f => f.backendKey === record.configKey)
    if (!field) { message.error('配置定义中找不到 ' + record.configKey); return }
    const pausing = !record.paused
    const defVal = Number(field.def ?? 0)
    // 暂停代价说明（后端随快照下发）：停掉自愈类任务会留下不易察觉的副作用
    const risk = pausing && record.pauseRisk
    // 共用节拍：停这一个会连带停同键的其它任务，比 pauseRisk 更容易踩到，单独说一句
    const shared = pausing ? cadenceShareNote(record.configKey) : ''
    Modal.confirm({
      title: pausing ? `暂停「${record.name}」？` : `恢复「${record.name}」？`,
      content: h('div', [
        h('div', pausing
          ? '把间隔配置写为 0，下一个调度节拍（约 10s）生效；期间任务不再自动触发，仍可手动执行。'
          : `把间隔配置恢复为默认值（${defVal}ms），下一个调度节拍生效。`),
        shared ? h('div', { style: 'margin-top:8px;color:var(--app-warn-text)' }, '⚠ ' + shared) : null,
        risk ? h('div', { style: 'margin-top:8px;color:var(--app-warn-text)' }, '⚠ ' + risk) : null
      ]),
      okText: pausing ? '暂停' : '恢复', cancelText: '取消',
      okButtonProps: risk || shared ? { danger: true } : null,
      onOk: async () => {
        schedToggling.value = record.name
        try {
          const target = pausing ? 0 : defVal
          const r = await saveConfig({ [field.group]: { [field.submitKey || field.key]: String(target) } })
          if (r.success) {
            message.success(pausing ? `「${record.name}」已暂停` : `「${record.name}」已恢复`)
            writeForm(form.value, field.path || (field.group + '.' + field.key), target)
            initialPayload.value = buildPayload()
            loadSchedule()
          } else message.error(r.msg || '操作失败')
        } catch (e) { message.error(e.message || '操作失败') }
        finally { schedToggling.value = '' }
      }
    })
  }

  const { doTrigger, stopTriggerStream } = createTrigger({ loadSchedule, loadRunLogs })

  // 快照是「运行状态」表格与「参数配置」分组标题（影响哪个任务）共同的数据源，
  // 且参数配置是默认页签 ⇒ 进面板就要拉
  watch(maintTab, v => {
    if ((v === 'status' || v === 'config') && !scheduleTasks.value.length) loadSchedule()
    if (v === 'logs') loadRunLogs(true)
  })
  // 首次进入「定时任务」面板：maintTab 默认就是 config，watch(maintTab) 不会触发
  watch(() => current.value, v => {
    if (v !== 'maintenance') return
    if (!scheduleTasks.value.length) loadSchedule()
  })

  return {
    maintTab, scheduleTasks, schedLoading, schedToggling, schedSavingKey,
    sharedCadence, cadenceShareNote, showBuiltin, builtinTasks, builtinFailedCount, visibleScheduleTasks,
    isFillPanel, tableScrollY, loadSchedule,
    runLogRows, runLogTotal, runLogPage, runLogSize, runLogLoading, runLogFilter,
    loadRunLogs, onRunLogPage, confirmClearRunLogs, runLogRetentionDays,
    fieldByKey, taskParamsOf, paramTip, expandedTasks, onExpandChange, saveInterval, toggleTaskPause, doTrigger
  }
}
