// @ts-check
// 智能体「列表视图模型」域（从 AgentsPage.vue 抽出）：类型筛选、搜索、排序、分组，
// 以及卡片 meta 行（资料范围 / 能力摘要 / 委派关系 / 更新时间 / 发布点）。
//
// 抽出理由：约 170 行，只关心「这份列表怎么筛、怎么排、卡片上写什么」；
// 与配置表单、保存、发布无关。摊在 2800 行 SFC 里时，改一条摘要口径要在模板与十几处函数之间翻找。

import { ref, computed } from 'vue'
import { CAPS } from './agentCaps'
import { isDefault, isDisabledAgent, isBuiltin, isPreset, isSub, splitList } from '../../agents/agentBasics'

export const FILTERS = [
  { key: 'all', label: '全部' },
  { key: 'main', label: '主智能体' },
  { key: 'sub', label: '子智能体' },
  { key: 'builtin', label: '内置' }
]

/** 相对时间：卡片只回答「多久没动过」，精确时刻在 title 悬浮里 */
const fmtAgo = t => {
  if (!t) return ''
  const d = new Date(String(t).replace(' ', 'T'))
  if (Number.isNaN(d.getTime())) return ''
  const s = (Date.now() - d.getTime()) / 1000
  if (s < 60) return '刚刚'
  if (s < 3600) return `${Math.floor(s / 60)} 分钟前`
  if (s < 86400) return `${Math.floor(s / 3600)} 小时前`
  if (s < 86400 * 30) return `${Math.floor(s / 86400)} 天前`
  if (s < 86400 * 365) return `${Math.floor(s / (86400 * 30))} 个月前`
  return `${Math.floor(s / (86400 * 365))} 年前`
}

/**
 * @param {object} deps
 * @param {any} deps.agents 智能体列表 ref
 * @param {any} deps.kbOptions 知识库下拉 ref（搜索时按库名匹配）
 * @param {any} deps.isAdmin 是否管理员 ref（「设为默认」入口判据）
 */
