// @ts-check
// 运维保障：系统巡检 / 会话治理 / 平台公告 / 审计
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { BASE, authHeaders, request, saveBlob } from './http.js'

// ==================== 运维保障：系统巡检 / 会话治理 / 平台公告 ====================
/** 立即巡检：MySQL/Redis/关键词引擎/磁盘/审计链/供应商/登录安全态势，overall 取最差项，报告落库 */
export const runOpsCheckup = () => request('/ops/checkup', { method: 'POST' })

/** 最近一次巡检报告（优先读库，后端重启后仍可回看；未巡检过返回 null） */
export const getLastOpsCheckup = () => request('/ops/checkup/last')

/** 巡检历史摘要（days=7/30，limit=最多返回条数） */
export const getOpsCheckupHistory = ({ days = 7, limit = 20 } = {}) =>
  request(`/ops/checkup/history?days=${days}&limit=${limit}`)

/** 巡检按天趋势 */
export const getOpsCheckupTrend = (days = 7) => request(`/ops/checkup/trend?days=${days}`)

/** 单次巡检详情（含逐项 checks） */
export const getOpsCheckupDetail = id => request(`/ops/checkup/${encodeURIComponent(id)}`)

/** 强制下线：该账号已签发的全部令牌（所有设备）当场失效 */
export const forceLogoutUser = uid =>
  request(`/ops/user/${encodeURIComponent(uid)}/force-logout`, { method: 'POST' })

/** 批量强制下线：uids 单次最多 100 个，逐个入审计 */
export const batchForceLogoutUsers = uids =>
  request('/ops/user/batch-force-logout', { method: 'POST', body: JSON.stringify({ uids }) })

/** 在线快照（uids 为当页成员；空=只取人数）。返回 {windowHours, count, users:{uid:最后活跃ISO}}，
 *  口径：最近 24 小时内有带令牌请求。Redis 不可用时 count=null 并带 warning */
export const getOpsPresence = (uids = []) =>
  request(`/ops/presence${uids.length ? `?uids=${encodeURIComponent(uids.join(','))}` : ''}`)

/** 公告管理清单（含下线的，历史可查；带 readCount） */
export const listAnnouncements = () => request('/ops/announcement')

/** 发布/更新公告 {id?, title, content, level, enabled, tenantId?, contentFormat, audienceType, audienceIds, startTime, endTime} */
export const saveAnnouncement = body =>
  request('/ops/announcement', { method: 'POST', body: JSON.stringify(body) })

/** 下线公告（保留行，可恢复） */
export const deleteAnnouncement = id =>
  request(`/ops/announcement/${encodeURIComponent(id)}`, { method: 'DELETE' })

/** 物理删除公告（仅已下线的可删）：删除动作带标题入审计 */
export const purgeAnnouncement = id =>
  request(`/ops/announcement/${encodeURIComponent(id)}/purge`, { method: 'DELETE' })

/** 当前生效公告（登录后横幅数据源，所有登录用户；含 read 标记） */
export const getActiveAnnouncements = () => request('/ops/announcement/active')

/** 标记公告已读（横幅关闭或展开详情时调用，幂等） */
export const markAnnouncementRead = id =>
  request(`/ops/announcement/${encodeURIComponent(id)}/read`, { method: 'POST' })

/** 审计事件：查询 / 合规导出地址 / 哈希链校验 */
export const listAuditEvents = params => request('/audit?' + params)

export const verifyAuditChain = maxRows => request('/audit/verify' + (maxRows ? `?maxRows=${maxRows}` : ''))

/** 合规导出：带令牌取 CSV 并触发下载（与项目导出同一套 fetch + blob 写法） */
export const exportAuditCsv = async params => {
  const res = await fetch(`${BASE}/audit/export?${params}`, { headers: authHeaders() })
  if (!res.ok) throw new Error(`导出失败（${res.status}）`)
  saveBlob(await res.blob(), `wenqu-audit-${new Date().toISOString().slice(0, 10)}.csv`)
}
