// @ts-check
// 「供应商新建/编辑」域（从 ProvidersPage.vue 抽出）：表单状态、品牌预设联动、图标选择、
// 测试连接、保存（含新建后直连「管理模型」）。
//
// 抽出理由：这一族只服务「写一条供应商记录」一条链路（表单 + 预设 + 测试 + 保存），
// 与列表筛选、引用清单、模型登记无关；摊在 2500 行 SFC 里时，改一条预设覆盖规则要翻十几处。

import { ref, computed } from 'vue'
import { BRAND_PATHS, BRAND_BADGES } from '../../assets/providerIcons.js'
import { refreshSetupGuide } from '../../utils/setupGuide'

function blank() {
  return { name: '', icon: '', baseUrl: '', apiKey: '', completionsPath: '', embeddingsPath: '', remark: '' }
}

// 图标候选：官方 SVG + 品牌徽标（'custom' 后端迁移兜底值按名称自动生成，等价留空）
// 悬浮提示用候选自己的名字（ICON_LABELS/预设里的友好名），不跟表单已填的供应商名走
const ICON_LABELS = {
  anthropic: 'Anthropic',
  googlegemini: 'Gemini',
  alibabacloud: '阿里云',
  huggingface: 'Hugging Face',
  vllm: 'vLLM',
  mistralai: 'Mistral AI',
  modelscope: '魔搭 ModelScope',
  lmstudio: 'LM Studio'
}

