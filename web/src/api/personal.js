// @ts-check
// 个人设置：偏好 / 思考档位 / 记忆 / 资料上传 / 沙盒 / 图谱 / 通知 / Web Push / 工具审批
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { BASE, authHeaders, request, upload, saveBlob } from './http.js'

// ---- 个人偏好（个人设置：默认模型 / 记忆开关 / 昵称） ----
export const getUserPreference = () => request('/user/preference')

export const setUserPreference = payload =>
  request('/user/preference', {
    method: 'PUT',
    body: JSON.stringify(typeof payload === 'string' ? { defaultModel: payload } : (payload || {}))
  })

// ---- 个人按模型的思考档位（运行设置里「中/高/超高/极致」等，跟随本人跨设备） ----
// 读：{levels:{"providerId/modelId":"off|on|low|medium|high|xhigh|max"}}，未设置=不在表里
export const getThinkLevels = () => request('/user/think-levels')

// 写：一次一个模型；level 空串=清除该模型的选择（回到模型登记默认档位）
export const saveThinkLevel = (model, level) =>
  request('/user/think-levels', {
    method: 'PUT',
    body: JSON.stringify({ model: model || '', level: level || '' })
  })

// ---- 个人可覆盖配置（个人设置 → 问答偏好；config-schema 标 personal 的字段，当前=知识块填充上限 + 联网搜索整套） ----
// GET 返回 {fields, tips, values, globals}：values=本人覆盖（按表单 path），globals=系统全局参照；空值=跟随系统
// 敏感键（如 webSearch.apiKey）values 里是 ******** 掩码，password 控件不回填
export const getUserSettings = () => request('/user/settings')

export const saveUserSettings = payload =>
  request('/user/settings', { method: 'PUT', body: JSON.stringify(payload || {}) })

// 个人联网搜索连通性探测：按本人已保存的个人搜索配置真实打一次最小搜索（与运行时同口径）
export const probeUserWebSearch = () =>
  request('/user/settings/websearch-probe', { method: 'POST' })

// ---- 我的记忆（个人设置 → 我的记忆）：只作用于登录 uid 名下的 MEMORY.md 与 memory/*.md ----
// agentId 可选（对外能力第二批·agent 级记忆）：非空=该智能体的专属记忆根 {uid}/agents/{agentId}，
// 空=用户级记忆（行为与旧签名逐字一致）
const memAgentQ = agentId => (agentId ? '&agentId=' + encodeURIComponent(agentId) : '')

export const getMemoryOverview = agentId =>
  request('/memory' + (agentId ? '?agentId=' + encodeURIComponent(agentId) : ''), { timeout: 20000 })

export const getMemoryContent = (path, agentId) =>
  request('/memory/content?path=' + encodeURIComponent(path || '') + memAgentQ(agentId), { timeout: 20000 })

export const saveMemoryMd = (content, agentId) =>
  request('/memory?agentId=' + encodeURIComponent(agentId || ''), {
    method: 'PUT', body: JSON.stringify({ content: content || '' })
  })

export const compactMemory = agentId =>
  request('/memory/compact?agentId=' + encodeURIComponent(agentId || ''), { method: 'POST', timeout: 20000 })

export const clearMyMemory = agentId =>
  request('/memory?agentId=' + encodeURIComponent(agentId || ''), { method: 'DELETE', timeout: 20000 })

export const deleteMemoryDaily = (date, agentId) =>
  request('/memory/daily?date=' + encodeURIComponent(date || '') + memAgentQ(agentId), { method: 'DELETE', timeout: 20000 })

// 自助修改个人资料（仅本人；uid 不可改）：username/avatar 各自缺省=不修改，avatar 空串=清除头像
export const updateMyProfile = (username, avatar) => {
  const body = { username }
  if (avatar !== undefined) body.avatar = avatar
  return request('/user/profile', { method: 'PUT', body: JSON.stringify(body) })
}

// 上传头像（multipart；仅本人）：返回 { url }（/ai/images/avatar/...）
// 走 upload()（XHR）而非 request()：request() 强制 Content-Type: application/json 会破坏 multipart 解析
export const uploadAvatarApi = file => {
  const fd = new FormData()
  fd.append('file', file)
  return upload('/user/avatar', fd)
}

/** 回答内代码块「在沙盒中运行」：与 execute 工具同一条物理通道；语言白名单/超时上限由后端把关 */
export const sandboxRun = (sessionId, language, code) =>
  request('/sandbox/run', { method: 'POST', timeout: 90000, body: JSON.stringify({ sessionId, language, code }) })

// ---------- 本会话沙盒目录（宿主侧读口，容器回收后照样列得出来） ----------
// 模型写进沙盒却没交付的文件：工作区文件栏只读 projects/{工作区}，
// 会话没挂工作区时那份文件躺在 sessions/{会话} 下，界面上看不见也取不出来。
/** 列本会话沙盒目录里的文件：{files:[{path,name,ext,size,mtime,viewUrl?}], total, truncated}，按修改时间倒序 */
export const listSandboxFiles = sessionId =>
  request(`/sandbox/files?sessionId=${encodeURIComponent(sessionId)}`)

