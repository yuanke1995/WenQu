// 看板与使用统计（执行概览 / 差评 / 用量与配额）
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request } from './http.js'

/** 提交回答反馈（messageId 关联；rating 1=有帮助 0=没帮助） */
export const submitFeedback = (messageId, rating, feedbackText) =>
  request('/feedback', {
    method: 'POST',
    body: JSON.stringify({ messageId, rating, feedbackText: feedbackText || null })
  })

/** 看板统计（range=7/30/90；0=全部）：指标 + 上期对比 + 每日趋势 + 健康度 */
export const getAnalytics = (range = 30) => request(`/analytics/summary?range=${range}`)

/** 待办闭环队列：差评 / 知识缺口 / 待标注三源合一（含计数与本周已闭环） */
export const getDashboardActions = (range = 30) => request(`/analytics/actions?range=${range}`)

/** 看板阈值告警（近 7 天无命中率 / 满意率 + 最近体检状态） */
export const getDashboardAlerts = () => request('/analytics/alerts')

/** 执行记录指标条：总执行 / 成功率 / P95 / 无引用占比 + 每日趋势 */
export const getTraceOverview = (days = 7) => request(`/trace/overview?days=${days}`)

/** 差评样本列表（反馈回流：问题/回答摘要/反馈说明/引用块） */
export const getBadCases = () => request('/analytics/badcases')

// ---------- 使用统计（个人用量；统计卡全时段，range 只影响趋势/模型占比） ----------
export const getUsageStats = range => request(`/stats/usage?range=${range === 7 ? 7 : 30}`)

// 费用报表（管理）：全员台账×模型单价，按用户/按模型两维度；range=7|30
export const getUsageCost = range => request(`/stats/cost?range=${range === 7 ? 7 : 30}`)

/** 我的配额（成员可见）：约束到本人的平台档/部门档/本人档与本周期已用量 */
export const getMyQuota = () => request('/stats/quota')

/** 配额清单（管理）：每条规则连同此刻按台账现算的用量与进度 */
export const listQuotas = () => request('/quota')

export const saveQuota = body => request('/quota', { method: 'POST', body: JSON.stringify(body) })

export const deleteQuota = id => request(`/quota/${id}`, { method: 'DELETE' })