// 内置厂商预设：选中图标后自动填充网关地址（版本尾缀写在地址里，后端 normalize 自动识别；
// gemini 的 OpenAI 兼容层路径特殊，显式给 completions/embeddings 路径）
export const BRAND_PRESETS = {
  deepseek: { name: 'DeepSeek', baseUrl: 'https://api.deepseek.com' },
  zhipu: { name: '智谱GLM', baseUrl: 'https://open.bigmodel.cn/api/paas/v4' },
  qwen: { name: '通义千问', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1' },
  moonshot: { name: 'Kimi', baseUrl: 'https://api.moonshot.cn' },
  doubao: { name: '豆包', baseUrl: 'https://ark.cn-beijing.volces.com/api/v3' },
  hunyuan: { name: '腾讯混元', baseUrl: 'https://api.hunyuan.cloud.tencent.com' },
  qianfan: { name: '百度千帆', baseUrl: 'https://qianfan.baidubce.com/v2' },
  minimax: { name: 'MiniMax', baseUrl: 'https://api.minimax.chat' },
  siliconflow: { name: 'SiliconFlow', baseUrl: 'https://api.siliconflow.cn' },
  openai: { name: 'OpenAI', baseUrl: 'https://api.openai.com' },
  openrouter: { name: 'OpenRouter', baseUrl: 'https://openrouter.ai/api/v1' },
  ollama: { name: 'Ollama（自托管）', baseUrl: 'http://localhost:11434' },
  gemini: {
    name: 'Gemini', baseUrl: 'https://generativelanguage.googleapis.com',
    completionsPath: '/v1beta/openai/chat/completions',
    embeddingsPath: '/v1beta/openai/embeddings'
  }
}
// 判断当前地址是否为某个预设值（选过预设后又换品牌时应覆盖；手填的自定义地址不覆盖）
const KNOWN_PRESET_URLS = new Set(Object.values(BRAND_PRESETS).map((p) => p.baseUrl.replace(/\/+$/, '')))

/** 品牌快捷区候选：新建弹窗第一入口，预设 key 与图标库一一对应，点选即带出真实品牌图标 */
export const brandChips = ['deepseek', 'zhipu', 'qwen', 'moonshot', 'doubao', 'openai', 'ollama']
  .map((k) => ({ key: k, label: BRAND_PRESETS[k].name }))

/** 品牌预设与图标选择：点品牌带出名称/地址、图标网格与自定义 URL 的互斥 */
function createIconBrandState(form) {
  // 品牌快捷区与图标弱化行状态：pickedBrand=当前点选的品牌（再点一次取消）；iconExpanded=图标网格展开
  const pickedBrand = ref('')
  const iconExpanded = ref(false)
  const iconKeys = computed(() => buildIconKeys())
  const onPickIcon = key => {
    form.value.icon = key
    // 与品牌快捷区保持同亮：点中的图标是预设品牌时，对应胶囊高亮；非预设/清空则脱离选中态
    pickedBrand.value = BRAND_PRESETS[key] ? key : ''
    const preset = BRAND_PRESETS[key]
    if (!preset) return
    // 名称：留空才填，不覆盖用户输入
    if (!form.value.name || !form.value.name.trim()) {
      form.value.name = preset.name
    }
    // 地址：为空、或当前值本身是预设地址时才覆盖；手填的自定义地址保持不动
    const cur = (form.value.baseUrl || '').trim().replace(/\/+$/, '')
    if (!cur || KNOWN_PRESET_URLS.has(cur)) {
      form.value.baseUrl = preset.baseUrl
      form.value.completionsPath = preset.completionsPath || ''
      form.value.embeddingsPath = preset.embeddingsPath || ''
    }
  }

  /**
   * 品牌胶囊点选。与 onPickIcon 的差异在「换品牌」：名称若仍是上一个品牌的预设名
   * （即用户没手改过）就跟着换，不认「已填过名称就不动」——不然从 DeepSeek 换到智谱，
   * 地址换过去了名称还写着 DeepSeek。手改过的名称任何时候都不覆盖。
   * 再点一次取消 / 点「自定义」：只清选中态，填过的内容保留（用户可能已继续手改）。
   */
  const onPickBrand = key => {
    if (!key || pickedBrand.value === key) {
      pickedBrand.value = ''
      return
    }
    const prev = pickedBrand.value
    pickedBrand.value = key
    onPickIcon(key)
    const preset = BRAND_PRESETS[key]
    if (!preset) return
    const name = (form.value.name || '').trim()
    if (!name || (prev && name === BRAND_PRESETS[prev].name)) {
      form.value.name = preset.name
    }
  }

  /** 图标弱化行的文案：说清当前图标从哪来（按名称自动 / 品牌预设 / 自定义 URL） */
  const iconRowText = computed(() => {
    const v = form.value.icon
    if (!v) return '留空按名称自动生成'
    if (/^https?:\/\//i.test(v)) return '已用自定义图片 URL'
    return '已选：' + (BRAND_PRESETS[v]?.name || ICON_LABELS[v] || BRAND_BADGES[v]?.name || v)
  })

  // 图标输入框只承载自定义图片 URL：内置品牌 key 由上方图标格选择（form.icon 统一存 key 或 URL），
  // 否则 key 原样显示在文本框里会被误认成第二个名称
  const iconUrl = computed({
    get: () => (/^https?:\/\//i.test(form.value.icon || '') ? form.value.icon : ''),
    set: v => {
      form.value.icon = (v || '').trim()
      if (form.value.icon) pickedBrand.value = ''   // 贴自定义 URL 即脱离品牌预设选中态
    }
  })
  return { pickedBrand, iconExpanded, iconKeys, onPickIcon, onPickBrand, iconRowText, iconUrl }
}

/** 图标候选清单（官方 SVG + 品牌徽标） */
export const buildIconKeys = () => {
  const label = k => BRAND_PRESETS[k]?.name || ICON_LABELS[k] || BRAND_BADGES[k]?.name || k
  const keys = [{ key: '', name: '自动（按名称）' }]
  // 'gemini' 只是渲染兜底别名（=googlegemini），枚举时跳过，否则选择器出现两个相同格子
  for (const k of Object.keys(BRAND_PATHS)) if (k !== 'gemini') keys.push({ key: k, name: label(k) })
  for (const [k, b] of Object.entries(BRAND_BADGES)) keys.push({ key: k, name: b.name || k })
  return keys
}

/**
 * @param {object} deps
 * @param {any} deps.api 供应商接口集合
 * @param {any} deps.message antd message
 * @param {any} deps.Modal antd Modal
 * @param {any} deps.list 供应商列表 ref
 * @param {any} deps.pendingSetupType 配置引导待预选的模型类型 ref
 * @param {() => Promise<void>} deps.reload 重拉列表
 * @param {(p: any) => Promise<void>} deps.openModels 打开该供应商的「管理模型」
 * @param {(type?: string) => void} deps.openModelAdd 打开「添加模型」表单
 */
export function useProviderForm({ api, message, Modal, list, pendingSetupType, reload, openModels, openModelAdd }) {
  const showEdit = ref(false)
  const editing = ref(/** @type {any} */ (null))
  const form = ref(blank())
  const saving = ref(false)
  const testing = ref(false)
  const testResult = ref(/** @type {any} */ (null))
  // API Key 的显隐与掩码：掩码走 CSS 而非 type=password（见模板注释）
  const apiKeyVisible = ref(false)
  const cssTextSecurity = typeof CSS !== 'undefined' && typeof CSS.supports === 'function'
    && CSS.supports('-webkit-text-security', 'disc')
  const apiKeyType = computed(() => (apiKeyVisible.value || cssTextSecurity ? 'text' : 'password'))

  // 必填项失焦校验：点保存才报错太晚，blur 即标红（保存时仍兜底校验）
  const nameTouched = ref(false)
  const urlTouched = ref(false)
  const nameError = computed(() => (nameTouched.value && !(form.value.name || '').trim()) ? '请填写供应商名称' : '')
  const urlError = computed(() => (urlTouched.value && !(form.value.baseUrl || '').trim()) ? '请填写网关地址' : '')

  const icon = createIconBrandState(form)
  const { pickedBrand, iconExpanded, iconKeys, iconRowText, iconUrl, onPickIcon, onPickBrand } = icon

  const openCreate = () => {
    editing.value = null
    form.value = blank()
    testResult.value = null
    apiKeyVisible.value = false
    pickedBrand.value = ''
    iconExpanded.value = false
    nameTouched.value = false
    urlTouched.value = false
    showEdit.value = true
  }

  const openEdit = p => {
    editing.value = p
    apiKeyVisible.value = false
    form.value = {
      name: p.name || '',
      icon: p.icon || '',
      baseUrl: p.baseUrl || '',
      // 不回填掩码：留空提交，后端保留库中已存 Key
      apiKey: '',
      completionsPath: p.completionsPath || '',
      embeddingsPath: p.embeddingsPath || '',
      remark: p.remark || ''
    }
    testResult.value = null
    // 编辑态没有品牌快捷区，但胶囊选中态仍要归零，图标网格默认收起
    pickedBrand.value = ''
    iconExpanded.value = false
    nameTouched.value = false
    urlTouched.value = false
    showEdit.value = true
  }

  const save = async () => {
    if (!form.value.name || !form.value.name.trim()) {
      nameTouched.value = true   // 行内校验同步亮红，不只弹一句 toast
      message.warning('请填写供应商名称')
      return
    }
    if (!form.value.baseUrl || !form.value.baseUrl.trim()) {
      urlTouched.value = true
      message.warning('请填写网关地址')
      return
    }
    saving.value = true
    try {
      const body = { ...form.value }
      let r
      if (editing.value) r = await api.updateProvider(editing.value.id, body)
      else r = await api.createProvider(body)
      message.success(editing.value ? '已保存' : '已创建')
      showEdit.value = false
      await reload()
      refreshSetupGuide(true)
      // 新建供应商一气呵成：接口返回 Provider 实体（r.data.id）时自动打开其「管理模型」弹窗，
      // 「新建 → 拉取模型 → 保存」不断链，减少小白找入口的断点
      const newId = !editing.value && r && r.data && r.data.id
      if (newId) {
        const created = list.value.find((p) => p.id === newId)
        if (created) {
          await openModels(created)
          // 从配置引导来的（建供应商是为了登记模型）：直接弹出新增表单并预选类型
          if (pendingSetupType.value) {
            openModelAdd(pendingSetupType.value)
            pendingSetupType.value = ''
          }
        }
      }
    } catch (e) {
      message.error(e.message || '保存失败')
    } finally {
      saving.value = false
    }
  }

  /** 取供应商第一个启用模型（优先 chat 类型），供 /v1/models 不通时的探测回退 */
  const firstRegisteredModel = async providerId => {
    if (!providerId) return null
    try {
      const r = await api.listProviderModels(providerId)
      const ms = ((r && r.data) || []).filter((m) => m.enabled !== false)
      return ms.find((m) => m.modelType === 'chat') || ms[0] || null
    } catch (e) {
      return null
    }
  }

  /**
   * 测试连接：优先拉一次 /v1/models（顺带验证地址与 Key）；
   * 网关未实现 /v1/models 时回退「最小补全/向量探测」——用该供应商第一个已登记模型真实调用一次。
   */
  const onTest = async () => {
    if (!form.value.baseUrl || !form.value.baseUrl.trim()) {
      message.warning('请先填写网关地址')
      return
    }
    testing.value = true
    testResult.value = null
    try {
      const r = await api.fetchProviderModels(form.value.baseUrl.trim(), form.value.apiKey || '', editing.value?.id)
      const n = (r && r.data && r.data.length) || 0
      testResult.value = { ok: true, text: `连接成功，网关返回 ${n} 个模型` }
    } catch (e) {
      testResult.value = await probeFirstModel(e)
    } finally {
      testing.value = false
    }
  }

  /** /v1/models 不通时的回退探测：拿第一个已登记模型真实调用一次，给出可读结论 */
  const probeFirstModel = async e => {
    const firstModel = await firstRegisteredModel(editing.value?.id)
    if (!firstModel) {
      return {
        ok: false,
        text: (e.message || '连接失败') + '；网关可能未实现 /v1/models——新供应商可先保存，在「管理模型」里手动添加模型后用行内「测试」探测'
      }
    }
    try {
      const tr = await api.testProvider({
        providerId: editing.value.id,
        baseUrl: form.value.baseUrl.trim(),
        apiKey: '',
        model: firstModel.modelId,
        modelType: firstModel.modelType,
        path: firstModel.modelType === 'embedding'
          ? (form.value.embeddingsPath || editing.value.embeddingsPath || '')
          : (form.value.completionsPath || editing.value.completionsPath || '')
      })
      const d = (tr && tr.data) || {}
      return d.available
        ? { ok: true, text: `连接成功（模型 ${firstModel.modelId} 探测可达 ${d.latencyMs}ms）` }
        : { ok: false, text: `网关已连通，但模型 ${firstModel.modelId} 探测失败：${d.detail || '（无详情）'}` }
    } catch (e2) {
      return { ok: false, text: e2.message || '测试失败' }
    }
  }

  return {
    showEdit, editing, form, saving, testing, testResult,
    apiKeyVisible, apiKeyType, pickedBrand, iconExpanded, nameTouched, urlTouched, nameError, urlError,
    iconKeys, iconRowText, iconUrl, onPickIcon, onPickBrand,
    openCreate, openEdit, save, onTest, Modal
  }
}
