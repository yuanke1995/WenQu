// @ts-check
// 定时任务「编辑器」域（从 ScheduledPanel.vue 抽出）：新建/编辑表单、模板与种子、
// 周期构建与预览、校验与保存。
//
// 抽出理由：约 340 行，只关心「这张表单怎么填、怎么算 cron、怎么存」；
// 与列表筛选、批量操作、执行历史无关。

import { computed, reactive, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import {
  createScheduledJob, updateScheduledJob, previewScheduledCron,
  listAvailableAgents, listProjects
} from '../../api'
import { localExecutorId } from '../../utils/localExecutor'
import { FileTextOutlined, ThunderboltOutlined, BarChartOutlined, PlusCircleOutlined } from '@ant-design/icons-vue'
import {
  FALLBACK_ZONES, applyCronToForm, cronOf, humanCron, humanWeekdays, isCronValid,
  zoneLabel
} from './scheduleFormat'

export const SCHEDULE_TYPES = [
  { key: 'daily', label: '每天' }, { key: 'weekly', label: '每周' }, { key: 'monthly', label: '每月' },
  { key: 'interval', label: '间隔' }, { key: 'advanced', label: '高级' }
]
export const NOTIFY_OPTIONS = [
  { value: 'all', label: '完成和失败都通知' },
  { value: 'failure', label: '仅失败时通知' },
  { value: 'none', label: '不通知' }
]

/** 模板：列表空态与新建弹窗共用（blank 项 = 从零开始） */
export const TEMPLATES = [
  { key: 'digest', label: '知识库早报', desc: '工作日汇总新增文档', icon: ThunderboltOutlined,
    seed: { name: '知识库早报', scheduleType: 'weekly', weekdays: [1, 2, 3, 4, 5], time: '09:00', prompt: '汇总知识库里最近 24 小时新增文档的要点，按主题列成清单，并标注来源文档。' } },
  { key: 'weekly', label: '周报汇总', desc: '每周五生成周报草稿', icon: FileTextOutlined,
    seed: { name: '周报汇总', scheduleType: 'weekly', weekdays: [5], time: '18:00', prompt: '汇总本周各工作区的产出与未完成事项，生成周报草稿并列出下周建议。' } },
  { key: 'data', label: '数据核对', desc: '每天核对订单与库存', icon: BarChartOutlined,
    seed: { name: '数据核对', scheduleType: 'daily', time: '08:00', prompt: '核对昨日订单与库存快照，差异超过 0.5% 的 SKU 列出来并说明原因。' } },
  { key: 'blank', label: '空白', desc: '从零开始', icon: PlusCircleOutlined, blank: true }
]

/** 工作区归属：绑在哪个执行器上决定任务跑在哪里，同名时靠这个后缀区分 */
const projectKindOf = p => {
  if (!p.isLocal || !p.executorId) return '云端'
  return p.executorId === localExecutorId() ? '本机' : '另一台电脑'
}

const blank = () => ({
  name: '', prompt: '', agentId: null, workspaceId: null, timezone: 'Asia/Shanghai',
  modelRef: '', deepThink: false, enabled: true,
  notifyOn: 'all', maxRetries: 0, retryIntervalSec: 60, timeoutSec: null, endAt: null,
  scheduleType: 'weekly', time: '09:00', weekdays: [1, 2, 3, 4, 5],
  monthDay: 1, intervalUnit: 'hour', intervalValue: 1, advancedCron: ''
})

/**
 * 打开 / 回填：新建（含模板与种子）、编辑、复制、重置。
 * 单独成厂是因为「怎么把一条任务铺进表单」有七八个字段口径，与「表单长什么样」分开更好改。
 */
function createOpeners(deps) {
  const { form, errors, showEdit, editing, showSettings, templateKey, previewTimes, previewError,
    refreshPreview, loadAgents, loadProjects, showRuns } = deps

  const resetForm = () => {
    Object.assign(form, blank())
    templateKey.value = ''
    showSettings.value = false
    Object.keys(errors).forEach(k => { errors[k] = '' })
    previewTimes.value = []
    previewError.value = ''
  }
  const applyTemplate = t => {
    templateKey.value = t.key
    if (t.blank) { resetForm(); templateKey.value = 'blank'; return }
    resetForm()
    templateKey.value = t.key
    Object.assign(form, t.seed)
    refreshPreview()
  }
  const applySeed = seed => {
    if (!seed) return
    resetForm()
    const copyKeys = ['name', 'prompt', 'agentId', 'workspaceId', 'modelRef', 'timezone', 'notifyOn',
      'maxRetries', 'retryIntervalSec', 'timeoutSec', 'deepThink', 'scheduleType', 'weekdays', 'time']
    for (const k of copyKeys) {
      if (seed[k] != null) form[k] = k === 'prompt' ? String(seed.prompt).slice(0, 2000) : seed[k]
    }
    if (seed.cron) applyCronToForm(form, seed.cron)
    refreshPreview()
  }
  const openCreate = seed => {
    editing.value = null
    resetForm()
    if (seed && seed.seed) applyTemplate(seed)
    else if (seed) applySeed(seed)
    showEdit.value = true
    loadAgents()
    loadProjects()
    refreshPreview()
  }
  /** 复制任务 = 以该任务为种子开一张新建表单（执行记录与结果会话不随副本走） */
  const cloneSeed = row => ({
    name: (row.name || '未命名') + ' 副本',
    prompt: row.prompt,
    agentId: row.agentId || '',
    workspaceId: row.workspaceId || '',
    modelRef: row.modelRef || '',
    timezone: row.timezone,
    notifyOn: row.notifyOn,
    maxRetries: row.maxRetries,
    retryIntervalSec: row.retryIntervalSec,
    timeoutSec: row.timeoutSec,
    deepThink: row.deepThink,
    cron: row.cron
  })
  const openEdit = row => {
    if (showRuns.value) showRuns.value = false
    editing.value = row
    resetForm()
    Object.assign(form, {
      name: row.name || '', prompt: row.prompt || '', agentId: row.agentId || null,
      workspaceId: row.workspaceId || null, timezone: row.timezone || 'Asia/Shanghai',
      modelRef: row.modelRef || '', deepThink: !!row.deepThink, enabled: !!row.enabled,
      notifyOn: row.notifyOn || 'all', maxRetries: row.maxRetries ?? 0,
      retryIntervalSec: row.retryIntervalSec ?? 60, timeoutSec: row.timeoutSec ?? null,
      endAt: row.endAt ? String(row.endAt) : null
    })
    applyCronToForm(form, row.cron)
    showEdit.value = true
    loadAgents()
    loadProjects()
    refreshPreview()
  }

  return { resetForm, applyTemplate, applySeed, openCreate, cloneSeed, openEdit }
}

/**
 * @param {object} deps
 * @param {() => Promise<void>} deps.reload 保存后重拉列表
 * @param {any} deps.showRuns 执行历史抽屉的 open ref（打开编辑器时先关掉抽屉）
 */
export function useScheduleEditor({ reload, showRuns }) {
  const showEdit = ref(false)
  const editing = ref(/** @type {any} */ (null))
  const saving = ref(false)
  const showSettings = ref(false)
  const templateKey = ref('')
  const agentOptions = ref([])
  const projectOptions = ref([])
  const previewTimes = ref([])
  const previewLoading = ref(false)
  const previewError = ref('')
  const errors = reactive({ name: '', prompt: '', cron: '', endAt: '' })
  const form = reactive(blank())

  const zoneOptions = computed(() => {
    let zones = FALLBACK_ZONES
    try {
      if (typeof Intl !== 'undefined' && Intl.supportedValuesOf) zones = Intl.supportedValuesOf('timeZone')
    } catch (e) { /* 老浏览器用兜底 */ }
    return zones.map(z => ({ value: z, label: zoneLabel(z) }))
  })
  const agentName = computed(() => agentOptions.value.find(o => o.value === form.agentId)?.label || '')
  const projectName = computed(() => projectOptions.value.find(o => o.value === form.workspaceId)?.label || '')

  const cronValue = computed(() => cronOf(form))
  const cronValid = computed(() => isCronValid(cronValue.value))
  const humanSummary = computed(() => {
    const t = form.time || '09:00'
    const zone = zoneLabel(form.timezone)
    if (form.scheduleType === 'daily') return `每天 ${t} 运行 · ${zone}`
    if (form.scheduleType === 'weekly') return `${humanWeekdays(form.weekdays)} ${t} 运行 · ${zone}`
    if (form.scheduleType === 'monthly') return `每月 ${form.monthDay} 日 ${t} 运行 · ${zone}`
    if (form.scheduleType === 'interval') return `每 ${form.intervalValue} ${form.intervalUnit === 'minute' ? '分钟' : '小时'}运行 · ${zone}`
    return `按自定义规则 ${form.advancedCron || '—'} 运行 · ${zone}`
  })

  const toggleWeekday = d => {
    form.weekdays = form.weekdays.includes(d)
      ? form.weekdays.filter(x => x !== d)
      : [...form.weekdays, d]
  }
  /** 切到「高级」时把当前可视化规则带进 cron 输入框，避免用户面对一个空框重写一遍 */
  const setScheduleType = key => {
    if (key === 'advanced' && form.scheduleType !== 'advanced') {
      form.advancedCron = cronValue.value
    }
    form.scheduleType = key
  }

  // ==================== 周期预览（防抖 + 序号防串） ====================
  let previewSeq = 0
  let previewTimer = null
  const refreshPreview = () => {
    clearTimeout(previewTimer)
    previewTimer = setTimeout(async () => {
      const cron = cronValue.value
      previewError.value = ''
      if (!cronValid.value) { previewTimes.value = []; return }
      const seq = ++previewSeq
      previewLoading.value = true
      try {
        const r = await previewScheduledCron(cron, form.timezone, 3)
        if (seq !== previewSeq) return
        if (r && r.success !== false) previewTimes.value = r.data || []
        else { previewTimes.value = []; previewError.value = (r && r.msg) || '规则不合法' }
      } catch (e) {
        if (seq === previewSeq) { previewTimes.value = []; previewError.value = e.message || '周期预览失败' }
      } finally {
        if (seq === previewSeq) previewLoading.value = false
      }
    }, 350)
  }
  watch(() => [cronValue.value, form.timezone], refreshPreview)
  const stopPreview = () => clearTimeout(previewTimer)

  // ==================== 选项 ====================
  const loadAgents = async () => {
    try {
      const r = await listAvailableAgents()
      agentOptions.value = ((r && r.data) || [])
        .map(a => ({ value: a.id || a.agentId, label: a.name || a.id || a.agentId }))
        .filter(o => o.value)
    } catch (e) { agentOptions.value = [] }
  }
  const loadProjects = async () => {
    try {
      const r = await listProjects()
      // conversation 工作区（快速对话）不是可选的工作区：接口会带上它（name 为空，退化成裸 id），别处选择器都过滤了
      const list = ((r && r.data) || []).filter(p => p && p.status !== 'archived' && !p.isConversation)
      projectOptions.value = list.map(p => {
        const name = p.name || p.displayName || p.id
        return { value: p.id, label: `${name}（${projectKindOf(p)}）` }
      })
    } catch (e) { projectOptions.value = [] }
  }

  const openers = createOpeners({
    form, errors, showEdit, editing, showSettings, templateKey, previewTimes, previewError,
    refreshPreview, loadAgents, loadProjects, showRuns
  })

  // ==================== 校验与保存 ====================
  const validate = () => {
    Object.keys(errors).forEach(k => { errors[k] = '' })
    if (!form.name.trim()) errors.name = '请填写任务名称'
    if (!form.prompt.trim()) errors.prompt = '请填写执行指令'
    if (!cronValid.value) errors.cron = '执行周期需为 5 段（分 时 日 月 周）'
    if (form.scheduleType === 'weekly' && !form.weekdays.length) errors.cron = '至少选择一个星期'
    if (form.endAt) {
      const t = new Date(String(form.endAt).replace(' ', 'T')).getTime()
      if (Number.isFinite(t) && t <= Date.now()) errors.endAt = '到期时间必须晚于当前时间'
    }
    return !Object.values(errors).some(Boolean)
  }
  const save = async forceEnabled => {
    if (saving.value) return
    if (!validate()) return
    saving.value = true
    const enabled = forceEnabled === true ? true : form.enabled
    try {
      const body = {
        name: form.name.trim(), prompt: form.prompt.trim(),
        agentId: form.agentId || '', workspaceId: form.workspaceId || '',
        cron: cronValue.value.trim(), timezone: form.timezone,
        modelRef: form.modelRef || '', deepThink: !!form.deepThink, enabled,
        notifyOn: form.notifyOn, maxRetries: Number(form.maxRetries) || 0,
        retryIntervalSec: Number(form.retryIntervalSec) || 60,
        timeoutSec: form.timeoutSec ? Number(form.timeoutSec) : null,
        endAt: form.endAt || null
      }
      const r = editing.value
        ? await updateScheduledJob(editing.value.id, body)
        : await createScheduledJob(body)
      if (r && r.success !== false) {
        message.success(editing.value ? '已保存' : '已创建')
        showEdit.value = false
        await reload()
      } else {
        message.error((r && r.msg) || '保存失败')
      }
    } catch (e) {
      message.error('保存失败：' + (e.message || ''))
    } finally { saving.value = false }
  }

  return {
    showEdit, editing, saving, showSettings, templateKey, agentOptions, projectOptions,
    previewTimes, previewLoading, previewError, errors, form,
    zoneOptions, agentName, projectName, cronValue, cronValid, humanSummary, humanCron,
    toggleWeekday, setScheduleType, refreshPreview, stopPreview,
    save, ...openers
  }
}
