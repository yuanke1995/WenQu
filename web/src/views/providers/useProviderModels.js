// @ts-check
// 「模型登记」域（从 ProvidersPage.vue 抽出）：管理模型弹窗（列表 / 拉取候选 / 单模型测试 /
// 暂存区未保存守卫 / 保存入库）。
//
// 抽出理由：这一域自成一体（一份暂存区列表 + 一个从网关拉取的候选池 + 一个保存动作），
// 只依赖「当前供应商」与 api；与供应商卡片、编辑弹窗、引用清单无关。
// 编辑单行模型的表单在 useModelEditForm.js（被本模块调用，反向不依赖）。

import { ref, computed } from 'vue'
import { fmtWindow } from '../../chat/projections'
import { visionApplies } from './providerTypes'

/** 从网关拉取候选模型 + 候选池操作（加入待保存列表 / 全部导入 / 移除行） */
function createCandidateOps({ api, message, models, candidates, candidateKeyword, filteredCandidates, inModels, fetching, nextRowKey, modelProvider }) {
  const onFetch = async () => {
    fetching.value = true
    try {
      // 已存供应商：apiKey 传空，由后端用库中真实 Key 解密后拉取
      const r = await api.fetchProviderModels(modelProvider.value.baseUrl, '', modelProvider.value.id)
      candidates.value = ((r && r.data) || []).map((c) => ({
        modelId: c.modelId, guessedType: c.guessedType || 'chat',
        guessVisionCapable: !!c.guessVisionCapable, exists: !!c.exists
      }))
      candidateKeyword.value = ''
      if (!candidates.value.length) message.info('网关未返回任何模型')
    } catch (e) {
      message.warning(e.message || '拉取失败（网关可能未实现 /v1/models，可手动添加）')
    } finally {
      fetching.value = false
    }
  }

  /** 候选加入待保存列表（类型用后端自动分类结果，加入后可在下方表格修改） */
  const addCandidate = c => {
    if (inModels(c.modelId)) return
    const row = {
      rowKey: nextRowKey(), modelId: c.modelId, displayName: '', thinking: 'auto',
      modelType: c.guessedType, visionCapable: c.guessVisionCapable ? '1' : 'auto',
      toolCapable: 'auto', reasoningLevels: [], defaultReasoningLevel: null,
      contextWindow: null, maxOutput: null, enabled: true, isNew: true
    }
    applyCtxPreset(row)
    models.value.push(row)
  }

  const importAllCandidates = () => {
    let added = 0
    for (const c of filteredCandidates.value) {
      if (inModels(c.modelId)) continue
      addCandidate(c)
      added++
    }
    message.success(added ? `已加入 ${added} 个待保存模型` : '没有可导入的新模型')
  }

  const removeRow = async record => {
    // 未点「保存」前移除都可恢复（关闭弹窗即放弃改动），无需确认
    models.value = models.value.filter((m) => m.rowKey !== record.rowKey)
  }
  return { onFetch, addCandidate, importAllCandidates, removeRow }
}

/** 库中登记的模型行 → 暂存区行（登记原值 / 解析结果 / 三态能力位分开存） */
const mapDbModels = list => list.map((m) => ({
  rowKey: 'db-' + m.id, id: m.id,
  modelId: m.modelId, displayName: m.displayName || '',
  modelType: m.modelType || 'chat',
  thinking: m.thinkingRaw || 'auto',            // 登记原值（编辑回填用，避免 auto 被解析结果写死）
  thinkingParsed: m.thinking || 'auto',         // 解析结果（auto 已按模型名判定，速览标签用）
  visionCapable: m.visionCapable == null ? 'auto' : String(m.visionCapable),
  visionResolved: !!m.visionResolved,           // 图片能力解析结果（速览标签用）
  toolCapableResolved: m.toolCapableResolved !== false,  // 工具能力解析结果（登记值未填=放行，这里回显实际结论）
  toolCapable: m.toolCapable == null ? 'auto' : String(m.toolCapable),
  reasoningLevels: Array.isArray(m.reasoningLevels) ? [...m.reasoningLevels] : [],
  defaultReasoningLevel: m.defaultReasoningLevel || null,
  reasoningParams: m.reasoningParams || null,
  reasoningDialectAuto: m.reasoningDialectAuto || '',
  contextWindow: m.contextWindow ?? null,
  maxOutput: m.maxOutput ?? null,
  inputPrice: m.inputPrice ?? null, outputPrice: m.outputPrice ?? null,
  remark: m.remark || '',
  enabled: m.enabled !== false, isNew: false
}))

