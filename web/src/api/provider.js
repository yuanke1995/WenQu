// 模型供应商与模型登记（含可用模型清单）
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request } from './http.js'

// ---- 模型供应商（供应商管理页 + 各处模型选择器） ----
export const listProviders = () => request('/provider')

export const createProvider = body => request('/provider', { method: 'POST', body: JSON.stringify(body) })

export const updateProvider = (id, body) => request(`/provider/${id}`, { method: 'PUT', body: JSON.stringify(body) })

export const setProviderEnabled = (id, enabled) =>
  request(`/provider/${id}/enabled`, { method: 'PUT', body: JSON.stringify({ enabled }) })

export const deleteProvider = id => request(`/provider/${id}`, { method: 'DELETE' })

// 批量：逐条判权（仅自己登记的可管理），返回 {succeeded:[id], failed:[{id,name,error}]}
export const batchDeleteProviders = ids =>
  request('/provider/batch-delete', { method: 'POST', body: JSON.stringify({ ids }) })

export const batchSetProvidersEnabled = (ids, enabled) =>
  request('/provider/batch-enabled', { method: 'POST', body: JSON.stringify({ ids, enabled }) })

export const listProviderModels = id => request(`/provider/${id}/models`)

/** 思考参数方言目录：下拉、内置档位值与预算表的唯一数据源（内置表随各家文档修正，前端不抄一份） */
export const listReasoningDialects = () => request('/provider/reasoning-dialects')

/** 按模型名判定思考方言（编辑弹窗改了模型名就要重算「不点名时按谁下发」） */
export const guessReasoningDialect = modelId =>
  request(`/provider/reasoning-dialect?modelId=${encodeURIComponent(modelId || '')}`)

export const saveProviderModels = (id, models) =>
  request(`/provider/${id}/models`, { method: 'PUT', body: JSON.stringify(models) })

/** 远程拉取网关模型列表（候选，不入库）；编辑已存供应商时 apiKey 留空，后端用库中真实 Key */
export const fetchProviderModels = (baseUrl, apiKey, providerId) =>
  request('/provider/models/fetch', { method: 'POST', body: JSON.stringify({ baseUrl, apiKey, providerId }), timeout: 20000 })

/** 供应商连通性测试（先测后存）；modelType 决定探测方式（chat/vision/embedding/rerank/audio/omni）。
 *  探测成功会顺带清除该供应商的「额度不足」标记（用户充值/换 Key 后测一次即恢复可选）。 */
export const testProvider = body =>
  request('/provider/test', { method: 'POST', body: JSON.stringify(body), timeout: 20000 })

/** 供应商被引用清单：定位「这个模型在哪些地方被用着」。
 *  返回 {total, editableCount, hasBlocking, sessionOverrideCount, byKind, items:[{kind,label,name,id,hint,editable}]} */
export const listProviderReferences = id => request(`/provider/${encodeURIComponent(id)}/references`)

/** 一次清除本人历史会话里指向该供应商的模型选择（不清就是那些会话此后每轮都撞「模型已停用」）。
 *  返回 {cleared} 条数 */
export const clearProviderSessionModels = id =>
  request(`/provider/${encodeURIComponent(id)}/clear-session-models`, { method: 'POST' })

/** 主动核验单个供应商（GET /v1/models 免费探测）：返回 {verifyStatus,lastVerifyMs,verifyMessage} */
export const verifyProvider = id =>
  request(`/provider/${encodeURIComponent(id)}/verify`, { method: 'POST', timeout: 20000 })

/** 批量核验（批量管理模式）：逐家结果列表 */
export const verifyProvidersBatch = ids =>
  request('/provider/verify-batch', { method: 'POST', body: JSON.stringify({ ids }), timeout: 60000 })

/** 页面打开时核验陈旧项（>10 分钟未核验的启用供应商）；返回本次实际核验的逐家结果（可为空） */
export const verifyStaleProviders = () =>
  request('/provider/verify-stale', { method: 'POST', timeout: 60000 })

/** 模型矩阵：同一模型跨供应商同源对比。返回 [{modelId, entries:[{providerId,providerName,ref,modelType,displayName,inputPrice,outputPrice,contextWindow,modelEnabled,providerEnabled,quotaBlocked,verifyStatus,lastVerifyMs,calls7d,cost7d}]}] */
export const providerMatrix = () => request('/provider/matrix')

/** 引用批量替换：把仍引用该供应商的位置一次换成目标供应商下的同名模型。返回 {replaced,failed,remaining} */
export const replaceProviderReferences = (id, targetProviderId) =>
  request(`/provider/${encodeURIComponent(id)}/replace-references`,
    { method: 'POST', body: JSON.stringify({ targetProviderId }) })

/** 可用模型清单（登录即可用；type 过滤如 chat/vision/embedding/rerank，期望 chat 时全模态 omni 一并入选）：[{providerId,name,icon,models:[{ref,modelId,displayName,type}]}]。
 *  此处解包信封直接返回数组（ModelSelect/modelRef 两处消费方都按数组用，漏解包会静默变空态） */
export const listAvailableModels = async (type = '') => {
  const r = await request('/provider/available' + (type ? '?type=' + encodeURIComponent(type) : ''))
  return (r && r.success && Array.isArray(r.data)) ? r.data : []
}
