// @ts-check
// 智能体「配置表单」域（从 AgentsPage.vue 抽出）：打开/关闭编辑、表单回填、保存 payload 组装、
// 停用/启用、设为默认、配置深链。
//
// 抽出理由：约 330 行，是页面里最密的一块（一份表单 + 两种保存路径 + 三个生命周期动作）；
// 与列表筛选、发布弹窗、拓扑视图无关。摊在 2800 行 SFC 里时，改一个字段的回填口径
// 要在模板与七八处函数之间翻找。
//
// 表单对象由本模块持有并通过返回值交出去（页面 provide 给配置视图组件，那里对它是双向绑定）。

import { ref, computed, watch } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  createAgent, updateAgent, setAgentDefault, listDocuments,
  agentEvalGateCheck, agentEvalStartRun
} from '../../api'
import { isDefault, isDisabledAgent, isBuiltin, isPreset, splitList, triStr } from '../../agents/agentBasics'
import { locateField } from '../../utils/fieldLocate'
import { CAPS, blankAgentForm } from './agentCaps'

/** 重排两态 → queryParams(JSON 串)；跟随返回空串（后端存 null = 跟随） */
const buildQueryParams = rr => {
  if (rr === 'off') return JSON.stringify({ 'rerank.enabled': 'false' })
  return ''
}
/**
 * queryParams(JSON 串) → 重排两态。仅显式 "false" 是强制关；存量 JSON 里的 "true"
 * （旧「开启」语义）视为跟随——重排已无全局开关可强制开启。阈值/权重等旧键即使残留
 * 也不再读取（后端同样忽略，保存时清除）——读进来只会让用户以为这里还能覆盖库参数。
 */
const parseQueryParams = json => {
  let ps = null
  try { ps = json ? JSON.parse(json) : null } catch (e) { ps = null }
  if (ps && ps['rerank.enabled'] !== undefined && ps['rerank.enabled'] !== null) {
    return String(ps['rerank.enabled']) === 'false' ? 'off' : 'inherit'
  }
  return 'inherit'
}
/** HTTP 工具集 JSON 串 → 编辑器数组（坏数据当空配置，重新导入即可修复） */
const parseJsonArray = s => {
  if (!s) return []
  try { const v = JSON.parse(s); return Array.isArray(v) ? v : [] } catch { return [] }
}
/** 检索文档条件 JSON 串 → 对象（坏数据当空条件） */
const parseFilter = s => {
  if (!s) return {}
  try { const v = JSON.parse(s); return v && typeof v === 'object' && !Array.isArray(v) ? v : {} } catch { return {} }
}
/** 表单里的两个条件 → knowledgeFilter JSON 串（空对象返回空串=后端存 null） */
const buildKnowledgeFilter = f => {
  const out = {}
  if ((f.knowledgeFileTypes || []).length) out.fileTypes = f.knowledgeFileTypes
  if (f.knowledgeUpdatedDays) out.updatedWithinDays = Number(f.knowledgeUpdatedDays)
  return Object.keys(out).length ? JSON.stringify(out) : ''
}
/** 总开关三态 → 多实例能力的模式：'none' 不使用 / 'pick' 指定 / 'inherit' 跟随系统默认 */
const modeOf = tri => {
  if (tri === 0 || tri === '0') return 'none'
  if (tri === 1 || tri === '1') return 'pick'
  return 'inherit'
}
/**
 * 向用户提问的存量兼容：builtinTools 里不含 askUser（空串=不使用）时，
 * 即使 toolBuiltin=1 实际也不挂载（挂载判据按名单过滤）——读作「关」，
 * 别让界面显示开着而提问卡永远弹不出来。
 */
const effectiveAskUserTri = a => {
  const t = triStr(a.toolBuiltin)
  if (t === '1' && a.builtinTools != null && String(a.builtinTools).split(',').indexOf('askUser') < 0) return '0'
  return t
}
/** 三态转换：'' → null（跟随全局）；'1' → 1；'0' → 0 */
const tri = v => (v === '' || v == null ? null : Number(v))

