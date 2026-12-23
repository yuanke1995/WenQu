// @ts-check
// 多租户生命周期、租户功能完善（申请/邀请/品牌）、智能体团队
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request, upload } from './http.js'
import { withQuery } from '../utils/query.js'

/** 租户（多租户）：清单/开通/启停/成员归属变更 */
export const listTenants = () => request('/tenant')

export const createTenant = body => request('/tenant', { method: 'POST', body: JSON.stringify(body) })

export const setTenantStatus = (id, enabled) =>
  request(`/tenant/${encodeURIComponent(id)}/status`, { method: 'POST', body: JSON.stringify({ enabled }) })

export const applyTenant = body => request('/tenant/apply', { method: 'POST', body: JSON.stringify(body) })

export const listTenantRequests = status =>
  request(withQuery('/tenant/requests', { status }))

export const approveTenantRequest = (id, tenantId) =>
  request(`/tenant/requests/${encodeURIComponent(id)}/approve`, { method: 'POST', body: JSON.stringify({ tenantId: tenantId || '' }) })

export const rejectTenantRequest = (id, note) =>
  request(`/tenant/requests/${encodeURIComponent(id)}/reject`, { method: 'POST', body: JSON.stringify({ note: note || '' }) })

export const moveMemberTenant = (uid, tenantId) =>
  request('/tenant/member', { method: 'POST', body: JSON.stringify({ uid, tenantId }) })

/** 租户落点清单（备份与恢复用）：库表行数 / 磁盘目录 / Redis 键形态，仅平台级可看 */
export const getTenantInventory = id =>
  request(`/tenant/${encodeURIComponent(id)}/inventory`)

/* ==================== 租户功能完善（P0–P2） ==================== */
/** 工作区标识可用性（免登录，边输边校验） */
export const checkTenantId = desiredId =>
  request(withQuery('/tenant/availability', { desiredId: desiredId || '' }))

/** 申请进度查询（免登录，编号 + 邮箱双因子） */
export const getTenantRequestStatus = (id, email) =>
  request(withQuery('/tenant/requests/status', { id, email }))

/** 驳回后重新申请预填 */
export const getTenantResubmitPreview = (id, email) =>
  request(withQuery('/tenant/requests/resubmit', { id, email }))

/** 待审申请数量（侧栏角标） */
export const getTenantPendingCount = () => request('/tenant/requests/pending-count')

/** 重发凭据 / 重置首位管理员口令 */
export const deliverTenantRequest = (id, resetPassword = false) =>
  request(`/tenant/requests/${encodeURIComponent(id)}/deliver`, {
    method: 'POST', body: JSON.stringify({ resetPassword: !!resetPassword })
  })

/** 平台概览（指标卡） */
export const getTenantOverview = () => request('/tenant/overview')

/** 租户详情（平台级或本租户管理员） */
export const getTenantDetail = id => request(`/tenant/${encodeURIComponent(id)}`)

/** 租户用量与套餐上限 */
export const getTenantUsage = id => request(`/tenant/${encodeURIComponent(id)}/usage`)

/** 套餐与企业域名 */
export const updateTenantPlan = (id, plan, domain) =>
  request(`/tenant/${encodeURIComponent(id)}/plan`, {
    method: 'POST', body: JSON.stringify({ plan, domain: domain || '' })
  })

/** 申请材料上传（免登录）：返回 {name,path,url,size} */
export const uploadTenantMaterial = (file, onProgress) => {
  const fd = new FormData()
  fd.append('file', file)
  return upload('/tenant/materials', fd, onProgress)
}

/** 自动开通设置 */
export const getTenantAutoApprove = () => request('/tenant/auto-approve')

export const saveTenantAutoApprove = body =>
  request('/tenant/auto-approve', { method: 'POST', body: JSON.stringify(body || {}) })

/** 开通邀请（平台预批准，客户接受即开通） */
export const createTenantOpenInvite = body =>
  request('/tenant/open-invites', { method: 'POST', body: JSON.stringify(body || {}) })

export const listTenantOpenInvites = () => request('/tenant/open-invites')

export const revokeTenantOpenInvite = id =>
  request(`/tenant/open-invites/${encodeURIComponent(id)}/revoke`, { method: 'POST', body: '{}' })

export const previewTenantOpenInvite = token =>
  request(`/tenant/open-invites/preview?token=${encodeURIComponent(token)}`)

export const acceptTenantOpenInvite = body =>
  request('/tenant/open-invites/accept', { method: 'POST', body: JSON.stringify(body || {}) })

// ==================== 多租户生命周期 ====================
/** 登录页租户品牌（免登录；tenant 留空=default） */
export const getTenantBrand = tenant =>
  request(`/auth/brand${tenant ? '?tenant=' + encodeURIComponent(tenant) : ''}`)

/** 本租户在途邀请（不返回 token 明文） */
export const listTenantInvites = () => request('/tenant/invites')

/** 生成邀请：{roleIds,deptId,email,maxUses,expireDays}；返回 path=/join/{token}（明文仅此一次） */
export const createTenantInvite = body =>
  request('/tenant/invites', { method: 'POST', body: JSON.stringify(body || {}) })

/** 撤销邀请 */
export const revokeTenantInvite = id =>
  request(`/tenant/invites/${encodeURIComponent(id)}/revoke`, { method: 'POST', body: '{}' })

/** 邀请预览（免登录） */
export const previewJoin = token => request(`/join/${encodeURIComponent(token)}`)

