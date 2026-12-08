// @ts-check
// 「单行模型配置表单」域（从 ProvidersPage.vue 抽出）：编辑弹窗的暂存副本、能力门控、
// 思考档位与参数方言映射、确定时写回待保存列表。
//
// 抽出理由：这是页面里最密的一块（约 240 行）：一份编辑副本 + 三组派生（类型门控/方言/预算）
// + 一张档位映射表。它只依赖「待保存列表」与方言目录接口，与供应商卡片、引用清单无关。

import { ref, computed, watch } from 'vue'
import { visionApplies } from './providerTypes'

/** 思考参数映射（方言点名 + 档位值覆盖）：后端方言目录 + 自动判定 + 档位覆盖读写 */
function createDialectState({ api }) {
  /** 后端方言目录：下拉、内置 effort/budget 占位值都从这里取——收敛表是各家文档调研来的，会随版本修正，前端抄一份就对不上账 */
  const dialectCatalog = ref(/** @type {any[]} */ ([]))
  const loadDialectCatalog = async () => {
    try {
      const r = await api.listReasoningDialects()
      dialectCatalog.value = (r && r.data) || []
    } catch (e) {
      dialectCatalog.value = []
    }
  }
  /** 不点名时后端按模型名判定的结果（编辑中改模型名即重算） */
  const autoDialect = ref('')
  /** 后端给的登记建议（窗口/输出/档位/能力）：只用于表单预填，运行时以登记值为准 */
  const autoProfile = ref(/** @type {any} */ ({}))
  let dialectGuessSeq = 0
  const refreshAutoDialect = async modelId => {
    const seq = ++dialectGuessSeq
    autoDialect.value = ''
    autoProfile.value = {}
    if (!modelId) return null
    try {
      const r = await api.guessReasoningDialect(modelId)
      if (seq !== dialectGuessSeq) return null
      const data = (r && r.data) || {}
      autoDialect.value = data.value || ''
      autoProfile.value = data
      return data
    } catch (e) {
      // 取不到就退回「未判定」显示，不打断编辑
      return null
    }
  }
  return { dialectCatalog, loadDialectCatalog, autoDialect, autoProfile, refreshAutoDialect }
}

/** 能力三态选项（图片输入/工具调用共用）：auto=按类型与模型名自动判定 */
export const triOptions = [
  { label: '自动', value: 'auto' },
  { label: '支持', value: '1' },
  { label: '不支持', value: '0' }
]
/** 思考强度档位（由弱到强，与后端 REASONING_LEVEL_LIST 同序） */
export const reasoningLevelOptions = [
  { label: '低', value: 'low' },
  { label: '中', value: 'medium' },
  { label: '高', value: 'high' },
  { label: '超高', value: 'xhigh' },
  { label: '极致', value: 'max' }
]
/** 思考能力选项（auto=按模型名判定）；仅对聊天模型有意义，其他类型存了也不生效 */
export const thinkingOptions = [
  { label: '自动', value: 'auto' },
  { label: '不支持', value: 'none' },
  { label: '可开关', value: 'switchable' },
  { label: '恒思考', value: 'always' }
]

/** 与后端 ModelRegistryService.CONTEXT_SAFETY_FACTOR 同一个系数，改那边要改这里 */
const CONTEXT_SAFETY_FACTOR = 0.7

/** 映射对象的读取形状（v-model 直接落在 editForm.reasoningParams 上，这里只出快照） */
export const paramsShape = p => {
  const src = p && typeof p === 'object' ? p : {}
  return { dialect: src.dialect || '', effort: { ...(src.effort || {}) }, budget: { ...(src.budget || {}) } }
}

/** 保存与改动快照共用一份口径：只留已勾选档位的覆盖，全空=null（=完全跟随内置表） */
export const paramsPayload = m => {
  const p = paramsShape(m.reasoningParams)
  const keep = Array.isArray(m.reasoningLevels) ? m.reasoningLevels : []
  const effort = {}
  const budget = {}
  for (const lv of keep) {
    const e = String(p.effort[lv] == null ? '' : p.effort[lv]).trim()
    if (e) effort[lv] = e
    const b = Number(p.budget[lv])
    if (b > 0) budget[lv] = b
  }
  const out = {}
  if (p.dialect) out.dialect = p.dialect
  if (Object.keys(effort).length) out.effort = effort
  if (Object.keys(budget).length) out.budget = budget
  return Object.keys(out).length ? out : null
}

export const blankEditForm = () => ({
  modelId: '', displayName: '', modelType: 'chat',
  visionCapable: 'auto', toolCapable: 'auto', thinking: 'auto',
  defaultReasoningLevel: undefined, contextWindow: null, maxOutput: null,
  inputPrice: null, outputPrice: null,
  reasoningParams: { dialect: '', effort: {}, budget: {} }
})

