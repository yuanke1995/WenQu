// @ts-check
// 个人设置「问答偏好」域（从 ProfilePage.vue 抽出）：个人默认聊天模型 + 个人可覆盖配置
// （schema 标 personal 的字段）+ 联网搜索服务商预设与测试连接。
//
// 抽出理由：约 380 行，是这一页最重的一块；与账号、通知、记忆、分享无关。
// 内部再拆三个小工厂：createDefaultModel、createPersonal、createWebSearch，各自 ≤150 行。

import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import { getUserPreference, setUserPreference, getUserSettings, saveUserSettings, probeUserWebSearch } from '../../api'
import { refreshSetupGuide } from '../../utils/setupGuide'

/** 个人默认聊天模型（选完即存，清空=不设默认） */
function createDefaultModel({ onLoaded }) {
  const loading = ref(false)
  const prefSaving = ref(false)
  const pref = ref({ defaultModel: '' })
  // 个人默认模型此刻能不能用（后端判：供应商被停用、模型被移出列表）。不参与保存，只驱动界面
  const defaultModelIssue = ref('')
  const memAutoEnabled = ref(true)
  const memAutoSaving = ref(false)

  async function load() {
    loading.value = true
    try {
      const r = await getUserPreference()
      const d = (r && r.data) || {}
      pref.value = { defaultModel: d.defaultModel || '' }
      defaultModelIssue.value = d.defaultModelIssue || ''
      // 用户级记忆开关（后端口径：null 视为开）
      memAutoEnabled.value = d.memoryEnabled !== false
      onLoaded && onLoaded()
    } catch (e) { /* 拉取失败保持空（未设默认） */ }
    finally { loading.value = false }
  }

  async function saveDefaultModel(v) {
    prefSaving.value = true
    try {
      await setUserPreference({ defaultModel: v || '' })
      message.success(v ? '已设为默认模型' : '已清除默认模型')
    } catch (e) {
      message.error(e.message || '设置失败')
    } finally {
      // 成败都回读服务端：成功要刷新「这个模型还能不能用」的判定，失败要把选择器退回真正生效的那一个
      await load()
      prefSaving.value = false
      refreshSetupGuide(true)  // 个人默认模型变了 → 引导 tag/卡片立即对账
    }
  }

  // ---- 长期记忆：用户级自动提炼开关（仅关生成，不关注入） ----
  async function toggleMemAuto(checked) {
    memAutoSaving.value = true
    try {
      const r = await setUserPreference({ memoryEnabled: checked })
      if (r && r.success !== false) {
        memAutoEnabled.value = checked
      } else { message.error(r?.msg || '保存失败'); await load() }
    } catch (e) {
      message.error(e.message || '保存失败')
      await load() // 回落服务端状态，避免开关与服务端不一致
    } finally { memAutoSaving.value = false }
  }

  return {
    loading, prefSaving, pref, defaultModelIssue, memAutoEnabled, memAutoSaving,
    load, saveDefaultModel, toggleMemAuto
  }
}