/** 接受邀请并注册（免登录）；返回 {token,user} */
export const acceptJoin = (token, body) =>
  request(`/join/${encodeURIComponent(token)}`, { method: 'POST', body: JSON.stringify(body || {}) })

/** 归档租户（只读、可恢复） */
export const archiveTenant = id =>
  request(`/tenant/${encodeURIComponent(id)}/archive`, { method: 'POST', body: '{}' })

/** 恢复归档租户 */
export const restoreTenant = id =>
  request(`/tenant/${encodeURIComponent(id)}/restore`, { method: 'POST', body: '{}' })

/** 更新租户品牌：{brandName,brandLogo,brandColor,loginHint}；空串=恢复默认 */
export const updateTenantBrand = (id, body) =>
  request(`/tenant/${encodeURIComponent(id)}/brand`, { method: 'POST', body: JSON.stringify(body || {}) })

/** 新租户首登引导状态（五项按真实数据计算） */
export const getTenantOnboarding = () => request('/tenant/onboarding')

// 智能体团队全套接口：request() 返回的是统一信封 {success,code,msg,data}，不是载荷本身。
// 这里像 listAvailableModels 一样就地解包 data 再交给面板（漏解包 → 开关点了弹回、成员/任务/消息恒空态）。
/** 智能体团队：会话级开关（写会话行，不是系统设置） */
export const setTeamEnabled = (sid, enabled) =>
  request(`/team/${encodeURIComponent(sid)}/enabled?enabled=${enabled ? 'true' : 'false'}`, { method: 'POST', body: '{}' })
    .then(r => (r && r.data) || {})

/** 智能体团队：成员列表 */
export const getTeamMembers = rootId =>
  request(`/team/${encodeURIComponent(rootId)}/members`)
    .then(r => (r && Array.isArray(r.data) ? r.data : []))

/** 智能体团队：用户从面板向成员发消息 */
export const sendTeamMessage = (rootId, member, message) =>
  request(`/team/${encodeURIComponent(rootId)}/send?member=${encodeURIComponent(member)}&message=${encodeURIComponent(message)}`,
          { method: 'POST', body: '{}' })
    .then(r => (r && r.data) || {})

/** 智能体团队：查看成员自己的问答历史（回放） */
export const getTeamMemberHistory = (rootId, memberId) =>
  request(`/team/${encodeURIComponent(rootId)}/member/${encodeURIComponent(memberId)}/history`)
    .then(r => (r && Array.isArray(r.data) ? r.data : []))

/** 智能体团队：叫停成员当前轮 / 收起整棵树 */
export const interruptTeamMember = (rootId, memberId) =>
  request(`/team/${encodeURIComponent(rootId)}/interrupt?memberSessionId=${encodeURIComponent(memberId)}`, { method: 'POST', body: '{}' })
    .then(r => (r && r.data) || {})

export const drainTeam = rootId =>
  request(`/team/${encodeURIComponent(rootId)}/drain`, { method: 'POST', body: '{}' })
    .then(r => (r && r.data) || {})

/** 智能体团队：读取会话级开关 */
export const getTeamEnabled = sid =>
  request(`/team/${encodeURIComponent(sid)}/enabled`)
    .then(r => (r && r.data) || { enabled: false })

/** 智能体团队：任务图（节点+依赖边） */
export const getTeamTasks = rootId =>
  request(`/team/${encodeURIComponent(rootId)}/tasks`)
    .then(r => (r && r.data) || { nodes: [], edges: [] })

/** 智能体团队：任务事件时间线 */
export const getTeamTaskEvents = (rootId, taskId) =>
  request(`/team/${encodeURIComponent(rootId)}/tasks/${encodeURIComponent(taskId)}/events`)
    .then(r => (r && r.data) || [])

/** 智能体团队：最近成员消息 */
export const getTeamMessages = rootId =>
  request(`/team/${encodeURIComponent(rootId)}/messages?limit=20`)
    .then(r => (r && Array.isArray(r.data) ? r.data : []))

/** 智能体团队：统一动态时间轴（最近消息 + 任务事件，时间倒序） */
export const getTeamFeed = (rootId, limit = 50) =>
  request(`/team/${encodeURIComponent(rootId)}/feed?limit=${encodeURIComponent(limit)}`)
    .then(r => (r && r.data && Array.isArray(r.data.items) ? r.data.items : []))


/** 智能体团队：收件箱队列投影（QUEUED + 最近 APPLIED；可按成员会话过滤） */
export const getTeamInbox = (rootId, memberSessionId = '') => {
  const q = new URLSearchParams()
  if (memberSessionId) q.set('member', memberSessionId)
  const tail = q.toString() ? `?${q.toString()}` : ''
  return request(`/team/${encodeURIComponent(rootId)}/inbox${tail}`)
    .then(r => (r && r.data && Array.isArray(r.data.items)) ? r.data : { rootId, queued: 0, items: [] })
}

/** 智能体团队：取消一条仍在排队的收件箱项 */
export const dropTeamInboxItem = (rootId, itemId) =>
  request(`/team/${encodeURIComponent(rootId)}/inbox/${encodeURIComponent(itemId)}/drop`, { method: 'POST', body: '{}' })
    .then(r => !!(r && r.data && r.data.dropped))

/** 智能体团队：成员待确认聚合（挂起的工具审批） */
export const getTeamPending = rootId =>
  request(`/team/${encodeURIComponent(rootId)}/pending`)
    .then(r => (r && r.data && Array.isArray(r.data.items) ? r.data.items : []))