/** 常见模型家族的窗口/输出预填建议：纯表单便利（官方数值随版本会变，保存前请核对），运行时不读它。
 *  窗口一律填十进制 1000000 而不是 2 的 20 次方：厂商写「1M」时两种口径都有，填小了只是提前折一次上下文，
 *  填大了会在长中途撞上上游的超窗报错。output 留空=不下发 max_tokens，按厂商默认。 */
const MODEL_PRESET_HINTS = [
  { kw: 'deepseek', window: 1000000, output: 384000 },
  { kw: 'qwen', window: 1000000 },
  { kw: 'glm', window: 1000000, output: 131072 },
  { kw: 'gpt', window: 1000000 },
  { kw: 'claude', window: 1000000 },
  { kw: 'gemini', window: 1000000 },
  { kw: 'kimi', window: 1000000 },
  { kw: 'moonshot', window: 1000000 }
]
export const guessCtx = modelId => {
  const id = (modelId || '').toLowerCase()
  const hit = MODEL_PRESET_HINTS.find((p) => id.includes(p.kw))
  return hit ? { contextWindow: hit.window, maxOutput: hit.output ?? null } : null
}

/** 新增行填写模型名后按家族预填窗口/输出（两项任一已填/手改过就不覆盖） */
export const applyCtxPreset = record => {
  if (!record.isNew || record.contextWindow != null || record.maxOutput != null) return
  const g = guessCtx(record.modelId)
  if (g) Object.assign(record, g)
}

/** 表格只做速览：模型名（含展示名副行）/ 类型 / 能力 / 窗口输出，配置进「编辑模型配置」弹窗 */
export const modelCols = [
  { title: '模型名', key: 'modelId' },
  { title: '类型', key: 'modelType', width: 112 },
  { title: '能力', key: 'caps', width: 130 },
  { title: '窗口 / 输出', key: 'ctx', width: 158 },
  { title: '启用', key: 'enabled', width: 56 },
  { title: '操作', key: 'action', width: 172 }
]

/** 能力标签：对话类模型展示图片/思考速览（已登记行用后端解析结果，新行只显示显式标记） */
export const capsOf = r => {
  if (!visionApplies(r)) return []
  const out = []
  if (r.visionResolved) out.push('图片')
  // 只标"会被判为不能调工具"这一侧：对话类模型默认都能调，逐个标「工具」是噪声；
  // 而私有化网关不认 function calling 时，这个标记就是"为什么它不咨询其他助手"的第一条线索
  if (r.toolCapableResolved === false) out.push('无工具')
  const t = r.isNew ? r.thinking : (r.thinkingParsed || r.thinking)
  if (t && t !== 'none' && t !== 'auto') {
    out.push(r.reasoningLevels?.length ? `思考·${r.reasoningLevels.length}档` : '思考')
  }
  return out
}
export const ctxText = r => {
  if (r.contextWindow == null && r.maxOutput == null) return '未声明'
  const win = r.contextWindow ? fmtWindow(r.contextWindow) : '默认'
  return `${win} / ${r.maxOutput ? fmtWindow(r.maxOutput) : '默认'}`
}
export const ctxTitle = r =>
  `上下文窗口 ${String(r.contextWindow ?? '默认')} / 最大输出 ${r.maxOutput ?? '默认'} token（窗口对话类必填，对话页按此上限取窗口）`

/**
 * @param {object} deps
 * @param {any} deps.api 供应商接口集合
 * @param {any} deps.message antd message
 * @param {any} deps.Modal antd Modal
 * @param {any} deps.router vue-router（配置引导回跳）
 * @param {any} deps.setupMode 是否来自配置引导 computed
 * @param {() => Promise<void>} deps.reload 重拉列表
 * @param {any} deps.models 待保存模型列表 ref（页面持有，与单行编辑域共用同一份；省略则本域自建）
 * @param {any} deps.editFormApi useModelEditForm 的返回值（打开编辑弹窗、算 payload）
 * @param {(silent?: boolean) => void} deps.refreshSetupGuide 引导清单对账
 * @param {any} deps.testApi useModelTestStates 的返回值（单模型测试状态）
 */