/** 个人可覆盖配置：草稿、占位符口径、提交（清空=回落默认） */
function createPersonal() {
  const personal = ref({ fields: [], values: {}, globals: {}, tips: {} })
  const personalDrafts = ref(/** @type {any} */ ({}))
  const personalSwitch = ref(/** @type {any} */ ({}))
  // 密钥框显隐与掩码：掩码走 CSS 而非 type=password，逐个字段独立记显隐
  const secretVisible = ref(/** @type {any} */ ({}))
  const cssTextSecurity = typeof CSS !== 'undefined' && typeof CSS.supports === 'function'
    && CSS.supports('-webkit-text-security', 'disc')
  const secretInputType = path => (secretVisible.value[path] || cssTextSecurity ? 'text' : 'password')
  const toggleSecretVisible = path => { secretVisible.value[path] = !secretVisible.value[path] }

  const hasGlobalLayer = f => !!(personal.value.globals || {})[f.path]
  const hasPersonalValue = f => !!(personal.value.values || {})[f.path]

  async function loadPersonal() {
    try {
      const r = await getUserSettings()
      const d = (r && r.data) || { fields: [], values: {}, globals: {}, tips: {} }
      personal.value = d
      const drafts = {}
      for (const f of d.fields || []) {
        const raw = (d.values || {})[f.path]
        if (f.type === 'password') drafts[f.path] = null   // 敏感项永不回填（values 里只是掩码）
        else if (raw === undefined || raw === '') drafts[f.path] = null
        else if (f.type === 'number') drafts[f.path] = Number(raw)
        else drafts[f.path] = raw
      }
      personalDrafts.value = drafts
      // 布尔项的展示态：未设置时按 schema 默认值（def）显示，设置过按 "true"/"false" 解析。
      // 与文本草稿分开存，避免 a-switch 的 checked(boolean) 与草稿(string) 互相污染。
      const sw = {}
      for (const f of d.fields || []) {
        if (f.type !== 'switch') continue
        const raw = (d.values || {})[f.path]
        sw[f.path] = raw === undefined || raw === '' ? !!f.def : String(raw) === 'true'
      }
      personalSwitch.value = sw
    } catch (e) { /* 读取失败按无个人字段渲染：这个面板还有默认模型可管，不必整块报错 */ }
  }

  // 布尔项提交：显式写 "true"/"false" 字符串。与 commitPersonal 的「清空=默认」语义不同
  // ——布尔项关掉就是 false，它恰好等于默认，不需要清空。
  async function commitPersonalSwitch(f, checked) {
    const normalized = checked ? 'true' : 'false'
    const savedRaw = (personal.value.values || {})[f.path] ?? ''
    // 与「生效值」比较而非与空串比较：默认开的开关（def:true）关掉是有效改动，必须落库
    const defVal = f.def === true ? 'true' : 'false'
    const effective = savedRaw === '' ? defVal : String(savedRaw)
    if (normalized === effective) return
    try {
      await saveUserSettings({ [f.path]: normalized })
      message.success('已保存')
      await loadPersonal()
    } catch (e) {
      message.error(e.message || '保存失败')
      await loadPersonal()
    }
  }

  // 提交单项：清空（null/空串）=回落默认；与已存值相同不提交。成败都回读服务端
  async function commitPersonal(f) {
    const draft = personalDrafts.value[f.path]
    const normalized = draft === null || draft === undefined ? '' : String(draft).trim()
    // password 只在输入了新值时提交：输入框恒空，误触失焦不能把已存的 Key 清掉
    if (f.type === 'password' && normalized === '') return
    const savedRaw = (personal.value.values || {})[f.path] ?? ''
    if (normalized === String(savedRaw)) return
    try {
      await saveUserSettings({ [f.path]: normalized })
      message.success(normalized === '' && !hasGlobalLayer(f) ? '已清除，用默认值' : '已保存')
      await loadPersonal()
    } catch (e) {
      message.error(e.message || '保存失败')
      await loadPersonal()
    }
  }

  return {
    personal, personalDrafts, personalSwitch, secretVisible, cssTextSecurity,
    secretInputType, toggleSecretVisible, hasGlobalLayer, hasPersonalValue,
    loadPersonal, commitPersonalSwitch, commitPersonal
  }
}

// DeepSeek 官方搜索的完整落库参数：选预设即整组写入，用户不必填模板
const DEEPSEEK_SEARCH = {
  'webSearch.provider': 'custom',
  'webSearch.baseUrl': 'https://api.deepseek.com/v1/tools/search',
  'webSearch.customMethod': 'POST',
  'webSearch.customBody': '{"query":"{{query}}","count":{{count}},"need_content":false}',
  'webSearch.customResultsPath': 'results',
  'webSearch.customTitlePath': 'title',
  'webSearch.customUrlPath': 'url',
  'webSearch.customSnippetPath': 'summary',
  'webSearch.customPublishedPath': 'date'
}
// 高级区字段：预设（DeepSeek）与自定义共用；Tavily/博查/平台内置只留可选的代理/自建地址
const WS_ADV_KEYS = new Set([
  'baseUrl', 'model', 'customMethod', 'customBody', 'customResultsPath',
  'customTitlePath', 'customUrlPath', 'customSnippetPath', 'customPublishedPath'
])
// 服务商预设：普通用户只选「哪家」，地址/模板/取数路径由预设替他们填好
const WS_PRESETS = [
  { id: 'generic', name: '平台内置', icon: '◎', desc: 'SearXNG · 免费', extra: '无需 Key' },
  { id: 'deepseek', name: 'DeepSeek', icon: 'D', desc: '官方搜索 API', extra: '按请求计费' },
  { id: 'tavily', name: 'Tavily', icon: 'T', desc: '面向模型的摘要', extra: '海外服务' },
  { id: 'bocha', name: '博查', icon: '博', desc: '国内直连', extra: '中文结果好' },
  { id: 'custom', name: '自定义', icon: '</>', desc: '任意搜索 API', extra: '填模板与路径' }
]