/** 取回成产物（登记进「我的产物」，与模型交付同一条落库路）：返回产物 {id,url,filename,ext,size} */
export const sandboxFileToArtifact = (sessionId, path, description) =>
  request('/sandbox/files/artifact', {
    method: 'POST',
    body: JSON.stringify({ sessionId, path, description: description || '' })
  })

/** 本会话**还在跑**的后台进程（模型起的 dev server 这类不会自己退的）。
 *  两路合成一张清单：本机执行器（工作区会话，进程在用户电脑上）与服务器沙盒（会话栏会话）。
 *  服务端不留台账，执行器重启/后端重启后仍取得到。返回
 *  {available, procs:[{side,tag,sessionId,command,roots,pids,ports,elapsedSec,startedAt,own,killable}],
 *   sides:{local:{applicable,available,reason,message}, sandbox:{...}}} */
export const listSessionProcs = sessionId =>
  request(`/session/procs?sessionId=${encodeURIComponent(sessionId)}`)

/** 侧栏标记用的批量实况：沙盒 + 本机执行器两路汇总，
 *  返回 {sessions:{会话id:进程树数}, partial}。partial=true 表示这轮没扫全（只多不少） */
export const listLiveSessionProcs = () => request('/session/procs/live')

/** 停掉一棵进程树（side=local 走本机执行器、side=sandbox 走沙盒，先 TERM 再对幸存者补 KILL）：
 *  返回 {found, killed, remaining}，remaining>0 = 有进程停不下来，要如实报出来 */
export const killSessionProc = (sessionId, side, tag) =>
  request('/session/procs/kill', { method: 'POST', body: JSON.stringify({ sessionId, side, tag }) })

/** 停掉本会话起的全部进程树：本机侧全部登记进程组；沙盒侧只停 own=true 的。
 *  返回 {found, killed, remaining} */
export const killAllSessionProcs = (sessionId, side) =>
  request('/session/procs/killAll', { method: 'POST', body: JSON.stringify({ sessionId, side }) })

/** 下载沙盒文件：与工作区那份同一条路——必须走 fetch 带 Authorization（后端认 JWT，不认 cookie） */
export const downloadSandboxFile = async (sessionId, path, filename) => {
  const q = `sessionId=${encodeURIComponent(sessionId)}&path=${encodeURIComponent(path)}`
  const res = await fetch(`${BASE}/sandbox/files/download?${q}`, { headers: authHeaders() })
  if (!res.ok) throw new Error(`下载失败(${res.status})`)
  saveBlob(await res.blob(), filename || 'download')
}

// ---------- GraphRAG（知识图谱；管理员） ----------
export const graphBuild = kbId => request(`/graph/${kbId}/build`, { method: 'POST' })

/** 补全实体类型：清空抽取账本后强制重建，会重新消耗抽取模型额度 */
export const graphRebuildTypes = kbId => request(`/graph/${kbId}/types/rebuild`, { method: 'POST' })

export const graphStatus = kbId => request(`/graph/${kbId}/status`)

export const graphTriples = (kbId, page = 1, size = 20) => request(`/graph/${kbId}/triples?page=${page}&size=${size}`)

export const graphClear = kbId => request(`/graph/${kbId}`, { method: 'DELETE' })

// ---------- 图谱可视化（聚合视图 / 实体溯源 / 搜索定位） ----------
export const graphViewData = (kbId, limit = 300) => request(`/graph/${kbId}/view?limit=${limit}`)

export const graphEntityDetail = (kbId, entityId) => request(`/graph/${kbId}/entity/${entityId}`)

export const graphNeighbor = (kbId, entityId) => request(`/graph/${kbId}/neighbor/${entityId}`)

export const graphSearchEntity = (kbId, q) => request(`/graph/${kbId}/search?q=${encodeURIComponent(q)}`)

export const graphChunk = (kbId, chunkId) => request(`/graph/${kbId}/chunk/${chunkId}`)

// ---------- 站内通知（铃铛；解析/工作流/网页源刷新等异步事件的用户可感知面） ----------
// list 支持筛选/搜索/游标分页：{limit, type, types, q, unreadOnly, cursor}
// 返回 {items,nextCursor,hasMore,total,unreadCount}；types 为数组，后端按逗号串解析。
/** @param {{ limit?: number, type?: string, types?: string[], q?: string, unreadOnly?: boolean, cursor?: number }} [filter] */
export const notificationList = ({ limit = 50, type, types, q, unreadOnly, cursor = 0 } = {}) => {
  const params = new URLSearchParams()
  params.set('limit', String(limit))
  if (type) params.set('type', type)
  if (Array.isArray(types) && types.length) params.set('types', types.join(','))
  if (q) params.set('q', q)
  if (unreadOnly) params.set('unreadOnly', 'true')
  if (cursor) params.set('cursor', String(cursor))
  return request(`/notification/list?${params.toString()}`)
}

