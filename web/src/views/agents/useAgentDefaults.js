// @ts-check
// 智能体「生效摘要与跟随默认值」域（从 AgentsPage.vue 抽出）：把每个「跟随默认」点名成具体值，
// 以及右侧「生效摘要」四行与覆盖计数。
//
// 抽出理由：约 160 行，只关心「这个控件实际生效的是什么值、与系统默认差几处」；
// 与列表、保存、发布无关。摊在 2800 行 SFC 里时，改一条摘要口径要在模板与十处 computed 之间翻找。

import { computed } from 'vue'
import { CAPS } from './agentCaps'
import { fmtTime } from '../../agents/agentBasics'

/**
 * @param {object} deps
 * @param {any} deps.agentDefaults 全局默认值扁平表 ref（/agent/config-defaults）
 * @param {any} deps.form 编辑表单 ref
 * @param {any} deps.scopeMode 资料范围模式 ref
 * @param {any} deps.runMode 运行方式 ref
 * @param {any} deps.editingUpdatedAt 最近保存时间 ref
 * @param {any} deps.presetOptions 权限档位下拉 ref
 * @param {any} deps.approvalOptions 审批三态下拉 ref
 * @param {any} deps.defaultPresetLabel 平台默认档名 computed
 */
export function useAgentDefaults(deps) {
  const { agentDefaults, form, scopeMode, runMode, editingUpdatedAt, presetOptions, approvalOptions, defaultPresetLabel } = deps

  /**
   * 取某个全局键的当前值。
   * 端点下发的是「配置键 → 值」的扁平表，所以路径按 '.' 拼接后直接取
   * （['tool','enabled'] → `tool.enabled`）——与配置项在后端的键名逐字一致，不再有两套寻址形状。
   */
  const rawOf = path => {
    if (!agentDefaults.value || !Array.isArray(path) || !path.length) return undefined
    const flat = agentDefaults.value[path.join('.')]
    return flat === undefined ? undefined : String(flat)
  }
  const isOn = path => rawOf(path) === 'true'
  /**
   * 单轮工具步数上限的当前全局值（'' = 没拿到）。
   * 拿不到时不能回落到种子值 15——管理员把它调成 50 之后，placeholder 说「跟随全局（15）」
   * 就是当着用户的面谎报，而这一格的表现是"步数到 15 就停"这种要回头查半天的坑。
   */
  const globalMaxToolSteps = computed(() => {
    const v = rawOf(['agent', 'maxToolSteps'])
    if (v === undefined || v === null || v === '') return ''
    const n = Number(v)
    return Number.isFinite(n) ? n : ''
  })
  /** 步数选框的占位文案：拿得到值就点名，拿不到就只说跟随系统默认 */
  const maxToolStepsPh = computed(() =>
    globalMaxToolSteps.value === '' ? '跟随系统默认' : `跟随系统默认（${globalMaxToolSteps.value}）`)
  /**
   * 能力行的「全局开/关」提示。
   * 拿不到默认值（端点失败）→ 返回空串，模板据此不显示该提示；
   * 之前无条件回落到 isOn()=false 会显示成「关闭」，与真实全局状态相反。
   */
  const globalText = c => {
    if (!agentDefaults.value) return ''
    if (c.gate && !isOn(c.gate)) return '关闭（工具总开关未开）'
    // 无独立全局开关的能力（技能 / MCP：内容归个人，只受工具总闸制约）
    if (!c.path) return '开启'
    const v = rawOf(c.path)
    if (v === undefined || v === null || v === '') return ''
    return isOn(c.path) ? '开启' : '关闭'
  }
  /** 分段控件的「跟随系统」段小字：开关型点名默认在哪一侧；多实例不点名（见 capSegItems 注释） */
  const globalSuffix = c => {
    if (c.kind === 'list') return ''
    const t = globalText(c)
    return t ? '（' + (t.startsWith('关闭') ? '关' : '开') + '）' : ''
  }

  /** 能力当前状态：开关型看三态值，多实例看模式（'1'/'pick'=开，'0'/'none'=关，其余=跟随全局） */
  const capState = c => (c.kind === 'switch' ? form.value[c.key] : form.value[c.modeKey])
  const capOn = c => { const v = capState(c); return v === '1' || v === 'pick' }
  const capOff = c => { const v = capState(c); return v === '0' || v === 'none' }
  /**
   * 开关型能力「跟随系统」的取值（'1'/'0'；'' = 默认值没拿到，端点失败或无此配置键）。
   * 与能力行「跟随系统」段的小字同口径（globalText 为唯一来源），保证徽标和它旁边写的默认值不自相矛盾。
   */
  const capFollowTri = c => {
    const t = globalText(c)
    if (!t) return ''
    return t.startsWith('关闭') ? '0' : '1'
  }
  /**
   * 是否与系统默认不同：比生效值，不比「库里有没有显式值」。
   * 显式 1 而系统默认也是开 = 同一结果，不算不同；默认值拿不到时退回「显式即算」，
   * 宁可多报一处，也不能把真覆盖漏掉。多实例能力没有可比的单一全局值（跟随=全挂/全部技能），
   * 指定与不使用都算显式收窄。
   */
  const capOverridden = c => {
    const v = capState(c)
    if (c.kind !== 'switch') return capOn(c) || capOff(c)
    if (v !== '1' && v !== '0') return false
    const d = capFollowTri(c)
    return !d || d !== v
  }
  /** 多实例能力是否处于「指定」模式（决定要不要展开具体项多选） */
  const needsPick = c => c.kind === 'list' && form.value[c.modeKey] === 'pick'
  /** 能力行的状态控件：开关型写三态列，多实例写模式列 */
  const setCapState = (c, v) => {
    if (c.kind === 'switch') form.value[c.key] = v
    else form.value[c.modeKey] = v
  }
  const capsOverriddenCount = computed(() => CAPS.filter(c => capOverridden(c)).length + (form.value.goalEnabled === 0 ? 1 : 0))

  const recentSavedText = computed(() => {
    const t = fmtTime(editingUpdatedAt.value)
    return t ? t.slice(0, 16) : '尚未保存'
  })
  const summaryScope = computed(() => {
    if (form.value.isBuiltin === 1) return '「问渠」知识库'
    if (scopeMode.value === 'none') return '不使用知识库'
    if (scopeMode.value !== 'pick') return '全部知识库'
    const n = (form.value.knowledgeBaseIds || []).length
    return n ? `指定 ${n} 个知识库` : '未选知识库'
  })
  /** 能力摘要只列与系统默认不同的项（与徽标同一判据）；没有任何差异时说明其余跟随全局 */
  const summaryCapsList = computed(() => {
    const goal = form.value.goalEnabled === 0 ? '目标模式关闭' : '目标模式'
    const parts = []
    for (const c of CAPS) {
      if (!capOverridden(c)) continue
      if (capOn(c)) {
        if (c.kind === 'list' && form.value[c.modeKey] === 'pick') {
          const n = (form.value[c.listKey] || []).length
          // 「指定」但一项没选，保存时会按「不使用」落库，摘要里不能算开启
          if (!n) continue
          parts.push(`${c.label}（${n} 个）`)
        } else parts.push(c.label)
      } else if (capOff(c)) {
        parts.push(`${c.label} 关闭`)
      }
    }
    if (!parts.length) return `${goal} · 其余跟随系统默认`
    return [goal, ...parts].join(' · ')
  })
  const presetLabelOf = () => {
    if (!form.value.permissionPreset) return defaultPresetLabel.value ? `平台默认档（${defaultPresetLabel.value}）` : '平台默认档'
    return presetOptions.value.find(x => x.value === form.value.permissionPreset)?.label || form.value.permissionPreset
  }
  const approvalLabelOf = () => {
    const v = form.value.toolApprovalMode || ''
    return approvalOptions.value.find(x => x.value === v)?.label || '跟随档位'
  }
  const summaryExecution = computed(() => `${presetLabelOf()} · ${approvalLabelOf()}`)
  const summaryDelegation = computed(() => {
    if (runMode.value === 'sub') return '被委派：跑完整问答，能办事'
    const n = (form.value.subAgentIds || []).length
    return n ? `${n} 个子智能体` : '不派遣'
  })
  /** 高级设置的覆盖数（与右侧摘要同口径：记忆域/轮终回调历史上不计入差异数，维持不变） */
  const advOverriddenCount = computed(() => {
    let n = 0
    if (form.value.qpRerank !== 'inherit') n++
    if (form.value.permissionPreset) n++
    if (form.value.toolApprovalMode) n++
    if ((form.value.toolDeny || []).length) n++
    if (form.value.maxToolSteps != null && form.value.maxToolSteps !== '') n++
    if (runMode.value === 'main' && (form.value.subAgentIds || []).length) n++
    return n
  })
  /** 与系统默认不同的显式覆盖数：能力 + 高级设置（不含资料范围/提示词等本页主配置） */
  const overrideCount = computed(() => capsOverriddenCount.value + advOverriddenCount.value)

  return {
    rawOf, isOn, globalMaxToolSteps, maxToolStepsPh, globalText, globalSuffix,
    capState, capOn, capOff, capFollowTri, capOverridden, needsPick, setCapState,
    capsOverriddenCount, recentSavedText, summaryScope, summaryCapsList,
    summaryExecution, summaryDelegation, advOverriddenCount, overrideCount
  }
}