/** 联网搜索：服务商预设、字段显隐、高级区、测试连接 */
function createWebSearch({ personal, personalDrafts, hasPersonalValue, loadPersonal }) {
  const wsAdvOpen = ref(false)

  // 当前服务商取草稿（切换即重排、不等保存回读），未设置按运行时口径回落 generic
  const wsProvider = computed(() => personalDrafts.value['webSearch.provider'] || 'generic')
  // provider=custom 时再按已填的服务地址识别 DeepSeek；改掉地址就自然回到「自定义」
  const wsPreset = computed(() => {
    const p = wsProvider.value
    if (p === 'tavily' || p === 'bocha') return p
    if (p !== 'custom') return 'generic'
    const base = String(personalDrafts.value['webSearch.baseUrl'] || '')
    return base.includes('api.deepseek.com/v1/tools/search') ? 'deepseek' : 'custom'
  })
  const wsStatusLabel = computed(() => ({
    generic: '平台内置（免费）', deepseek: 'DeepSeek 搜索', tavily: 'Tavily', bocha: '博查', custom: '自定义搜索 API'
  })[wsPreset.value])
  const wsApiKeySet = computed(() => (personal.value.values || {})['webSearch.apiKey'] === '********')
  const wsKeyState = computed(() => wsPreset.value === 'generic'
    ? '无需 Key' : (wsApiKeySet.value ? 'Key 已配置' : 'Key 未配置'))
  const wsMaxResults = computed(() => {
    // 平台内置是平台管理的选项：固定内置默认值，不读个人设置（用户只选不改）
    if (wsPreset.value === 'generic') {
      const f = (personal.value.fields || []).find(x => x.path === 'webSearch.maxResults')
      return f && f.def !== null && f.def !== undefined ? f.def : 10
    }
    const draft = personalDrafts.value['webSearch.maxResults']
    if (draft !== null && draft !== undefined && draft !== '') return draft
    return (personal.value.values || {})['webSearch.maxResults'] || 10
  })
  const wsCountLabel = computed(() => wsPreset.value === 'generic'
    ? `每次 ${wsMaxResults.value} 条（固定）`
    : `每次 ${wsMaxResults.value} 条`)
  // 平台内置（且没自填自建地址）是平台自己管的服务商，个人无可调配置，不给「测试连接」
  const wsCanProbe = computed(() => !(wsPreset.value === 'generic'
    && !String(personalDrafts.value['webSearch.baseUrl'] || '').trim()))
  // GET 模式用 URL 模板，请求体模板完全不参与渲染——只在 POST 下露出
  const wsMethod = computed(() => String(personalDrafts.value['webSearch.customMethod'] || 'POST').toUpperCase())
  const wsFieldVisible = f => {
    if (f.panel !== 'webSearch') return true
    if (f.key === 'provider') return false              // 用上方预设卡片代替下拉
    if (f.key === 'apiKey') return wsProvider.value !== 'generic'
    if (f.key === 'maxResults') return wsPreset.value !== 'generic'   // 平台内置只选不改
    if (f.key === 'customBody') return wsMethod.value === 'POST'
    // {{model}} 不在模板里就不露模型名，省得用户以为它影响搜索
    if (f.key === 'model') return String(personalDrafts.value['webSearch.customBody'] || '').includes('{{model}}')
    return true
  }
  const wsAdvCustomized = computed(() =>
    (personal.value.fields || []).some(f => WS_ADV_KEYS.has(f.key) && hasPersonalValue(f)))
  const wsAdvSummary = computed(() => {
    const base = String(personalDrafts.value['webSearch.baseUrl'] || '')
    if (wsPreset.value === 'deepseek') {
      return 'POST https://api.deepseek.com/v1/tools/search · 结果取 results[] · 摘要取 summary'
    }
    if (wsPreset.value === 'custom') {
      return base || '尚未填写服务地址，展开后填写端点、请求模板与响应取数路径'
    }
    if (wsPreset.value === 'tavily') return base ? `代理地址：${base}` : '使用 Tavily 官方端点（api.tavily.com/search）'
    if (wsPreset.value === 'bocha') return base ? `代理地址：${base}` : '使用博查官方端点'
    return base ? `自建地址：${base}` : '使用平台内置搜索（免费）'
  })
  const wsAdvHint = computed(() => {
    if (wsPreset.value === 'deepseek') return '通常无需修改；改掉服务地址会转为自定义配置。'
    if (wsPreset.value === 'custom') return '服务地址、请求模板与响应取数路径；适用于能读接口文档的用户。'
    if (wsPreset.value === 'generic') return '可选：自建 SearXNG 或代理地址；留空用平台内置。'
    return '可选：代理或自建网关地址；留空用官方端点。'
  })
  const wsKeyHint = computed(() => {
    const where = { deepseek: 'DeepSeek 开放平台', tavily: 'Tavily 控制台', bocha: '博查控制台' }[wsPreset.value]
    return where ? `在 ${where}创建 API Key 后粘贴；RSA 加密入库。各服务商共用一把 Key，切换后请确认` : ''
  })

  async function selectWsPreset(id) {
    // 只有自定义需要立刻看到传输参数；其余预设默认收起，避免技术字段扑面而来
    wsAdvOpen.value = id === 'custom'
    let payload
    if (id === 'custom') {
      wsAdvOpen.value = true
      // 从 DeepSeek 预设切到自定义：清掉预设端点，否则地址仍含 api.deepseek.com，
      // 卡片会继续识别成 DeepSeek，用户会以为「点了没反应」
      payload = { 'webSearch.provider': 'custom' }
      if (wsPreset.value === 'deepseek') payload['webSearch.baseUrl'] = ''
    } else if (id === 'deepseek') {
      payload = { ...DEEPSEEK_SEARCH }
    } else {
      // 切走计费服务商时清掉个人地址：configuredBaseUrl 对任意服务商都生效，
      // 留着上一家的端点会把 Tavily/博查/内置的请求串到别家去
      payload = { 'webSearch.provider': id, 'webSearch.baseUrl': '' }
    }
    try {
      await saveUserSettings(payload)
      await loadPersonal()
    } catch (e) {
      message.error(e.message || '切换服务商失败')
      await loadPersonal()
    }
  }

  // 字段备注：这一段本来就只在 custom 下露出，「仅 custom 使用」再逐行重复就是噪音
  const fieldNote = f => String(f.note || '')
    .replace(/^仅\s*custom\s*(服务商)?使用\s*[；;]?\s*/i, '')
    .replace(/[；;]\s*仅\s*custom\s*(服务商)?使用\s*$/i, '')
    .trim()

  // 占位符口径：有全局层的键展示「跟随系统（全局值）」；个人专属键展示「默认（内置默认值）」
  const personalPlaceholder = f => {
    // password 恒空不回填：占位符区分「已设置（输入新值才覆盖）/ 未设置」
    if (f.type === 'password') {
      return hasPersonalValue(f) ? '已设置（输入新 Key 可覆盖，留空沿用）' : '未设置'
    }
    // 平台内置地址只服务 generic，自定义服务商留空不会回落它
    if (f.path === 'webSearch.baseUrl') {
      if (wsPreset.value === 'custom') return '必填：搜索端点地址（如 https://api.example.com/v1/search）'
      if (wsPreset.value === 'tavily') return '留空用官方端点（https://api.tavily.com/search）'
      if (wsPreset.value === 'bocha') return '留空用博查官方端点'
    }
    if (hasGlobalLayerOf(f)) return `跟随系统（${personal.value.globals[f.path]}）`
    const def = f.def === null || f.def === undefined ? '' : String(f.def)
    if (def !== '') return `默认（${def}）`
    return f.ph || '未设置'
  }
  /** @type {(f: any) => boolean} */
  let hasGlobalLayerOf = () => false

  // ---- 个人联网搜索「测试连接」 ----
  const wsProbing = ref(false)
  const wsProbeOk = ref(false)
  const wsProbeHint = ref('')
  async function probeWebSearch() {
    wsProbing.value = true
    wsProbeHint.value = ''
    try {
      const r = await probeUserWebSearch()
      const d = (r && r.data) || {}
      wsProbeOk.value = !!d.available
      wsProbeHint.value = d.available
        ? `可用（${d.latencyMs ?? '?'}ms）：${d.detail || ''}`
        : `不可用：${d.detail || '探测失败'}`
    } catch (e) {
      wsProbeOk.value = false
      wsProbeHint.value = e.message || '探测请求失败'
    } finally {
      wsProbing.value = false
    }
  }

  /** 自定义但还没填地址：直接展开高级区，省得用户对着「已自定义」找不到必填项 */
  const openAdvIfCustomBlank = () => {
    if (wsPreset.value === 'custom' && !personalDrafts.value['webSearch.baseUrl']) wsAdvOpen.value = true
  }

  return {
    WS_PRESETS, WS_ADV_KEYS,
    wsAdvOpen, wsPreset, wsProvider, wsStatusLabel, wsKeyState, wsCountLabel,
    wsCanProbe, wsFieldVisible, wsAdvCustomized, wsAdvSummary, wsAdvHint, wsKeyHint,
    wsProbing, wsProbeOk, wsProbeHint, selectWsPreset, fieldNote, personalPlaceholder,
    probeWebSearch, openAdvIfCustomBlank,
    bindHasGlobalLayer: fn => { hasGlobalLayerOf = fn }
  }
}