/** 智能体行 → 编辑表单（字段口径与 buildSavePayload 对称） */
function formFromAgent({ a, kf, kbs, sub }) {
  return {
    name: a.name || '',
    description: a.description || '',
    systemPrompt: a.systemPrompt || '',
    // 内置标记驱动「名称不可修改」；图标未配时内置按问渠品牌标预选（默认问渠的图标）
    isBuiltin: isBuiltin(a) ? 1 : 0,
    icon: a.icon || (isBuiltin(a) ? 'wenqu' : ''),
    knowledgeBaseIds: kbs,
    knowledgeTags: splitList(a.knowledgeTags),
    knowledgeFileTypes: Array.isArray(kf.fileTypes) ? kf.fileTypes : [],
    knowledgeUpdatedDays: kf.updatedWithinDays || null,
    isDefault: isDefault(a),
    disabled: isDisabledAgent(a) ? 1 : 0,
    toolKnowledge: triStr(a.toolKnowledge),
    toolBuiltin: effectiveAskUserTri(a),
    toolSkill: triStr(a.toolSkill),
    toolArtifact: triStr(a.toolArtifact),
    toolMcp: triStr(a.toolMcp),
    toolBrowser: triStr(a.toolBrowser),
    toolWebsearch: triStr(a.toolWebsearch),
    toolHttp: triStr(a.toolHttp),
    // HTTP 工具集：回显是脱敏后的 JSON（auth.value 已清空），编辑保存时留空 = 沿用旧凭据
    httpTools: parseJsonArray(a.httpTools),
    toolWorkflow: triStr(a.toolWorkflow),
    workflowTools: parseJsonArray(a.workflowTools),
    callbackUrl: a.callbackUrl || '',
    callbackSecret: '',
    callbackSecretSet: !!a.callbackSecretSet,
    memoryMode: a.memoryMode == null ? '' : String(a.memoryMode),
    // 目标模式：库里 NULL=开（schema 默认），/agent/list 原样下发可空——这里归一成 1/0，
    // 否则 null 既不等于 1 也不等于 0，开/关两档都不亮（没回显）
    goalEnabled: a.goalEnabled === 0 ? 0 : 1,
    toolApprovalMode: a.toolApprovalMode || '',
    permissionPreset: a.permissionPreset || null,
    toolDeny: splitList(a.toolDeny),
    maxToolSteps: a.maxToolSteps == null ? null : Number(a.maxToolSteps),
    skillMode: modeOf(a.toolSkill), skills: splitList(a.skills),
    mcpMode: modeOf(a.toolMcp), mcps: splitList(a.mcps),
    isSubagent: sub ? 1 : 0,
    subAgentIds: splitList(a.subAgentIds),
    // 检索开关（只有重排三态；旧版存量的阈值/权重键由后端忽略并在下次保存时清除）
    qpRerank: parseQueryParams(a.queryParams)
  }
}

/** 身份与正文：名称 / 图标 / 用途 / 提示词（内置「问渠」的图标已锁死，不带该字段） */
const identityFields = f => ({
  name: f.name.trim(),
  ...(f.isBuiltin === 1 ? {} : { icon: f.icon || '' }),
  description: f.description.trim(),
  systemPrompt: f.systemPrompt
})

/**
 * 资料范围：内置「问渠」固定检索使用者的默认库＋官方使用手册（后端同口径锁死、拒绝改动），
 * 其余智能体——「全部知识库」清空、「指定知识库」存逗号串、「不使用知识库」置 knowledgeDisabled=1 并清空。
 */
const scopeFields = (f, scopeMode) => {
  if (f.isBuiltin === 1) return {}
  const pick = scopeMode === 'pick'
  return {
    knowledgeBaseIds: pick ? (f.knowledgeBaseIds || []).join(',') : '',
    knowledgeTags: pick ? (f.knowledgeTags || []).join(',') : '',
    knowledgeFilter: pick ? buildKnowledgeFilter(f) : '',
    knowledgeDisabled: scopeMode === 'none' ? 1 : 0
  }
}

