// @ts-check
// 智能体页「可选项数据源」域（从 AgentsPage.vue 抽出）：工具名册、权限档位、全局默认值、
// 技能清单、MCP 服务、可委派子智能体，以及「跟随默认」文案所需的派生量。
//
// 抽出理由：约 250 行，全是「拉一份清单 + 把它变成下拉选项 + 点名叫出默认值」；
// 与列表筛选、表单保存、发布、拓扑都无关。它们失败时各自有重试入口，互不阻断。

import { ref, computed } from 'vue'
import {
  listAvailableSkills, getToolCatalog, getPermissionPresets, getAgentConfigDefaults
} from '../../api'

/** 审批三态的中文名（与 approvalOptions 同一份词表，档位建议值就是这个码） */
const APPROVAL_LABELS = { auto: '自动执行', ask: '执行前确认', off: '禁用' }
const SKILL_SOURCE_SUFFIX = { builtin: '（内置）', user: '（我的）' }

/**
 * @param {object} deps
 * @param {any} deps.form 编辑表单 ref（optionsOf / 档位文案要读当前值）
 * @param {any} deps.agents 智能体列表 ref（内置「问渠」收窄子智能体候选）
 */
export function useAgentOptions({ form, agents }) {
  // ==================== 工具名册（工具黑名单选项） ====================
  // 工具黑名单选项（名册全族，含检索/联网/产物/技能/清单/沙盒；外部 MCP 工具靠手输）
  const denyOptions = ref([])
  // 名册加载失败标记：拉不动时不能给一个空下拉就完事（用户会读成「平台就这些工具」）
  const toolCatalogError = ref(false)
  const loadToolCatalog = async () => {
    try {
      const r = await getToolCatalog()
      const list = (r && r.success && Array.isArray(r.data)) ? r.data : null
      if (!list) { toolCatalogError.value = true; return }
      toolCatalogError.value = false
      // 工具黑名单的选项=名册<b>全族</b>（族名做前缀：不同族可能有同名工具，裸英文名分不清）。
      // 外部 MCP 工具没有静态声明、进不了名册，所以控件用 tags 模式允许手输名字——
      // 后端保存时会逐个核对名字存在（认不出直接拒），手输错不会静默不生效。
      denyOptions.value = list.map(t => ({
        value: t.name,
        label: (t.familyLabel ? t.familyLabel + ' · ' : '') + (t.label || t.cardLabel || t.name)
      }))
    } catch (e) { toolCatalogError.value = true }
  }

  // ==================== 权限档位（/agent/permission-presets） ====================
  // 档位表由后端 PermissionPreset 下发，这里不抄第二份——抄了就等于界面上能选一个后端不给的档位
  // （表现是「选了不生效且没任何提示」）。
  const presetOptions = ref([])
  const presetError = ref(false)
  // 档位名册原样留着：下拉只吃 code/label，而「跟随档位」要点名这一档建议的审批值、
  // 「跟随平台默认」要点名平台默认是哪一档——那两列（approvalDefault / platformDefault）后端已下发
  const presetRaw = ref([])
  const loadPermissionPresets = async () => {
    try {
      const r = await getPermissionPresets()
      const list = (r && r.success && Array.isArray(r.data)) ? r.data : null
      if (!list) { presetError.value = true; return }
      presetError.value = false
      presetRaw.value = list
      presetOptions.value = list.map(p => ({
        value: p.code,
        label: p.label,
        title: p.summary
      }))
    } catch (e) { presetError.value = true }
  }
  /** 当前生效的档位（没选就是平台默认档）对应的名册条目 */
  const effectivePreset = computed(() => {
    const code = form.value.permissionPreset || defaultPresetCode.value
    return presetRaw.value.find(p => p.code === code) || null
  })
  /** 平台默认档（后端在名册里标出，含配置项写错时的回落，前端不再抄一份判定） */
  const defaultPresetCode = computed(() => presetRaw.value.find(p => p.platformDefault)?.code || '')
  const defaultPresetLabel = computed(() => presetRaw.value.find(p => p.platformDefault)?.label || '')
  /** 留空即跟随平台默认档：点名是哪一档，用户不用去猜管理员把默认调成了什么 */
  const presetPlaceholder = computed(() =>
    '跟随平台默认' + (defaultPresetLabel.value ? `（${defaultPresetLabel.value}）` : ''))
  /** 「跟随档位」实际是什么：档位给了建议值就点名，常规档不给建议值=直接执行 */
  const approvalFollowLabel = computed(() => {
    const p = effectivePreset.value
    if (!p) return ''
    return APPROVAL_LABELS[p.approvalDefault] || '自动执行'
  })
  /**
   * 有副作用工具（沙盒/MCP）执行审批：''=跟随权限档位的建议值（默认）；其余为显式覆盖
   * 档位建议值是后端名册里的 approvalDefault（常规档不给建议值=直接执行），不在前端另写一份
   */
  const approvalOptions = computed(() => [
    { value: '', label: '跟随档位' + (approvalFollowLabel.value ? `（${approvalFollowLabel.value}）` : '') },
    { value: 'auto', label: '自动执行' },
    { value: 'ask', label: '执行前确认' },
    { value: 'off', label: '禁用' }
  ])
  // 当前选中的档位说明（后端下发的那句 summary，不在前端另写一份）
  const presetHint = () => {
    const p = presetOptions.value.find(x => x.value === form.value.permissionPreset)
    return p ? (p.title || '') : ''
  }

  // ==================== 全局默认值（/agent/config-defaults） ====================
  // 所有「跟随默认」的控件都要在触发器上点名它跟随的到底是什么值，避免界面只剩「跟随系统默认」五个字
  // ——要么猜，要么显式覆盖一份（覆盖一旦写下就不再跟随管理员后续调整）
  const agentDefaults = ref(/** @type {any} */ (null))
  const agentDefaultsError = ref(false)
  const loadAgentDefaults = async () => {
    try {
      const r = await getAgentConfigDefaults()
      if (!r || !r.success || !r.data) { agentDefaultsError.value = true; return }
      agentDefaults.value = r.data
      agentDefaultsError.value = false
    } catch (e) { agentDefaultsError.value = true }
  }

  // ==================== 技能清单 ====================
  const skillOptions = ref([])
  // 技能清单原样留着：「指定」下拉旁要给每条已选技能一个「看正文」的出口，靠这份数据取来源与停用态
  const skillRaw = ref([])
  const skillDoc = ref('')
  const applySkillList = list => {
    skillRaw.value = list
    const seen = new Set()
    skillOptions.value = list
      // 工作区技能随会话走，钉进智能体配置会留下一个换个会话就解析不出来的名字
      .filter(s => s.selectable !== false)
      .filter(s => {
        const v = s.ref || s.name
        if (seen.has(v)) return false
        seen.add(v)
        return true
      })
      .map(s => ({
        value: s.ref || s.name,
        label: s.name + (SKILL_SOURCE_SUFFIX[s.source] || ''),
        source: s.source
      }))
  }
  /** 停用/恢复之后就地重拉这份清单（不整页 reload：那会把正在编辑的表单所在的面板闪成加载态） */
  const reloadSkillOptions = () => listAvailableSkills()
    .then(r => { if (r && r.success && Array.isArray(r.data)) applySkillList(r.data) })
    .catch(() => {})
  /** 「指定」里存的是引用串（个人技能带 {uid}/ 前缀），取回裸名；条目按名字现取，快照会停在改动前那份 */
  const skillRefName = refStr => String(refStr || '').split(':').pop().split('/').pop()
  const openSkillDoc = refStr => { skillDoc.value = skillRefName(refStr) }
  const skillDocEntry = computed(() => skillRaw.value.find(s => s.name === skillDoc.value) || {})

  // ==================== MCP 服务 / 可委派子智能体 ====================
  const mcpOptions = ref([])
  // 发布弹窗「游客可用 MCP 工具」的候选池：只留已启用的 server（未启用的后端发布校验也不认）
  const myMcpServers = ref([])
  // 可委派的子智能体下拉（来自 /agent/sub，仅作为主智能体的委派候选，本身不参与对话）
  const subOptions = ref([])
  /** 工作流工具与可委派选项共用本页数据 */
  const OPTION_REFS = { skillOptions, mcpOptions }
  const applyMcpStatus = data => {
    mcpOptions.value = (data.servers || []).map(s => ({
      value: s.ref || s.name,
      label: s.name + (s.connected ? '' : '（未连接）'),
      scope: s.scope
    }))
    myMcpServers.value = (data.servers || [])
      .filter(s => s.enabled)
      .map(s => ({ name: s.name, connected: !!s.connected }))
  }
  const applySubAgents = list => {
    subOptions.value = list.map(s => ({ value: s.id, label: s.name }))
  }

  /**
   * 内置「问渠」是全租户共享行：只能引用平台内置资源。
   * 个人 MCP / 个人技能带归属人，写进共享行后其他成员用不了，属于假生效。
   */
  const optionsOf = c => {
    const all = OPTION_REFS[c.optionsKey]?.value || []
    if (form.value.isBuiltin !== 1) return all
    if (c.key === 'toolMcp') return all.filter(o => o.scope === 'platform')
    if (c.key === 'toolSkill') return all.filter(o => o.source === 'builtin')
    return all
  }
  /** 子智能体同理：内置问渠只列平台级（内置/平台预置）子智能体，个人子智能体不写进共享行 */
  const visibleSubOptions = computed(() => {
    if (form.value.isBuiltin !== 1) return subOptions.value
    const platformIds = new Set(agents.value
      .filter(a => a.isBuiltin === 1 || a.isBuiltin === true || a.createdBy === 'system')
      .map(a => a.id))
    return subOptions.value.filter(o => platformIds.has(o.value))
  })

  return {
    denyOptions, toolCatalogError, loadToolCatalog,
    presetOptions, presetError, presetRaw, loadPermissionPresets,
    defaultPresetLabel, presetPlaceholder, approvalOptions, presetHint,
    agentDefaults, agentDefaultsError, loadAgentDefaults,
    skillOptions, skillRaw, skillDoc, applySkillList, reloadSkillOptions,
    skillRefName, openSkillDoc, skillDocEntry,
    mcpOptions, myMcpServers, subOptions, applyMcpStatus, applySubAgents,
    optionsOf, visibleSubOptions
  }
}