/** 问答偏好域装配：默认模型 + 个人配置 + 联网搜索；搜索分组要在字段清单上再切一刀 */
export function useProfileChat({ onLoaded }) {
  const model = createDefaultModel({ onLoaded })
  const personal = createPersonal()
  const ws = createWebSearch({
    personal: personal.personal, personalDrafts: personal.personalDrafts,
    hasPersonalValue: personal.hasPersonalValue, loadPersonal: personal.loadPersonal
  })
  ws.bindHasGlobalLayer(personal.hasGlobalLayer)

  const personalGroups = computed(() => {
    const fs = personal.personal.value.fields || []
    const out = []
    // 对话里的个人显示项（目前只有「接下来可以」开关）：只影响自己的界面
    const ui = fs.filter(f => f.panel === 'ui')
    if (ui.length) {
      out.push({
        key: 'ui',
        title: '对话显示',
        hint: '决定对话里生成并展示哪些辅助内容；关掉推荐追随后不再生成这段，省输出 token。',
        fields: ui
      })
    }
    const retrieval = fs.filter(f => f.panel !== 'webSearch' && f.panel !== 'browser' && f.panel !== 'ui')
    if (retrieval.length) {
      out.push({
        key: 'retrieval',
        title: '回答检索',
        hint: '每次回答最多带多少条知识块进上下文；越大信息越全，也越费 token。',
        fields: retrieval
      })
    }
    const browser = fs.filter(f => f.panel === 'browser')
    if (browser.length) {
      out.push({ key: 'browser', title: '浏览器操作', fields: browser })
    }
    const basic = fs.filter(f => f.panel === 'webSearch' && f.key !== 'provider'
      && !ws.WS_ADV_KEYS.has(f.key) && ws.wsFieldVisible(f))
    // 平台内置没有任何可编辑字段，但预设卡片与状态行仍要显示——按「有联网搜索字段」判断
    if (fs.some(f => f.panel === 'webSearch')) {
      out.push({
        key: 'ws',
        title: '联网搜索',
        hint: '选一个搜索服务商；不设置时用平台内置（免费）。计费服务商按你的配置搜，费用自理。',
        fields: basic
      })
    }
    // 传输类字段的阅读顺序：地址 → 方法/取数路径 → 请求体 → 其余响应映射
    const order = ['baseUrl', 'customMethod', 'customResultsPath', 'customBody', 'model',
      'customTitlePath', 'customUrlPath', 'customSnippetPath', 'customPublishedPath']
    let adv = fs.filter(f => ws.WS_ADV_KEYS.has(f.key) && ws.wsFieldVisible(f))
      .sort((a, b) => order.indexOf(a.key) - order.indexOf(b.key))
    // 平台内置没有可调参数（只选不改）；tavily/博查只留可选的代理/自建地址
    if (ws.wsPreset.value === 'generic') adv = []
    else if (ws.wsPreset.value !== 'deepseek' && ws.wsPreset.value !== 'custom') {
      adv = adv.filter(f => f.key === 'baseUrl')
    }
    if (adv.length) {
      out.push({
        key: 'wsAdv',
        title: '高级配置',
        collapsible: true,
        hint: ws.wsAdvHint.value,
        fields: adv
      })
    }
    return out
  })

  async function loadChat() {
    await personal.loadPersonal()
    ws.openAdvIfCustomBlank()
  }

  return {
    ...model, ...personal, ...ws,
    personalGroups, loadChat,
    PANELS: {
      chat: {
        field: 'defaultModel', title: '问答偏好',
        hint: '会话未选模型时使用；选择后立即生效。',
        tail: '清空后每次对话需手动选模型；图片需模型支持读图。'
      }
    }
  }
}
