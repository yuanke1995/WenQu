// @ts-check
// MCP 外部工具（个人资产）、执行 Trace 与采样池（运营闭环）
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request } from './http.js'

// ==================== MCP 外部工具（个人资产：每人管自己登记的 Server） ====================
/** retryBroken=true：先对未连上的服务补一次重连再出列表（MCP 页点「刷新」用）；
 *  verifyOnline=true：对已连接服务做在线校验（远程 listTools，慢）——只有 MCP 管理页要"此刻真实状态"
 *  时才传；只需要服务清单/最近状态的调用方（如智能体页填充下拉）别传，否则页面加载会被远程 MCP
 *  的握手延迟拖住（context7 单请求 1~3.5s+，远端挂起要吃满 60s 超时）。默认后端只读本地已知状态 */
export const getMcpStatus = (retry, verifyOnline, withTools) => {
  const qs = []
  if (retry) qs.push('retryBroken=true')
  if (verifyOnline) qs.push('verifyOnline=true')
  // withTools：只补工具清单不校验状态（工作流画布 mcp 节点要列工具；纯本地档 tools 恒为空）
  if (withTools) qs.push('withTools=true')
  return request('/mcp/status' + (qs.length ? '?' + qs.join('&') : ''))
}

export const reloadMcp = () => request('/mcp/reload', { method: 'POST' })

/** 测试连接：headers 传 undefined = 不带（编辑态用 serverId 让后端取已保存凭据）；传 {} = 明确不带凭据；
 *  merge = {removedHeaderKeys} 时走逐键合并（headers 值空沿用已存值），由服务端合并后测试 */
export const probeMcp = (url, type, headers, serverId, merge) => {
  const body = { url, type }
  if (headers !== undefined) body.headers = headers
  if (serverId) body.serverId = serverId
  if (merge) { body.mergeHeaders = true; body.removedHeaderKeys = merge.removedHeaderKeys || [] }
  return request('/mcp/probe', { method: 'POST', body: JSON.stringify(body) })
}

export const addMcpServer = body => request('/mcp/servers', { method: 'POST', body: JSON.stringify(body) })

export const updateMcpServer = (id, body) => request('/mcp/servers/' + id, { method: 'PUT', body: JSON.stringify(body) })

/** 批量导入：一次校验、只重连一次；返回 {added:[{id,name}], skipped:[{name,reason}]} */
export const importMcpServers = servers =>
  request('/mcp/servers/import', { method: 'POST', body: JSON.stringify({ servers }) })

export const setMcpServerEnabled = (id, enabled) =>
  request(`/mcp/servers/${id}/enabled`, { method: 'POST', body: JSON.stringify({ enabled }) })

/** 手工起工具中文名（label 传空串 = 恢复展示原名）；返回 {tool, label} */
export const setMcpToolLabel = (id, tool, label) =>
  request(`/mcp/servers/${id}/tool-label`, { method: 'PUT', body: JSON.stringify({ tool, label }) })

export const deleteMcpServer = id => request('/mcp/servers/' + id, { method: 'DELETE' })

/** 单个服务重连（卡片「重连」按钮）：只重连这一个，其余连接不受影响 */
export const reconnectMcpServer = id => request('/mcp/servers/' + id + '/reconnect', { method: 'POST' })

// 批量（只碰自己的）：返回 {succeeded:[id], failed:[{id,name,error}]}；改完连接池统一重建
export const batchDeleteMcpServers = ids =>
  request('/mcp/servers/batch-delete', { method: 'POST', body: JSON.stringify({ ids }) })

export const batchSetMcpServersEnabled = (ids, enabled) =>
  request('/mcp/servers/batch-enabled', { method: 'POST', body: JSON.stringify({ ids, enabled }) })

/** 工具入参 schema（试调用右侧参数说明）；服务未连接/工具不存在会抛错 */
export const getMcpToolSchema = (id, tool) =>
  request(`/mcp/servers/${id}/tools/${encodeURIComponent(tool)}/schema`, { timeout: 65000 })

/** 工具试调用：真实执行一次（审计照落）；返回 {ok, resultText|error, durationMs} */
export const invokeMcpTool = (id, tool, args) =>
  request(`/mcp/servers/${id}/tools/${encodeURIComponent(tool)}/invoke`, {
    method: 'POST', body: JSON.stringify({ args }), timeout: 65000
  })