/** 工具与外部出口：能力三态 / HTTP 工具集 / 工作流工具 / 轮终回调 / 记忆域 / 执行审批 */
const toolFields = f => ({
  toolKnowledge: tri(f.toolKnowledge),
  // 向用户提问（原内置工具行）：开关三态即可；builtinTools 恒清 null——ask_user 族只剩 askUser，
  // 旧的「指定名单」若残留（尤其空串），挂载判据会把提问卡永远钉死（见 effectiveAskUserTri）
  toolBuiltin: tri(f.toolBuiltin),
  builtinTools: null,
  toolArtifact: tri(f.toolArtifact),
  toolBrowser: tri(f.toolBrowser),
  toolWebsearch: tri(f.toolWebsearch),
  // HTTP 工具（v1 对外能力第一批）：整包提交工具集（auth.value 留空=沿用旧凭据，后端按 id 保留密文）
  toolHttp: tri(f.toolHttp),
  httpTools: f.httpTools || [],
  // 工作流工具（v2 对外能力第二批）：整包提交工作流 id 数组，后端校验存在性/发布态
  toolWorkflow: tri(f.toolWorkflow),
  workflowTools: f.workflowTools || [],
  // 轮终回调（v2 对外能力第二批）：密钥留空=沿用旧密文（后端按空跳过重加密）
  callbackUrl: (f.callbackUrl || '').trim() || null,
  callbackSecret: f.callbackSecret || '',
  // 记忆域（对外能力第二批）：'' → null=跟随全局；1/2 原样
  memoryMode: f.memoryMode === '' || f.memoryMode == null ? null : Number(f.memoryMode),
  // 目标模式：二态始终带上（关掉后要能落 0）
  goalEnabled: f.goalEnabled,
  // 执行确认留空 → null = 跟随权限档位的建议值
  toolApprovalMode: f.toolApprovalMode || null,
  // 权限档位：留空 → null（= 跟随平台默认档，不是「关闭档位」）；必须始终带上这个键，
  // 否则清空档位时后端收不到字段、旧值原地留着（后端按 body 出现的字段才写列）
  permissionPreset: f.permissionPreset || null,
  // 工具黑名单：始终带这个键（清空后要能落回 null）
  toolDeny: (f.toolDeny || []).join(','),
  maxToolSteps: f.maxToolSteps == null || f.maxToolSteps === '' ? null : Number(f.maxToolSteps)
})

/** 委派与检索覆盖（「设为默认」是页头的独立星标动作，保存不带 isDefault） */
const delegationFields = (f, runMode) => ({
  isSubagent: runMode === 'sub' ? 1 : 0,
  // 子智能体没有委派对象；问答助手一个都没选 → 空串（后端归一为 null → 编排走多视角策略）。
  // 子智能体不参与委派，但仍保留已存名单：切回问答助手时不用重新配
  subAgentIds: runMode === 'sub' ? null : (f.subAgentIds || []).join(','),
  // 检索开关覆盖：跟随全局 → 空串 → 后端存 null；开启/关闭写 rerank.enabled
  queryParams: buildQueryParams(f.qpRerank)
})

/**
 * 多实例能力：模式 →（总开关三态 + 具体项）
 *   指定 → 开关置 1 + 项列表；一项都没选则等同「不使用」
 *   不使用 → 开关置 0 并清空列表；跟随全局 → 两者都置 null（后端按 null 判定继承）
 */
const listCapFields = f => {
  const out = {}
  for (const c of CAPS.filter(x => x.kind === 'list')) {
    const mode = f[c.modeKey]
    const picked = (f[c.listKey] || []).join(',')
    if (mode === 'pick' && picked) {
      out[c.key] = 1
      out[c.listKey] = picked
    } else if (mode === 'pick' || mode === 'none') {
      out[c.key] = 0
      out[c.listKey] = null
    } else {
      out[c.key] = null
      out[c.listKey] = null
    }
  }
  return out
}

/**
 * 「检索标签收窄」候选 = 所选知识库内文档已打的标签（打标在文档管理页做）。
 * 标签是多选下拉里唯一能选的数据源，不拉候选就是一个永远「暂无数据」的空框。
 * @param {object} deps
 * @param {any} deps.scopeMode 资料范围模式 ref
 * @param {any} deps.form 编辑表单 ref
 */
