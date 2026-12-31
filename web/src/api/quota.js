// @ts-check
// 配额与限流管理：覆盖策略增删查 + 租户配额总览（后端 /api/ai/quota/*）
import { request } from './http.js'
import { withQuery } from '../utils/query.js'

/** 覆盖策略列表（可按租户 / 主体过滤；租户管理员后端强制本租户） */
export const listQuotaPolicies = (tenantId, subjectType, subjectId) =>
  request(withQuery('/quota/policies', { tenantId, subjectType, subjectId }))

/** 新增/覆盖一条配额策略（幂等 upsert） */
export const saveQuotaPolicy = body =>
  request('/quota/policies', { method: 'PUT', body: JSON.stringify(body) })

/** 删除一条覆盖策略（回落继承值） */
export const deleteQuotaPolicy = id =>
  request(`/quota/policies/${encodeURIComponent(id)}`, { method: 'DELETE' })

/** 租户配额总览：聚合与各主体当前并发 / 挂起占用 + 近 7 天拒绝 */
export const getQuotaOverview = tenantId => request(withQuery('/quota/overview', { tenantId }))

/** 429 拒绝明细（近 days 天，默认 7）：按日 / Key / 端点 / 原因聚合 */
export const getQuotaDenials = (tenantId, days = 7) =>
  request(withQuery('/quota/denials', { tenantId, days }))

/** 429 拒绝详情汇总：总数 / 今日与主维度 / 受影响主体 / 按日柱状序列 */
export const getQuotaDenialOverview = (tenantId, days = 7) =>
  request(withQuery('/quota/denials/overview', { tenantId, days }))