/** 个人近 N 天出站调用统计（1..30，默认 7） */
export const getMcpSelfStats = (days = 7) => request(`/mcp/stats/self?days=${days}`)

/** @typedef {{ channel?: string, tool?: string, success?: string | boolean, page?: number, size?: number }} McpAuditFilter */
/** @typedef {{ taskName?: string, success?: string | boolean, page?: number, size?: number }} ScheduleRunFilter */
/** @typedef {{ kind?: string, page?: number, size?: number, keyword?: string, hasCitation?: string | boolean, rating?: string | number, days?: number, agentId?: string }} TraceListFilter */
/** @typedef {{ status?: string, page?: number, size?: number }} TracePoolFilter */
/** MCP 调用审计（仅管理员）：外部客户端调用 /ai/mcp 端点的每次工具执行 */
/** @param {McpAuditFilter} [filter] */
export const getMcpAuditLogs = ({ channel, tool, success, page, size } = {}) => {
  const q = new URLSearchParams()
  if (channel) q.set('channel', channel)
  if (tool) q.set('tool', tool)
  if (success !== undefined && success !== null && success !== '') q.set('success', String(success))
  q.set('page', String(page || 1))
  q.set('size', String(size || 20))
  return request('/mcp/audit/logs?' + q.toString())
}

export const getMcpAuditSummary = () => request('/mcp/audit/summary')

/** 定时任务管理（仅管理员，设置页·定时任务）：ScheduleCenter 运行快照 / 手动触发 / 执行日志 */
export const getScheduleTasks = () => request('/schedule/tasks')

export const triggerScheduleTask = name =>
  request('/schedule/tasks/trigger', { method: 'POST', body: JSON.stringify({ name }) })

/** @param {ScheduleRunFilter} [filter] */
export const getScheduleRuns = ({ taskName, success, page, size } = {}) => {
  const q = new URLSearchParams()
  if (taskName) q.set('taskName', taskName)
  if (success !== undefined && success !== null && success !== '') q.set('success', String(success))
  q.set('page', String(page || 1))
  q.set('size', String(size || 20))
  return request('/schedule/runs?' + q.toString())
}

export const clearScheduleRuns = () => request('/schedule/runs', { method: 'DELETE' })

// ---------- 执行 Trace 与采样池（运营闭环；管理员） ----------
/** @param {TraceListFilter} [filter] */
export const listTraces = ({ kind, page, size, keyword, hasCitation, rating, days, agentId } = {}) => {
  const q = new URLSearchParams()
  if (kind) q.set('kind', kind)
  if (keyword) q.set('keyword', keyword)
  if (hasCitation !== undefined && hasCitation !== null && hasCitation !== '') q.set('hasCitation', String(hasCitation))
  if (rating !== undefined && rating !== null && rating !== '') q.set('rating', String(rating))
  if (days !== undefined && days !== null) q.set('days', String(days))
  if (agentId) q.set('agentId', agentId)
  q.set('page', String(page || 1))
  q.set('size', String(size || 20))
  return request('/trace/list?' + q.toString())
}

export const getChatTrace = id => request(`/trace/chat/${id}`)

export const getWorkflowTrace = runId => request(`/trace/workflow/${runId}`)

/** @param {TracePoolFilter} [filter] */
export const listTracePool = ({ status, page, size } = {}) => {
  const q = new URLSearchParams()
  if (status) q.set('status', status)
  q.set('page', String(page || 1))
  q.set('size', String(size || 20))
  return request('/trace/pool?' + q.toString())
}

/** 标注并回流评测集：knowledgeIds = 期望命中的知识块（至少 1 个） */
export const labelTraceSample = (id, knowledgeIds, note) =>
  request(`/trace/pool/${id}/label`, { method: 'POST', body: JSON.stringify({ knowledgeIds, note: note || '' }) })

export const dismissTraceSample = id => request(`/trace/pool/${id}/dismiss`, { method: 'POST' })

export const runTraceSampling = () => request('/trace/sample/run', { method: 'POST' })

export const getTraceStats = () => request('/trace/stats')