export function useAgentListModel({ agents, kbOptions, isAdmin }) {
  const keyword = ref('')
  const filter = ref('all')
  const sortBy = ref('updated')

  const matchFilter = a => filter.value === 'all'
    || (filter.value === 'main' && !isSub(a))
    || (filter.value === 'sub' && isSub(a))
    || (filter.value === 'builtin' && (isBuiltin(a) || isPreset(a)))

  const scopeText = a => {
    // 内置「问渠」：固定检索使用者的默认库「问渠」＋官方使用手册库（默认库每人一个，运行时按使用者解析，无静态绑定）
    if (isBuiltin(a)) return '「问渠」知识库＋使用手册'
    if (a.knowledgeDisabled === 1 || a.knowledgeDisabled === true) return '不使用知识库'
    const n = String(a.knowledgeBaseIds || '').split(',').filter(Boolean).length
    if (!n) return '全部知识库'
    return n === 1 ? '限 1 个知识库' : `限 ${n} 个知识库`
  }

  /**
   * 能力摘要：只列显式开启的项（跟随系统的不占位置）；MCP 与技能给数量。
   * 一项都没有覆盖时明说「能力跟随系统」——空白会被读成「没能力」，而不是「全跟随」。
   */
  const capSummaryParts = a => {
    const parts = []
    for (const c of CAPS) {
      if (a[c.key] !== 1) continue
      if (c.key === 'toolMcp') {
        const n = splitList(a.mcps).length
        if (n) parts.push(`MCP ${n}`)
      } else if (c.key === 'toolSkill') {
        const n = splitList(a.skills).length
        if (n) parts.push(`技能 ${n}`)
      } else parts.push(c.label)
    }
    if (a.goalEnabled === 0) parts.push('深度执行关')
    return parts
  }
  const capSummary = a => {
    const parts = capSummaryParts(a)
    if (!parts.length) return '能力跟随系统'
    return parts.length > 3 ? parts.slice(0, 3).join(' · ') + ` 等 ${parts.length} 项` : parts.join(' · ')
  }
  const capSummaryTitle = a => {
    const parts = capSummaryParts(a)
    return parts.length ? '显式开启的能力：' + parts.join('、') : '能力全部跟随系统默认'
  }

  /** 委派关系外显：主卡说委派了几个，子卡说被谁委派（数据来自已加载列表，与拓扑视图同源） */
  const parentsMap = computed(() => {
    const map = {}
    for (const m of agents.value) {
      if (isSub(m)) continue
      for (const sid of splitList(m.subAgentIds)) (map[String(sid)] = map[String(sid)] || []).push(m.name || m.id)
    }
    return map
  })
  const delegText = a => {
    if (isSub(a)) {
      const ps = parentsMap.value[String(a.id)] || []
      if (!ps.length) return '暂无人委派'
      return ps.length === 1 ? `被「${ps[0]}」委派` : `被「${ps[0]}」等 ${ps.length} 位委派`
    }
    const n = splitList(a.subAgentIds).length
    return n ? `委派 ${n} 个子智能体` : ''
  }
  const updatedAgo = a => {
    const r = fmtAgo(a.updateTime || a.createTime)
    return r ? `${r}更新` : ''
  }
  /** 状态点只给「发布与否在自己手里」的卡片：子智能体不参与直接对话，发布语义不适用 */
  // 平台预置不支持公开发布，不显示发布状态点（灰点会被读成「还没发，可以发」）
  const showPubDot = a => a.manageable && !isSub(a) && !isPreset(a) && !isDisabledAgent(a)
  const canSetDefault = a => !isSub(a) && !isDefault(a) && isAdmin.value && !isPreset(a) && !isDisabledAgent(a)

  // 搜索覆盖卡片上能看到的一切维度：名称、描述、能力摘要、资料范围、工作流名、MCP/技能/知识库名
  const matchKw = a => {
    const kw = keyword.value.trim().toLowerCase()
    if (!kw) return true
    if (String(a.name || '').toLowerCase().includes(kw) || String(a.description || '').toLowerCase().includes(kw)) return true
    const hay = [
      capSummary(a), scopeText(a),
      ...splitList(a.mcps).map(r => String(r).split('/').pop()),
      ...splitList(a.skills).map(r => String(r).split('/').pop()),
      ...splitList(a.knowledgeBaseIds).map(id => kbOptions.value.find(k => String(k.value) === String(id))?.label || '')
    ].join(' ').toLowerCase()
    return hay.includes(kw)
  }

  /** 分段上的计数按全量算（不随搜索缩水）：它是「这类有几个」的清点，不是搜索结果统计 */
  const typeCounts = computed(() => ({
    all: agents.value.length,
    main: agents.value.filter(a => !isSub(a)).length,
    sub: agents.value.filter(a => isSub(a)).length,
    builtin: agents.value.filter(a => isBuiltin(a) || isPreset(a)).length
  }))
  const sortAgents = list => {
    const arr = list.slice()
    if (sortBy.value === 'name') arr.sort((x, y) => String(x.name || '').localeCompare(String(y.name || ''), 'zh'))
    else arr.sort((x, y) => String(y.updateTime || y.createTime || '').localeCompare(String(x.updateTime || x.createTime || '')))
    return arr
  }
  /**
   * 列表分组：主智能体一组，子智能体单独一组，互不混排。
   * 类型筛选 + 搜索同时作用于所有组，过滤后为空的组不显示。
   */
  const sections = computed(() => {
    const pool = agents.value.filter(a => matchFilter(a) && matchKw(a))
    const secs = []
    const mains = sortAgents(pool.filter(a => !isSub(a)))
    if (mains.length) secs.push({ key: 'main', title: '主智能体', hint: '', members: mains })
    const subs = sortAgents(pool.filter(isSub))
    if (subs.length) secs.push({ key: 'sub', title: '子智能体', hint: '', members: subs })
    return secs
  })

  return {
    FILTERS, keyword, filter, sortBy,
    scopeText, capSummary, capSummaryTitle, delegText, updatedAgo, showPubDot, canSetDefault,
    typeCounts, sections
  }
}