/** 校验三项：重名 / 对话类缺窗口 / 输出超窗口预算。通过返回 true，不通过已弹提示。 */
function validateModelEdit({ f, models, modelId, isNew, sourceKey, budgetConflict, message }) {
  const dup = models.find((m) => m.modelId === modelId && m.rowKey !== (isNew ? '' : sourceKey))
  if (dup) { message.warning(`模型 ${modelId} 已在本供应商登记`); return false }
  // 窗口无全局兜底：对话类模型必须声明窗口（后端保存同样强制），能力型类型才可留空
  if (['chat', 'vision', 'omni'].includes(f.modelType) && f.contextWindow == null) {
    message.warning('对话类模型必须声明上下文窗口'); return false
  }
  if (budgetConflict) {
    message.warning(`最大输出必须小于窗口预算 ${budgetConflict.toLocaleString('en-US')} token（窗口 × 0.7）`); return false
  }
  return true
}

/** 单行模型配置的校验与归一（新增插一行「待保存」；编辑写回原行）。校验不过返回 null。 */
function normalizeModelEdit({ f, models, isNew, sourceKey, levels, budgetConflict, message }) {
  if (!f) return null
  const modelId = (f.modelId || '').trim()
  if (!modelId) { message.warning('请填写模型 ID'); return null }
  if (!validateModelEdit({ f, models, modelId, isNew, sourceKey, budgetConflict, message })) return null
  return normalizeRow(f, modelId, levels)
}

/** 类型不适用的字段一律归一为自动/null（禁选态下也可能残留旧值，保存时兜底） */
function normalizeRow(f, modelId, levels) {
  const cap = visionApplies(f)
  return {
    modelId,
    displayName: (f.displayName || '').trim(),
    modelType: f.modelType || 'chat',
    // 类型不适用时归一为自动（与保存时的归一口径一致，避免禁选态残留旧值）
    visionCapable: cap ? (f.visionCapable || 'auto') : 'auto',
    toolCapable: ['chat', 'omni'].includes(f.modelType) ? (f.toolCapable || 'auto') : 'auto',
    thinking: f.modelType === 'chat' ? (f.thinking || 'auto') : 'auto',
    reasoningLevels: cap ? [...levels] : [],
    defaultReasoningLevel: cap ? (f.defaultReasoningLevel || null) : null,
    reasoningParams: cap ? paramsPayload({ reasoningParams: f.reasoningParams, reasoningLevels: levels }) : null,
    contextWindow: f.contextWindow ?? null,
    maxOutput: f.maxOutput ?? null,
    inputPrice: f.inputPrice ?? null,
    outputPrice: f.outputPrice ?? null
  }
}

/** 方言派生量（依赖编辑副本与已勾选档位）：下拉选项、当前解析出的方言、内置占位值、覆盖读写 */
function createDialectDerived({ dialect, editForm, editLevels }) {
  const dialectOptions = computed(() => [
    { value: '', label: '自动（按模型名判定）' },
    ...dialect.dialectCatalog.value.map((d) => ({ value: d.value, label: d.label }))
  ])
  const editParams = computed(() => paramsShape(editForm.value && editForm.value.reasoningParams))
  const resolvedDialect = computed(() => editParams.value.dialect || dialect.autoDialect.value || 'NONE')
  const resolvedEntry = computed(() => dialect.dialectCatalog.value.find((d) => d.value === resolvedDialect.value) || null)
  const resolvedLabel = computed(() => (resolvedEntry.value && resolvedEntry.value.label) || '未判定')
  const dialectHasEffort = computed(() => !!(resolvedEntry.value && resolvedEntry.value.effort))
  const dialectHasBudget = computed(() => !!(resolvedEntry.value && resolvedEntry.value.budget))
  const builtinEffort = lv => {
    const e = resolvedEntry.value && resolvedEntry.value.effort
    return e && e[lv] ? e[lv] : '该方言无 effort'
  }
  const builtinBudget = lv => {
    const b = resolvedEntry.value && resolvedEntry.value.budget
    return b && b[lv] ? String(b[lv]) : '不发预算'
  }
  const overridden = lv => {
    const p = editParams.value
    const e = String(p.effort[lv] == null ? '' : p.effort[lv]).trim()
    const b = p.budget[lv]
    return !!e || (b !== null && b !== undefined && b !== '')
  }
  const clearOverride = lv => {
    const f = editForm.value
    if (!f || !f.reasoningParams) return
    delete f.reasoningParams.effort[lv]
    delete f.reasoningParams.budget[lv]
  }
  /** 无强度语义却勾了档位：档位发不出去，界面先说清，别等保存才发现 */
  const dialectWarn = computed(() => resolvedDialect.value === 'NONE' && editLevels.value.length
    ? '此刻判定为「无强度语义」，勾选的档位不会下发——用上面「参数方言」点名网关真实那一家。' : '')
  return {
    dialectOptions, editParams, resolvedLabel, dialectHasEffort, dialectHasBudget,
    builtinEffort, builtinBudget, overridden, clearOverride, dialectWarn
  }
}