export const notificationUnreadCount = () => request('/notification/unread-count')

export const notificationCounts = () => request('/notification/counts')

export const notificationMarkRead = ids => request('/notification/read', { method: 'POST', body: JSON.stringify({ ids }) })

export const notificationMarkAllRead = () => request('/notification/read-all', { method: 'POST' })

// 标记未读：只把属于自己的已读通知改回未读
export const notificationMarkUnread = ids => request('/notification/unread', { method: 'POST', body: JSON.stringify({ ids }) })

export const notificationDelete = ids => request('/notification/delete', { method: 'POST', body: JSON.stringify({ ids }) })

export const notificationClear = scope => request('/notification/clear', { method: 'POST', body: JSON.stringify({ scope }) })

export const notificationPreferences = () => request('/notification/preferences')

// ==================== Web Push（浏览器系统级推送） ====================
// 订阅三元组（endpoint/p256dh/auth）由浏览器 PushManager 给，平台只是保管者；一台浏览器一行。
// 列表与退订都按「本人名下」判，跨人拿 id 也删不掉别人的。
export const webpushConfig = () => request('/webpush/config')

export const webpushSubscribe = sub => request('/webpush/subscribe', { method: 'POST', body: JSON.stringify(sub) })

export const webpushUnsubscribe = id => request('/webpush/unsubscribe', { method: 'POST', body: JSON.stringify({ id }) })

export const webpushTest = () => request('/webpush/test', { method: 'POST', timeout: 20000 })

export const webpushGenKeys = () => request('/webpush/keys', { method: 'POST' })

/** 保存通知类型偏好：静音清单 + 邮件提醒类型（空数组=全收/不收邮件） */
export const notificationSavePreferences = (mutedTypes, mailTypes) => request('/notification/preferences', { method: 'PUT', body: JSON.stringify({ mutedTypes, mailTypes: mailTypes || [] }) })

/** 设置本人通知邮箱（空串=清除） */
export const updateMyEmail = email => request('/user/email', { method: 'PUT', body: JSON.stringify({ email }) })

/** 邮件外发：发一封测试邮件到当前管理员邮箱 */
export const sendMailTest = () => request('/notify/mail/test', { method: 'POST', timeout: 30000 })

/** 邮件外发：最近投递记录（status 可选 pending/success/exhausted/skipped） */
export const getMailDeliveries = (status = '', limit = 50) =>
  request(`/notify/mail/deliveries?limit=${limit}${status ? '&status=' + encodeURIComponent(status) : ''}`)

// 工具审批恢复：按 approvalId 取本人审批记录（tool.approval 通知点击后重建审批卡）
export const getToolApproval = id => request(`/tool-approval/${encodeURIComponent(id)}`)

// 会话内待批准的工具执行审批（与 /ask-user/pending、/deep/plan-approval/pending 同口径）：
// 刷新或断线接回这一轮时重建那张 120 秒时限的审批卡，否则本轮豁免宽限一直等而界面什么都看不见
export const listPendingApprovals = sid => request(`/tool-approval/pending?sessionId=${encodeURIComponent(sid)}`)

// 读回一条被外溢存储的工具完整原文（仅归属人可读；超过保留期或超每人配额就没了）
// 一次只回一段（512K 字符），offset 用响应里的 next 续读；找整份里的词走 searchToolOutput
export const getToolOutput = (spillId, offset = 0) =>
  request(`/tool-output/${encodeURIComponent(spillId)}?offset=${encodeURIComponent(offset)}`)

// 按行窗口读回（翻长日志、以及从检索命中跳读用它：一次最多 500 行，服务端自动给命中行留上文）
export const getToolOutputLines = (spillId, line, lines = 200) =>
  request(`/tool-output/${encodeURIComponent(spillId)}?line=${encodeURIComponent(line)}&lines=${encodeURIComponent(lines)}`)

export const searchToolOutput = (spillId, q) =>
  request(`/tool-output/${encodeURIComponent(spillId)}/search?q=${encodeURIComponent(q)}`)

// 会话事件账本（过程回放）：按轮列出这一会话的执行轨迹（工具步与耗时、三张卡、产物、编排、停止与失败）
/**
 * 会话事件账本（过程回放）。
 * @param sid 会话 ID
 * @param turns 会话级：最多返回几轮（默认 5，上限 20）
 * @param turn 按轮回放：只取这一轮（消息行的 turnId）。带上它时 turns 无效——
 *             逐气泡的「过程」点的是这一条回答，不是整个会话
 */
export const getSessionEvents = (sid, turns = 5, turn = '') =>
  request(`/session/${encodeURIComponent(sid)}/events?turns=${encodeURIComponent(turns)}`
    + (turn ? `&turn=${encodeURIComponent(turn)}` : ''), { silentForbidden: true })
