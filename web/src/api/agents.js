// @ts-check
// API 密钥（对外开放问答能力）、技能管理（用户自助安装/编辑/删除/停用）
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request, upload, saveBlob, authToken, BASE } from './http.js'

// ==================== API 密钥（对外开放问答能力） ====================
export const listApiKeys = () => request('/api-key/list')

export const createApiKey = body => request('/api-key', { method: 'POST', body: JSON.stringify(body) })

export const setApiKeyDisabled = (id, disabled) =>
  request(`/api-key/${id}/disabled`, { method: 'PUT', body: JSON.stringify({ disabled }) })

/** 授权 / 收回该 Key 访问平台级 MCP 入口（/ai/mcp）的资格 */
export const setApiKeyMcp = (id, mcpEnabled) =>
  request(`/api-key/${id}/mcp`, { method: 'PUT', body: JSON.stringify({ mcpEnabled }) })

/** 编辑 Key：用途名称与有效期（expireAt 传 'yyyy-MM-dd'，空串=长期有效）；Key 本身与发问身份不可改 */
export const updateApiKey = (id, body) =>
  request(`/api-key/${id}`, { method: 'PUT', body: JSON.stringify(body) })

/** 回显 Key 明文（列表「眼睛」/复制）：仅创建者，服务端每次落审计日志 */
export const revealApiKey = id => request(`/api-key/${id}/reveal`)

/** 轮换密钥：旧明文立即作废，返回新明文（只此一次）；归属/scope/有效期不变 */
export const rotateApiKey = id => request(`/api-key/${id}/rotate`, { method: 'POST' })

export const deleteApiKey = id => request(`/api-key/${id}`, { method: 'DELETE' })

/** scope 名册：全部合法 scope 与默认集（签发/编辑弹窗选项数据源） */
export const getApiKeyScopes = () => request('/api-key/scopes')

/** 接入漏斗（B5）：签发/首调率/7日留存/成功率/失败原因/端点热度，窗口 1–90 天 */
export const getApiKeyInsights = (days = 30) => request(`/api-key/insights?days=${days}`)

/** 设置 Key 能力范围（整组替换；空数组=恢复默认集） */
export const setApiKeyScopes = (id, scopes) =>
  request(`/api-key/${id}/scopes`, { method: 'PUT', body: JSON.stringify({ scopes }) })

// ==================== 智能体 Agent 配置（4.1：模型/知识库/工具/提示词） ====================
/** 对话页下拉：问答用户可读的精简列表（仅 id/name/description/model/isDefault） */
export const listAvailableAgents = () => request('/agent/available')

/** 可读助手名称表（含子智能体）：还原「本轮咨询了谁」的徽标用，非关键路径 */
export const listConsultableAgents = () => request('/agent/consultable')

/** 可用技能清单（只读）：内置 + 本人技能目录 +（带会话时）沙盒工作区技能。
 *  技能内容的写入已由框架的 skill_manage 工具承担，这里给的是「有哪些、哪条已停用」与下面的正文查看。 */
export const listAvailableSkills = sessionId =>
  request(`/skill/available${sessionId ? '?sessionId=' + encodeURIComponent(sessionId) : ''}`)

/** 技能正文（SKILL.md 全文）：与模型本轮吃到的那份同源；已停用的也查得到 */
export const getSkillContent = (name, sessionId) =>
  request(`/skill/content?name=${encodeURIComponent(name || '')}`
    + (sessionId ? '&sessionId=' + encodeURIComponent(sessionId) : ''))

// ---- 技能管理（用户自助安装 / 编辑 / 删除 / 个人停用）----
/** 管理清单：来源（我的/内置/工作区）、停用标记、可否编辑删除、体积/文件数 + 远程安装开关与安装限制 */
export const listSkills = () => request('/skill/list')

/** 详情：正文 + raw（用户自装技能的 SKILL.md 原文，编辑用）+ 附属文件清单 */
export const getSkillDetail = (name, sessionId) =>
  request(`/skill/detail?name=${encodeURIComponent(name || '')}`
    + (sessionId ? '&sessionId=' + encodeURIComponent(sessionId) : ''))

/** 新建技能（正文可只写 Markdown，frontmatter 由后端补） */
export const createSkill = body =>
  request('/skill', { method: 'POST', body: JSON.stringify(body) })

/** 编辑自己安装的技能（技能名不可改） */
export const updateSkill = (name, body) =>
  request(`/skill/${encodeURIComponent(name)}`, { method: 'PUT', body: JSON.stringify(body) })

export const deleteSkill = name =>
  request(`/skill/${encodeURIComponent(name)}`, { method: 'DELETE' })

/** 个人停用/启用：只影响自己；内置技能也能停，但不能被覆盖 */
export const setSkillDisabled = (name, disabled) =>
  request(`/skill/${encodeURIComponent(name)}/disabled`, {
    method: 'PUT', body: JSON.stringify({ disabled: !!disabled })
  })

/** 从 URL 安装（仅 SKILL.md 文本，来源域名白名单由管理员配置） */
export const installSkillFromUrl = body =>
  request('/skill/install', { method: 'POST', body: JSON.stringify(body) })

/** 上传 zip 安装：file + 可选 name / overwrite（multipart） */
export const installSkillZip = (file, opts = {}, onProgress) => {
  const fd = new FormData()
  fd.append('file', file)
  if (opts.name) fd.append('name', opts.name)
  fd.append('overwrite', opts.overwrite ? 'true' : 'false')
  return upload('/skill/install/zip', fd, onProgress)
}

/** 用户自装技能目录下的文本文件（references/scripts 预览） */
export const getSkillFile = (name, path) =>
  request(`/skill/file?name=${encodeURIComponent(name || '')}&path=${encodeURIComponent(path || '')}`)

/** 技能使用统计（列表页数据行 + 统计条用） */
export const getSkillStats = (name) =>
  request(`/skill/stats?name=${encodeURIComponent(name || '')}`)

/** 技能版本列表（详情抽屉「版本」Tab） */
export const listSkillVersions = (name) =>
  request(`/skill/${encodeURIComponent(name || '')}/versions`)

/** 回滚到指定版本（详情抽屉「版本」Tab 里的回滚按钮） */
export const rollbackSkill = (name, ts) =>
  request(`/skill/${encodeURIComponent(name || '')}/rollback`,
    { method: 'POST', body: JSON.stringify({ ts }) })

/** 批量操作（批量启停/删除：列表页「批量操作」按钮） */
export const batchSkills = (body) =>
  request('/skill/batch', { method: 'POST', body: JSON.stringify(body) })

/** 下载技能 zip（备份/分享）：带登录令牌取 blob，避免 window.open 丢 Authorization */
export async function downloadSkillZip(name) {
  const bt = authToken()
  const res = await fetch(BASE + '/skill/download?name=' + encodeURIComponent(name || ''), {
    headers: bt ? { Authorization: 'Bearer ' + bt } : {}
  })
  if (!res.ok) {
    let msg = ''
    try { const data = await res.json(); msg = data && data.msg } catch (e) { /* 非 JSON */ }
    throw new Error(msg || ('下载失败(' + res.status + ')'))
  }
  saveBlob(await res.blob(), (name || 'skill') + '.zip')
}