function createKbTagWatch({ scopeMode, form }) {
  const kbTagOptions = ref([])
  const kbTagFetchFailed = ref(false)
  let seq = 0
  async function loadKbTagOptions(ids) {
    const my = ++seq
    const picked = (ids || []).filter(Boolean)
    if (!picked.length) { kbTagOptions.value = []; kbTagFetchFailed.value = false; return }
    const rs = await Promise.all(picked.map(id => listDocuments(id).catch(() => null)))
    if (my !== seq) return
    const tags = new Set()
    let failed = true
    for (const r of rs) {
      if (!r || !r.success || !Array.isArray(r.data)) continue
      failed = false
      for (const d of r.data) for (const t of String(d.tags || '').split(',')) if (t.trim()) tags.add(t.trim())
    }
    kbTagOptions.value = [...tags].sort().map(t => ({ value: t, label: t }))
    kbTagFetchFailed.value = failed
  }
  watch(() => [scopeMode.value, (form.value.knowledgeBaseIds || []).join(',')], ([mode, csv]) => {
    if (mode !== 'pick') { seq++; kbTagOptions.value = []; return }
    loadKbTagOptions(csv ? csv.split(',') : [])
  }, { immediate: true })
  return { kbTagOptions, kbTagFetchFailed }
}

/**
 * 打开 / 关闭编辑（含 ?agentId=&config=1 深链）
 * @param {object} deps
 * @param {any} deps.route vue-router 当前路由
 * @param {any} deps.router vue-router
 * @param {any} deps.agents 智能体列表 ref
 * @param {any} deps.form 编辑表单 ref
 * @param {any} deps.editing 是否在配置视图 ref
 * @param {any} deps.editingId 正在编辑的 id ref
 * @param {any} deps.editingPreset 正在编辑的是否平台预置 ref
 * @param {any} deps.editingUpdatedAt 最近保存时间 ref
 * @param {any} deps.scopeMode 资料范围模式 ref
 * @param {any} deps.runMode 运行方式 ref
 * @param {any} deps.advOpen 高级设置是否展开 ref
 * @param {any} deps.iconOpen 图标下拉是否展开 ref
 */
function createEditor(deps) {
  const { route, router, agents, form, editing, editingId, editingPreset, editingUpdatedAt, scopeMode, runMode, advOpen, iconOpen } = deps

  const openCreate = () => {
    editingId.value = ''
    editingPreset.value = false
    editingUpdatedAt.value = ''
    form.value = blankAgentForm()
    scopeMode.value = 'all'
    runMode.value = 'main'
    advOpen.value = false
    iconOpen.value = false
    editing.value = true
  }

  const openEdit = a => {
    editingId.value = a.id
    // 平台预置行（created_by=system 且非内置问渠）：身份字段锁定，只有能力配置可改
    editingPreset.value = isPreset(a)
    editingUpdatedAt.value = a.updateTime || a.createTime || ''
    const sub = a.isSubagent === 1 || a.isSubagent === true
    runMode.value = sub ? 'sub' : 'main'
    advOpen.value = false
    iconOpen.value = false
    const kbs = splitList(a.knowledgeBaseIds)
    const kf = parseFilter(a.knowledgeFilter)
    form.value = formFromAgent({ a, kf, kbs, sub })
    if (form.value.isBuiltin === 1) {
      // 安全出口与提示词随产品固定：表单强制清空，保存时不会把管理员资产/外部出口写进共享行
      form.value.toolHttp = ''
      form.value.httpTools = []
      form.value.toolWorkflow = ''
      form.value.workflowTools = []
      form.value.callbackUrl = ''
      form.value.callbackSecret = ''
      form.value.callbackSecretSet = false
    }
    // 三档：不使用知识库 > 指定知识库（选了库）> 全部知识库
    scopeMode.value = (a.knowledgeDisabled === 1 || a.knowledgeDisabled === true)
      ? 'none' : (kbs.length ? 'pick' : 'all')
    editing.value = true
  }
  const closeEdit = () => { editing.value = false; editingPreset.value = false }

  /**
   * ?agentId=&config=1 深链：轮终回调一直送不出去的通知落点——直接打开该智能体的配置，
   * 展开高级设置并亮出「轮终回调」那一项；停在列表上等于让人自己找卡片再找入口。
   */
  const applyConfigDeepLink = () => {
    const id = typeof route.query.agentId === 'string' ? route.query.agentId : ''
    if (!id || !route.query.config) return
    router.replace({ path: route.path, query: { ...route.query, agentId: undefined, config: undefined } })
    const a = agents.value.find(x => x.id === id)
    if (!a) { message.warning('这位智能体不在你的列表里（可能已删除，或你没有管理权）'); return }
    openEdit(a)
    advOpen.value = true
    locateField('agentCallback')
  }

  return { openCreate, openEdit, closeEdit, applyConfigDeepLink }
}