export function useProviderModels(deps) {
  const { api, message, Modal, router, setupMode, reload, editFormApi, refreshSetupGuide, testApi } = deps
  const { paramsPayload, visionApplies: applies } = editFormApi

  const showModels = ref(false)
  const modelProvider = ref(/** @type {any} */ (null))
  // 待保存列表的 ref 由页面注入：单行编辑域「确定」写回的行，必须就是这里「保存」时读到的行。
  // 别在页面用「占位 ref 再回填本 ref」的方式交接——ref 套 ref 后 find/push 都不存在。
  const models = deps.models || ref(/** @type {any[]} */ ([]))
  const candidates = ref(/** @type {any[]} */ ([]))
  const candidateKeyword = ref('')
  const fetching = ref(false)
  let rowSeq = 0
  const nextRowKey = () => 'new-' + (++rowSeq)
  const savingModels = ref(false)

  // 每行模型的连通性测试状态：由调用方持有（编辑弹窗改类型时也要作废，见 useModelTestStates）
  const { testStates, testState, setTestState } = testApi

  /** 候选按关键字过滤（不区分大小写） */
  const filteredCandidates = computed(() => {
    const kw = (candidateKeyword.value || '').trim().toLowerCase()
    if (!kw) return candidates.value
    return candidates.value.filter((c) => c.modelId.toLowerCase().includes(kw))
  })
  const inModels = modelId => models.value.some((m) => m.modelId === modelId)

  const openModels = async p => {
    modelProvider.value = p
    candidates.value = []
    candidateKeyword.value = ''
    showModels.value = true
    try {
      const r = await api.listProviderModels(p.id)
      models.value = mapDbModels((r && r.data) || [])
      modelsBaseline.value = Object.fromEntries(models.value.map((m) => [m.rowKey, rowSnapshot(m)]))
    } catch (e) {
      message.error(e.message || '模型列表加载失败')
      models.value = []
    }
  }

  // ---- 未保存改动守卫：本弹窗是「暂存区」语义（确定只写回列表，保存才入库），------------
  // ---- 关闭即丢弃暂存改动，必须先问一声，否则就是「配置改了老是不生效」 ---------------
  /** 行的可比快照（与保存 payload 的字段口径一致） */
  const rowSnapshot = m => JSON.stringify({
    modelId: m.modelId, displayName: m.displayName || '', modelType: m.modelType || 'chat',
    thinking: m.modelType === 'chat' ? (m.thinking || 'auto') : 'auto',
    visionCapable: applies(m) ? (m.visionCapable || 'auto') : 'auto',
    toolCapable: applies(m) ? (m.toolCapable || 'auto') : 'auto',
    reasoningLevels: applies(m) ? (m.reasoningLevels || []) : [],
    defaultReasoningLevel: applies(m) ? (m.defaultReasoningLevel || null) : null,
    reasoningParams: applies(m) ? paramsPayload(m) : null,
    contextWindow: m.contextWindow || null,
    maxOutput: m.maxOutput || null,
    inputPrice: m.inputPrice ?? null, outputPrice: m.outputPrice ?? null,
    remark: m.remark || '', enabled: m.enabled !== false
  })
  /** 打开弹窗时从库里拉到的行基线（rowKey → 快照） */
  const modelsBaseline = ref(/** @type {any} */ ({}))
  /** 某行相对库中登记是否有未保存改动（新行恒为改动） */
  const rowChanged = record => {
    if (record.isNew) return true
    const base = modelsBaseline.value[record.rowKey]
    return base === undefined || base !== rowSnapshot(record)
  }
  /** 暂存区是否有未保存改动：改过的行 + 被移除的行 */
  const stagingDirty = computed(() => {
    if (models.value.some(rowChanged)) return true
    const keys = new Set(models.value.filter((m) => !m.isNew).map((m) => m.rowKey))
    return Object.keys(modelsBaseline.value).some((k) => !keys.has(k))
  })
  /** 关闭管理弹窗（X / Esc / 点遮罩共用） */
  const onModelsCancel = () => {
    if (stagingDirty.value) {
      Modal.confirm({
        title: '有未保存的模型配置',
        content: '关闭弹窗会丢弃这些修改。点「确定」的改动只是写回了列表，需点「保存（N 个启用）」才会生效。',
        okText: '仍要关闭',
        okButtonProps: { danger: true },
        cancelText: '留下来保存',
        onOk: () => { showModels.value = false }
      })
      return
    }
    showModels.value = false
  }

  const candidateOps = createCandidateOps({ api, message, models, candidates, candidateKeyword, filteredCandidates, inModels, fetching, nextRowKey, modelProvider })
  const { onFetch, addCandidate, importAllCandidates, removeRow } = candidateOps

  /** 单模型连通性测试：chat/vision/omni 发最小补全、embedding 真实向量一次、rerank 探服务、audio 探网关可达（后端分派） */
  const doTestModel = async record => {
    const p = modelProvider.value
    if (!p || !record.modelId || !record.modelId.trim()) {
      message.warning('请先填写模型名')
      return
    }
    setTestState(record.rowKey, { loading: true, ok: null, latencyMs: 0, text: '' })
    const done = st => setTestState(record.rowKey, st)
    try {
      const r = await api.testProvider({
        providerId: p.id,
        baseUrl: p.baseUrl,
        // apiKey 传空：后端用库中真实 Key（避免掩码误判）
        apiKey: '',
        model: record.modelId.trim(),
        modelType: record.modelType || 'chat',
        // embedding 探测需要向量路径，其余走补全路径
        path: record.modelType === 'embedding' ? (p.embeddingsPath || '') : (p.completionsPath || '')
      })
      const d = (r && r.data) || {}
      done({
        loading: false,
        ok: !!d.available,
        latencyMs: d.latencyMs ?? 0,
        text: d.available ? `可用（${d.detail || ''}）` : (d.detail || '探测失败')
      })
    } catch (e) {
      done({ loading: false, ok: false, latencyMs: 0, text: e.message || '测试失败' })
    }
  }

  /** 暂存区 → 入库 payload：类型不适用的字段一律归一（禁选态下也可能残留旧值） */
  const buildModelsPayload = () => models.value
    .filter((m) => m.modelId && m.modelId.trim())
    .map((m) => ({
      modelId: m.modelId.trim(),
      displayName: (m.displayName || '').trim() || null,
      modelType: m.modelType || 'chat',
      thinking: m.modelType === 'chat' ? (m.thinking || 'auto') : 'auto',
      visionCapable: applies(m) ? (m.visionCapable || 'auto') : 'auto',
      // 工具调用/思考强度仅对话类有意义
      toolCapable: applies(m) ? (m.toolCapable || 'auto') : 'auto',
      reasoningLevels: applies(m) ? (m.reasoningLevels || []) : [],
      defaultReasoningLevel: applies(m) ? (m.defaultReasoningLevel || null) : null,
      reasoningParams: applies(m) ? paramsPayload(m) : null,
      contextWindow: m.contextWindow || null,
      maxOutput: m.maxOutput || null,
      // 单价/备注必须随全量同步带上：缺了会被后端归一为未配置，每次保存把单价清空
      inputPrice: m.inputPrice ?? null,
      outputPrice: m.outputPrice ?? null,
      remark: m.remark ?? null,
      enabled: m.enabled !== false
    }))

  const saveModels = async () => {
    savingModels.value = true
    try {
      await api.saveProviderModels(modelProvider.value.id, buildModelsPayload())
      message.success(setupMode.value ? '模型已保存，返回配置引导' : '模型已保存')
      showModels.value = false
      await reload()
      refreshSetupGuide(true)  // 登记模型后立即对账引导状态（返回对话页 tag/清单即时正确）
      // 从配置引导进来的：保存即完成一步，直接回去，不用用户再自己找路
      if (setupMode.value) router.push('/chat')
    } catch (e) {
      message.error(e.message || '保存失败')
    } finally {
      savingModels.value = false
    }
  }

  return {
    showModels, modelProvider, models, candidates, candidateKeyword, fetching, savingModels,
    filteredCandidates, inModels, openModels, onModelsCancel, onFetch, addCandidate,
    importAllCandidates, removeRow, doTestModel, saveModels,
    testStates, testState, rowChanged, stagingDirty, buildModelsPayload
  }
}