/**
 * @param {object} deps
 * @param {any} deps.api 供应商接口集合
 * @param {any} deps.message antd message
 * @param {any} deps.Modal antd Modal
 * @param {any} deps.models 待保存模型列表 ref
 * @param {(record: any) => void} deps.clearRowTestState 类型变化后清旧测试结果
 */
export function useModelEditForm({ api, message, Modal, models, clearRowTestState }) {
  const editOpen = ref(false)
  /** 是否新增模式（编辑已有行时模型 ID 锁定：各处绑定按「供应商/模型名」寻址，改名等于换模型） */
  const editIsNew = ref(false)
  const editIdLocked = ref(false)
  /** 编辑中的行副本（改完写回原行，不直接动表格数据，取消即放弃） */
  const editForm = ref(/** @type {any} */ (null))
  /** 编辑目标行（重置表单 / 写回定位用；新增模式为空） */
  const editSourceKey = ref('')
  /** 编辑副本的档位集合（勾选项，与 record.reasoningLevels 数组同步） */
  const editLevels = ref(/** @type {any[]} */ ([]))
  /** 档位是否被手工改过：改过就不再拿模型族建议覆盖（清空=用户明确不要强度） */
  const levelsTouched = ref(false)
  /** 打开弹窗时的表单快照：关闭（X/Esc/取消）时对比，有改动先确认再丢弃——
   *  修改过的值静默丢失会表现为「配置老是不生效」 */
  const editBaseline = ref('')
  const editSnapshot = () => editForm.value
    ? JSON.stringify([editForm.value, [...(editLevels.value || [])]])
    : ''
  /** 关闭编辑弹窗（X / Esc / 取消共用）：表单相对打开时有改动 → 先确认再丢弃 */
  const onEditCancel = () => {
    if (editForm.value && editSnapshot() !== editBaseline.value) {
      Modal.confirm({
        title: '有未应用的修改',
        content: '关闭将放弃本次修改。注意：点「确定」只是写回下方列表，还需点「保存（N 个启用）」才会真正生效。',
        okText: '放弃修改并关闭',
        okButtonProps: { danger: true },
        cancelText: '继续编辑',
        onOk: () => { editOpen.value = false }
      })
      return
    }
    editOpen.value = false
  }

  /** 默认强度下拉：只列已勾选档位（后端会校验默认档位须在支持档位内，前端先约束避免报错） */
  const defaultLevelOptions = computed(() => {
    const picked = editLevels.value
    return picked.length
      ? reasoningLevelOptions.filter((l) => picked.includes(l.value))
      : []
  })

  const dialect = createDialectState({ api })
  const dialectDerived = createDialectDerived({ dialect, editForm, editLevels })

  /** 类型门控（与后端 saveModels 的归一口径一致）：图片/档位=对话类，工具=聊天/全模态，思考模式=聊天 */
  const editCapApplies = computed(() => visionApplies(editForm.value || {}))
  const editToolApplies = computed(() => ['chat', 'omni'].includes(editForm.value?.modelType))
  const editChatOnly = computed(() => editForm.value?.modelType === 'chat')
  /** 与后端 saveModels 同式的冲突判据：输出吃不掉「窗口 × 安全系数」时检索资料塞不进，返回那份预算 */
  const budgetConflict = computed(() => {
    const f = editForm.value
    if (!f || f.contextWindow == null || f.maxOutput == null) return null
    const budget = Math.floor(f.contextWindow * CONTEXT_SAFETY_FACTOR)
    return f.maxOutput >= budget ? budget : null
  })

  const openModelAdd = (type = 'chat') => {
    editIsNew.value = true
    editIdLocked.value = false
    editSourceKey.value = ''
    editForm.value = { ...blankEditForm(), modelType: type }
    editLevels.value = []
    levelsTouched.value = false
    editBaseline.value = editSnapshot()
    editOpen.value = true
  }

  const openModelEdit = record => {
    editIsNew.value = false
    editIdLocked.value = !record.isNew   // 未保存的新行仍可改模型名
    editSourceKey.value = record.rowKey
    editForm.value = {
      modelId: record.modelId,
      displayName: record.displayName || '',
      modelType: record.modelType || 'chat',
      visionCapable: record.visionCapable || 'auto',
      toolCapable: record.toolCapable || 'auto',
      thinking: record.thinking || 'auto',   // 登记原值（auto 保持自动，不写死解析结果）
      defaultReasoningLevel: record.defaultReasoningLevel || undefined,
      contextWindow: record.contextWindow ?? null,
      maxOutput: record.maxOutput ?? null,
      inputPrice: record.inputPrice ?? null,
      outputPrice: record.outputPrice ?? null,
      reasoningParams: paramsShape(record.reasoningParams)
    }
    editLevels.value = Array.isArray(record.reasoningLevels) ? [...record.reasoningLevels] : []
    levelsTouched.value = false
    // 已存行后端已带回自动判定结果，先显示着，等模型名一改再重算
    dialect.autoDialect.value = record.reasoningDialectAuto || ''
    editBaseline.value = editSnapshot()
    editOpen.value = true
  }

  /** 重置表单：编辑回到该行打开时的值，新增清空 */
  const resetEditForm = () => {
    if (!editIsNew.value) {
      const src = models.value.find((m) => m.rowKey === editSourceKey.value)
      if (src) { openModelEdit(src); return }
    }
    editForm.value = blankEditForm()
    editLevels.value = []
  }

  /** 新增/未锁定行按模型族预填窗口/输出/档位（用户手改过的项不覆盖） */
  const applyProfileHints = data => {
    const f = editForm.value
    if (!f || editIdLocked.value || !data) return
    if (f.contextWindow == null && data.contextWindow != null) f.contextWindow = data.contextWindow
    if (f.maxOutput == null && data.maxOutput != null) f.maxOutput = data.maxOutput
    if (!levelsTouched.value && editLevels.value.length === 0
        && Array.isArray(data.reasoningLevels) && data.reasoningLevels.length) {
      editLevels.value = [...data.reasoningLevels]
    }
  }

  // 模型名一改就重算方言与登记建议：判定规则只在后端有一份，前端不另抄模型族表
  watch(() => editForm.value && editForm.value.modelId, async v => {
    const data = await dialect.refreshAutoDialect((v || '').trim())
    applyProfileHints(data)
  })

  const toggleEditLevel = (lv, checked) => {
    levelsTouched.value = true
    const on = typeof checked === 'boolean' ? checked : !editLevels.value.includes(lv)
    const next = on
      ? [...editLevels.value, lv].sort(
        (a, b) => reasoningLevelOptions.findIndex((x) => x.value === a) - reasoningLevelOptions.findIndex((x) => x.value === b))
      : editLevels.value.filter((x) => x !== lv)
    editLevels.value = next
    // 默认强度必须落在支持档位内：取消勾选时同步清空，避免留下自相矛盾的配置
    if (editForm.value.defaultReasoningLevel && !next.includes(editForm.value.defaultReasoningLevel)) {
      editForm.value.defaultReasoningLevel = undefined
    }
  }

  /** 校验并归一成待保存行（新增插一行「待保存」；编辑写回原行）。校验不过返回 null。 */
  const normalizeEditForm = () => normalizeModelEdit({
    f: editForm.value, models: models.value, isNew: editIsNew.value,
    sourceKey: editSourceKey.value, levels: editLevels.value,
    budgetConflict: budgetConflict.value, message
  })

  /** 确定：校验后写回待保存列表（新增则插入一行「待保存」），统一由「保存（N 个启用）」入库 */
  const applyModelEdit = () => {
    const norm = normalizeEditForm()
    if (!norm) return
    if (editIsNew.value) {
      models.value.push({
        rowKey: 'new-' + Date.now() + '-' + models.value.length, id: undefined, isNew: true, enabled: true,
        visionResolved: false, toolCapableResolved: true, ...norm
      })
    } else {
      const target = models.value.find((m) => m.rowKey === editSourceKey.value)
      if (!target) return
      if (target.modelType !== norm.modelType) clearRowTestState(target)  // 类型影响探测口径，旧结果作废
      Object.assign(target, norm)
    }
    editOpen.value = false
  }

  return {
    editOpen, editIsNew, editIdLocked, editForm, editSourceKey, editLevels, editBaseline,
    onEditCancel, defaultLevelOptions,
    ...dialect, ...dialectDerived,
    editCapApplies, editToolApplies, editChatOnly, budgetConflict,
    openModelAdd, openModelEdit, resetEditForm, toggleEditLevel, applyModelEdit,
    paramsPayload, visionApplies
  }
}