/**
 * 保存（含保存前评测门禁）
 * @param {object} deps
 * @param {any} deps.form 编辑表单 ref
 * @param {any} deps.editing 是否在配置视图 ref
 * @param {any} deps.editingId 正在编辑的 id ref
 * @param {any} deps.saving 保存中 ref
 * @param {any} deps.scopeMode 资料范围模式 ref
 * @param {any} deps.runMode 运行方式 ref
 * @param {any} deps.reload 重拉全部数据
 * @param {any} deps.router vue-router
 */
function createSaveGate({ form, editing, editingId, saving, scopeMode, runMode, reload, router }) {
  const gateOpen = ref(false)
  const gateInfo = ref(/** @type {any} */ (null))
  const gatePayload = ref(/** @type {any} */ (null))

  /** 保存 payload 组装（字段口径与后端保存请求一一对应） */
  const buildSavePayload = () => {
    const f = form.value
    return {
      ...identityFields(f),
      ...scopeFields(f, scopeMode.value),
      ...toolFields(f),
      ...delegationFields(f, runMode.value),
      ...listCapFields(f)
    }
  }

  /** 保存主体（门禁弹窗的两个动作与直接保存共用同一条路径） */
  const doSaveNow = async payload => {
    saving.value = true
    try {
      const r = editingId.value ? await updateAgent(editingId.value, payload) : await createAgent(payload)
      if (r.success) {
        message.success(editingId.value ? '已保存' : '已创建')
        editing.value = false
        await reload()
        return true
      } else message.error(r.msg || '保存失败')
    } catch (e) { message.error(e.message || '保存失败') }
    finally { saving.value = false }
    return false
  }

  const save = async () => {
    const f = form.value
    if (!f.name.trim()) { message.warning('请填写名称'); return }
    const payload = buildSavePayload()
    // 保存前门禁（评测线，hint 口径）：有评测集且「有变更未评测 / 低于门槛」时先弹检查弹窗；
    // 无评测集、查询失败、非编辑态一律静默直存——门禁永远不能挡住既有保存路径
    if (editingId.value) {
      try {
        const g = await agentEvalGateCheck(editingId.value, payload)
        if (g.success && g.data?.hasSuite) {
          const info = g.data
          if ((info.changes?.length || 0) > 0 || info.gate === 'below') {
            gateInfo.value = info
            gatePayload.value = payload
            gateOpen.value = true
            return
          }
        }
      } catch (e) { /* 门禁查询失败不拦保存 */ }
    }
    await doSaveNow(payload)
  }

  /** 弹窗动作：save=仍然保存；saveAndRun=保存成功后立即以 gate 触发一次回归并跳评测详情 */
  const onGateConfirm = async action => {
    const payload = gatePayload.value
    gateOpen.value = false
    gateInfo.value = null
    if (!payload) return
    const agentId = editingId.value
    const ok = await doSaveNow(payload)
    gatePayload.value = null
    if (ok && action === 'saveAndRun' && agentId) {
      try {
        const r = await agentEvalStartRun(agentId, { trigger: 'gate' })
        if (r.success) {
          message.success('回归已启动，正在转到评测详情')
          router.push({ path: '/quality', query: { view: 'agent', agent: agentId } })
        } else message.error(r.msg || '回归启动失败（配置已保存）')
      } catch (e) { message.error(e.message || '回归启动失败（配置已保存）') }
    }
  }

  /** 页头「评测」：跳到评测页签的该智能体详情 */
  const openEvalTab = () => {
    if (!editingId.value) return
    router.push({ path: '/quality', query: { view: 'agent', agent: editingId.value } })
  }

  return { gateOpen, gateInfo, onGateConfirm, openEvalTab, save, buildSavePayload }
}

