// @ts-check
// 检索评估（新版资源型端点：总览 / 评估集 / 运行）
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request } from './http.js'

// ==================== 检索评估（新版资源型端点） ====================
/** 总览：健康度、最近运行、趋势、待处理题、评估集质量、自动体检与灰度应用状态 */
export const getEvalOverview = scopeKbId =>
  request('/eval/overview' + (scopeKbId ? `?scopeKbId=${encodeURIComponent(scopeKbId)}` : ''))

/** 评估集历史版本 */
export const listEvalSets = () => request('/eval/sets')

/** 用例列表：filter=all|miss|low|stale|unverified|verified|disabled，keyword 搜索问题/期望块标题 */
/** @param {{ setId?: string, scopeKbId?: string, filter?: string, keyword?: string, page?: number, size?: number }} [filter] */
export const getEvalCases = ({ setId, scopeKbId, filter = 'all', keyword = '', page = 1, size = 20 } = {}) => {
  const qs = new URLSearchParams({ filter, keyword, page: String(page), size: String(size) })
  if (setId) qs.set('setId', setId)
  if (scopeKbId) qs.set('scopeKbId', scopeKbId)
  return request('/eval/cases?' + qs.toString())
}

export const createEvalCase = body =>
  request('/eval/cases', { method: 'POST', body: JSON.stringify(body) })

export const updateEvalCase = (id, body) =>
  request(`/eval/cases/${encodeURIComponent(id)}`, { method: 'PATCH', body: JSON.stringify(body) })

export const deleteEvalCase = id =>
  request(`/eval/cases/${encodeURIComponent(id)}`, { method: 'DELETE' })

/** @param {{setId?: string, scopeKbId?: string, cases: any[]}} body */
export const importEvalCases = ({ setId, scopeKbId, cases }) =>
  request('/eval/cases/import', { method: 'POST', body: JSON.stringify({ setId, scopeKbId, cases }) })

export const exportEvalCases = setId =>
  request('/eval/cases/export' + (setId ? `?setId=${encodeURIComponent(setId)}` : ''))

/** 启动异步实验：body={setId?,caseIds?,groups,kList,includeJudge}，返回 runId 后轮询 getEvalRun */
export const startEvalRun = body =>
  request('/eval/runs', { method: 'POST', body: JSON.stringify(body), timeout: 60000 })

export const listEvalRuns = (page = 1, size = 20, setId) => {
  const qs = new URLSearchParams({ page: String(page), size: String(size) })
  if (setId) qs.set('setId', setId)
  return request('/eval/runs?' + qs.toString())
}

export const getEvalRun = id => request(`/eval/runs/${encodeURIComponent(id)}`)

export const getEvalRunResults = (id, group, page = 1, size = 100) => {
  const qs = new URLSearchParams({ page: String(page), size: String(size) })
  if (group) qs.set('group', group)
  return request(`/eval/runs/${encodeURIComponent(id)}/results?` + qs.toString())
}

export const cancelEvalRun = id =>
  request(`/eval/runs/${encodeURIComponent(id)}/cancel`, { method: 'POST' })

export const setEvalBaseline = id =>
  request(`/eval/runs/${encodeURIComponent(id)}/baseline`, { method: 'POST' })

export const compareEvalRuns = (id, base, group) => {
  const qs = new URLSearchParams({ base })
  if (group) qs.set('group', group)
  return request(`/eval/runs/${encodeURIComponent(id)}/compare?` + qs.toString())
}

/** 人工豁免门禁：仅对 blocked 运行生效，reason 会留痕 */
export const exemptEvalGate = (id, reason) =>
  request(`/eval/runs/${encodeURIComponent(id)}/gate/exempt`, {
    method: 'POST',
    body: JSON.stringify({ reason })
  })

export const exportEvalRun = (id, format = 'csv') =>
  request(`/eval/runs/${encodeURIComponent(id)}/export?format=${encodeURIComponent(format)}`)

// ==================== 标签治理（P3-5） ====================
/** 最近一次月度治理扫描；无记录时 status=none */
export const getEvalGovernanceLatest = scopeKbId =>
  request('/eval/governance/latest' + (scopeKbId ? `?scopeKbId=${encodeURIComponent(scopeKbId)}` : ''))

/** 立即扫描失效 gold / 弱监督未确认 / 无答案误答；scopeKbId 为空表示全部评估集 */
export const scanEvalGovernance = scopeKbId =>
  request('/eval/governance/scan', {
    method: 'POST',
    body: JSON.stringify({ scopeKbId: scopeKbId || null }),
    timeout: 120000
  })

// ==================== 失败样本回归（P3-6） ====================
/** 预览一次运行里的失败样本：将新建 / 补回归标 / 已在回归集 / 需修复 */
export const previewEvalRegression = body =>
  request('/eval/regression/preview', { method: 'POST', body: JSON.stringify(body) })

/** 把失败样本纳入回归集：同问题只补「回归」标签，缺失时按快照新建 */
export const createEvalRegression = body =>
  request('/eval/regression/cases', { method: 'POST', body: JSON.stringify(body), timeout: 60000 })
