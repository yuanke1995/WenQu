// @ts-check
// 市场页的展示口径与静态表（从 MarketplacePage.vue 抽出）：类型页签与图标、排序项、MCP 安装四态、
// 版本号与日期格式化、卡片状态与主操作判定。
//
// 抽出理由：stateOf/actionOf 是「这一行该显示什么、能点什么」的唯一判定，
// 与列表加载、安装流程都无关；单独成文件才能一眼核对四态优先级。

import {
  ApiOutlined, BookOutlined, PartitionOutlined, RobotOutlined
} from '@ant-design/icons-vue'

export const TYPE_LABEL = { skill: '技能', agent: '应用模板', workflow: '工作流', mcp: 'MCP 服务' }
const TYPE_ICON = { skill: BookOutlined, agent: RobotOutlined, workflow: PartitionOutlined, mcp: ApiOutlined }

/** 类型页签（物品类型过滤）+ 「我安装的」+ 跨类型的「我的上架」 */
export const TYPE_TABS = [
  { key: 'skill', label: '技能' },
  { key: 'agent', label: '应用模板' },
  { key: 'workflow', label: '工作流' },
  { key: 'mcp', label: 'MCP 服务' }
]
export const TABS = [...TYPE_TABS.map(t => t.key), 'installed', 'mine']
export const SORT_OPTIONS = [
  { value: 'update_time', label: '最新' },
  { value: 'install_count', label: '最多安装' }
]
export const PAGE_SIZE = 24
export const SEARCH_PAGE_SIZE = 60
export const TAB_KEY = 'market_tab'

export const typeIcon = t => TYPE_ICON[t] || BookOutlined
export const tabLabel = t => (t === 'mine' ? '我的上架' : (t === 'installed' ? '我安装的' : (TYPE_LABEL[t] || '内容')))

/** 安装四态（与后端 mcpState 同口径；文案与优先级见 MarketService.enrichMcpViews） */
export const MCP_STATES = {
  installed: { label: '已在 MCP', cls: 'ok' },
  name_conflict: { label: '同名已存在', cls: 'warn' },
  quota_full: { label: '已达上限', cls: 'warn' },
  broken: { label: '目录信息异常', cls: 'warn' }
}

export const fmtDate = v => {
  const d = new Date(v)
  if (Number.isNaN(d.getTime())) return ''
  const p = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
}

/** 版本号展示：统一 v 前缀（裸数字夹在 meta 行里读不出来是版本）；已带 v 的不重复加 */
export const fmtVersion = v => {
  const s = (v || '').trim()
  if (!s) return ''
  return /^v/i.test(s) ? s : 'v' + s
}

/** 卡片元信息里的版本：已装看已装版本，有更新看区间，未装看市场版本 */
export const versionLabel = it => {
  const cur = fmtVersion(it.version)
  const ins = fmtVersion(it.installedVersion)
  if (it.hasUpdate) return ins ? `已装 ${ins} → ${cur}` : cur
  if (it.installed) return ins ? `已装 ${ins}` : ''
  return cur
}

/** fork 类物品（应用模板/工作流）的卡片主操作文案：装新版 > 安装 > 再装一份 */
export const copyLabel = it => (it.hasUpdate ? '装新版' : (it.installed ? '再装一份' : '安装'))
/** 详情弹窗安装按钮文案（技能有覆盖语义，fork 类没有） */
export const installLabel = it => it.itemType === 'skill'
  ? (it.hasUpdate ? '更新' : (it.installed ? '覆盖重装' : '安装'))
  : copyLabel(it)

/** 卡片状态：只出现一次；MCP 的更新语义不可用，因此不展示「有更新」 */
export function stateOf(it, tab) {
  if (!it || !it.itemType) return null
  if (it.itemType === 'mcp') {
    if (it.online === false) return { label: '已下架', cls: 'warn' }
    const meta = MCP_STATES[it.mcpState]
    return meta ? { label: meta.label, cls: meta.cls } : null
  }
  // 我安装的：下架优先，其次有更新/已是最新（与浏览页签的「已安装」区分）
  if (tab === 'installed') {
    if (it.online === false) return { label: '作者已下架', cls: 'warn' }
    if (it.hasUpdate) return { label: '有更新', cls: 'update' }
    return { label: '已是最新', cls: 'ok' }
  }
  if (it.mine) {
    if (it.online === false) return { label: '已下架', cls: 'warn' }
    if (tab === 'mine') return { label: '已上架', cls: 'ok' }
  }
  if (it.hasUpdate) return { label: '有更新', cls: 'update' }
  if (it.installed) return { label: '已安装', cls: 'ok' }
  return null
}

/**
 * 非作者的唯一主操作；返回 {label, run, disabled} 或 {label, text:true}。
 * 依赖由调用方注入（busy/安装动作/跳转），本函数保持纯判定。
 * @param {any} it
 * @param {object} deps
 */
export function actionOfOf(it, deps) {
  const { tab, mcpQuota, busy, doInstall, install, installCopy, openUpdate, goMcpPanel } = deps
  if (!it) return null
  // 我的上架/浏览页签里的自有条目走管理动作；「我安装的」里自装的内容仍要能看更新说明
  if (it.mine && tab !== 'installed') return null
  if (it.itemType === 'mcp') {
    if (it.online === false) return null
    if (it.mcpState === 'installed') return { label: '去 MCP 页', run: goMcpPanel }
    if (it.mcpState === 'name_conflict') return { label: '去 MCP 页处理', run: goMcpPanel }
    if (it.mcpState === 'quota_full') return { label: `已达上限（${mcpQuota.used}/${mcpQuota.max}）`, text: true }
    if (it.mcpState === 'broken') return { label: '目录信息异常', text: true }
    return { label: busy(it.id) ? '安装中…' : '安装', run: () => doInstall(it, false), disabled: busy(it.id) }
  }
  // 已下架：装过的人可以回看详情，但不能更新/再装
  if (it.online === false) return null
  // 有更新统一先看说明：技能是覆盖，应用模板/工作流是新增副本，按钮文案相同、后果不同
  if (it.hasUpdate) return { label: '更新说明', run: () => openUpdate(it) }
  if (it.itemType === 'skill') {
    if (!it.installed) return { label: busy(it.id) ? '安装中…' : '安装', run: () => install(it, false), disabled: busy(it.id) }
    return null
  }
  if (tab === 'installed') return null
  return { label: busy(it.id) ? '安装中…' : copyLabel(it), run: () => installCopy(it), disabled: busy(it.id) }
}

export const errText = e => (e && e.message) || String(e)

/** 30 根柱子的相对高度（2-16px）：没有数据的日期留最矮一根，不画成 0 */
export const barHeight = (count, s) => {
  const series = (s && s.series) || []
  const max = Math.max(1, ...series.map(p => Number(p.count) || 0))
  return Math.max(2, Math.round((Number(count) || 0) / max * 16)) + 'px'
}
export const initialOf = name => {
  const s = (name || '').trim()
  return s ? s.slice(0, 1).toUpperCase() : '?'
}