/**
 * 生命周期动作：停用 / 启用 / 设为默认（点一下立即生效，不随表单保存）
 * @param {object} deps
 * @param {any} deps.form 编辑表单 ref
 * @param {any} deps.editing 是否在配置视图 ref
 * @param {any} deps.editingId 正在编辑的 id ref
 * @param {any} deps.disabledBusy 停用请求进行中 ref
 * @param {any} deps.refreshAgentsQuiet 只重拉清单（启停后不闪骨架屏）
 * @param {() => Promise<void>} deps.reloadSkills 停用/恢复后重拉技能清单
 * @param {any} deps.reload 重拉全部数据
 */
function createLifecycle({ form, editing, editingId, disabledBusy, refreshAgentsQuiet, reloadSkills, reload }) {
  const doToggleDisabled = async (id, disabled) => {
    disabledBusy.value = true
    try {
      const r = await updateAgent(id, { disabled })
      if (r.success) {
        message.success(disabled ? '已停用' : '已启用')
        if (editing.value && String(editingId.value) === String(id)) form.value.disabled = disabled
        await refreshAgentsQuiet()
        if (reloadSkills) reloadSkills()
        return true
      }
      message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
    finally { disabledBusy.value = false }
    return false
  }

  /** 列表卡片菜单：停用前确认，并先挡住默认智能体（后端同样会拒绝，避免白跑一趟） */
  const toggleDisabled = a => {
    if (isDisabledAgent(a)) { doToggleDisabled(a.id, 0); return }
    if (a.isDefault) {
      message.warning('「' + a.name + '」是当前默认智能体，不能停用：请先把其它智能体设为默认')
      return
    }
    Modal.confirm({
      title: '停用该智能体？',
      content: `「${a.name}」将从对话页可选项中移除，已有会话、@ 与公开分享链接立即不可用；配置与历史版本保留，可随时重新启用。`,
      okText: '停用', okType: 'danger', cancelText: '取消',
      onOk: () => doToggleDisabled(a.id, 1)
    })
  }

  /** 配置页的启用开关：打开=启用，关闭=停用（关闭同样要确认） */
  const onEnabledSwitch = checked => {
    const next = checked ? 0 : 1
    if (!editingId.value) { form.value.disabled = next; return }
    if (next === 0) { doToggleDisabled(editingId.value, 0); return }
    if (form.value.isDefault) {
      form.value.disabled = 0
      message.warning('当前默认智能体不能停用：请先把其它智能体设为默认')
      return
    }
    Modal.confirm({
      title: '停用该智能体？',
      content: `「${form.value.name || '未命名智能体'}」将从对话页可选项中移除，已有会话、@ 与公开分享链接立即不可用；配置与历史版本保留，可随时重新启用。`,
      okText: '停用', okType: 'danger', cancelText: '取消',
      onOk: () => doToggleDisabled(editingId.value, 1)
    })
  }

  const doSetDefault = async id => {
    try {
      const r = await setAgentDefault(id)
      if (r.success) {
        message.success('已设为默认')
        if (editing.value) form.value.isDefault = true
        await reload()
      } else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
  }

  return { doToggleDisabled, toggleDisabled, onEnabledSwitch, doSetDefault }
}

/**
 * @param {object} deps
 * @param {any} deps.route vue-router 当前路由
 * @param {any} deps.router vue-router
 * @param {any} deps.agents 智能体列表 ref
 * @param {any} deps.reload 重拉全部数据
 * @param {any} deps.refreshAgentsQuiet 只重拉清单（启停后不闪骨架屏）
 * @param {any} deps.isAdmin 是否管理员 ref
 * @param {() => Promise<void>} deps.reloadSkills 停用/恢复后重拉技能清单
 */
export function useAgentForm({ route, router, agents, reload, refreshAgentsQuiet, isAdmin, reloadSkills }) {
  const editing = ref(false)
  const editingId = ref('')
  // 正在编辑的是平台预置助手（全平台共享单行）：名称/图标/用途/提示词随产品固定，只有配置项可改
  const editingPreset = ref(false)
  // 侧栏「最近保存」：列表接口带回的更新时间（新建时为空，不显示该卡）
  const editingUpdatedAt = ref('')
  const scopeMode = ref('all')
  // 编辑视图的运行方式：main=问答助手 / sub=可被委派。它只影响「哪些配置参与」与保存时写回 isSubagent。
  const runMode = ref('main')
  const advOpen = ref(false)
  const iconOpen = ref(false)
  const saving = ref(false)
  const disabledBusy = ref(false)
  const form = ref(blankAgentForm())

  /** 身份字段锁定：内置「问渠」与平台预置行的名称/图标/用途/提示词随产品固定 */
  const identityLocked = computed(() => form.value.isBuiltin === 1 || editingPreset.value)
  // 运行方式：决定页面里哪些配置参与，以及保存时 isSubagent 怎么写。
  const runModeOptions = computed(() => [
    { label: '问答助手', value: 'main', disabled: editingPreset.value },
    { label: '可被委派', value: 'sub', disabled: form.value.isBuiltin === 1 }
  ])
  const runModeHint = computed(() => {
    if (editingPreset.value) return '平台预置助手的用途随产品固定：全平台一份，作为子智能体供主智能体委派。'
    if (runMode.value === 'sub') return '不能直接选用，只能被主智能体委派去查资料或办事。'
    return '对话页可直接选用；人设、资料与能力都按本页配置生效。'
  })
  const modeChip = computed(() => runMode.value === 'sub' ? '可被委派' : '')
  const onRunModeChange = v => {
    // 平台预置固定为子智能体；内置「问渠」固定为主智能体——即便分段控件被绕过也不让它改身份
    if (editingPreset.value) { runMode.value = 'sub'; form.value.isSubagent = 1; return }
    if (v === 'sub' && form.value.isBuiltin === 1) { runMode.value = 'main'; return }
    form.value.isSubagent = v === 'sub' ? 1 : 0
  }
  // 页头星标：已存在的非子智能体、且管理员才有「设为默认」能力（与列表卡片同一判据）
  const canShowStar = computed(() => {
    if (!editingId.value || !isAdmin.value || form.value.isSubagent || form.value.disabled === 1) return false
    const a = agents.value.find(x => String(x.id) === String(editingId.value))
    return !!a && !isPreset(a)
  })

  const { kbTagOptions, kbTagFetchFailed } = createKbTagWatch({ scopeMode, form })
  const { openCreate, openEdit, closeEdit, applyConfigDeepLink } = createEditor({
    route, router, agents, form, editing, editingId, editingPreset, editingUpdatedAt, scopeMode, runMode, advOpen, iconOpen
  })
  const { gateOpen, gateInfo, onGateConfirm, openEvalTab, save, buildSavePayload } = createSaveGate({
    form, editing, editingId, saving, scopeMode, runMode, reload, router
  })
  const { doToggleDisabled, toggleDisabled, onEnabledSwitch, doSetDefault } = createLifecycle({
    form, editing, editingId, disabledBusy, refreshAgentsQuiet, reloadSkills, reload
  })

  return {
    editing, editingId, editingPreset, editingUpdatedAt, scopeMode, runMode, advOpen, iconOpen,
    saving, disabledBusy, form, identityLocked, runModeOptions, runModeHint, modeChip, onRunModeChange,
    canShowStar, kbTagOptions, kbTagFetchFailed,
    openCreate, openEdit, closeEdit, save, gateOpen, gateInfo, onGateConfirm, openEvalTab,
    doToggleDisabled, toggleDisabled, onEnabledSwitch, doSetDefault, applyConfigDeepLink,
    buildSavePayload
  }
}
