// @ts-check
// 知识库与帮助中心（手册只读视图、同步）、产物统计
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request } from './http.js'

// ==================== 知识库（检索作用域） ====================
/** 知识库列表（含每个库的文档数） */
export const listKnowledgeBases = () => request('/kb/list')

// ==================== 帮助中心（官方内置手册：读只读 / 同步需管理员） ====================
/** 手册篇目列表（官方内置库的只读视图） */
export const listManualDocs = () => request('/manual/documents')

/** 单篇内容（Markdown 原文） */
export const getManualDocContent = id => request(`/manual/documents/${encodeURIComponent(id)}/content`)

/** 手动同步官方手册（仅管理员）：逐篇重块向量化，会消耗向量模型额度；内容未变则跳过不产生调用。
 *  超时同工作流「同步调试运行」口径给到 5 分钟——十余篇逐块向量化可能跑很久，
 *  但不宜给满 10 分钟：超长等待期间用户无从判断是卡住还是在跑。 */
export const syncManual = () => request('/manual/sync', { method: 'POST', timeout: 300000 })

// 知识库参数默认值（检索/解析参数的当前生效默认值：个人设置 > 系统全局）：新建库模板预填 + 表单占位符展示。
// 普通用户可读（/config 是管理端点会 403），知识库已对普通用户开放自建。
export const getKbParamDefaults = () => request('/kb/param-defaults')

// 知识库参数问号文案（backendKey → 人话解释；普通用户可读，与系统设置页字段说明同一份定义源）
export const getKbParamTips = () => request('/kb/param-tips')

// 版面解析引擎可用性（MinerU / PP-StructureV3）：只回状态与固定文案，不含服务地址；
// 服务端缓存 60s，用户点「重新检测」时传 refresh
export const getKbParseEngines = refresh => request(`/kb/parse-engines${refresh ? '?refresh=1' : ''}`)

// 我的产物（模型在回答中生成的可下载文件，按用户归属；url 为可直接下载的签名地址）
// 参数：keyword / workspaceId（__unassigned__=没挂工作区）/ kind / timeRange / expiring / sort，
// 全部在服务端过滤与排序（产物可能很多，前端筛会把整表拉回来）。
export const listArtifacts = (params = {}) => {
  const p = params || {}
  const qs = []
  if (p.keyword) qs.push('keyword=' + encodeURIComponent(p.keyword))
  if (p.workspaceId) qs.push('workspaceId=' + encodeURIComponent(p.workspaceId))
  if (p.kind && p.kind !== 'all') qs.push('kind=' + encodeURIComponent(p.kind))
  if (p.timeRange && p.timeRange !== 'all') qs.push('timeRange=' + encodeURIComponent(p.timeRange))
  if (p.expiring) qs.push('expiring=true')
  if (p.sort) qs.push('sort=' + encodeURIComponent(p.sort))
  return request('/artifact/list' + (qs.length ? '?' + qs.join('&') : ''))
}

// 概览：全局口径（数量/占用/7 天内清理/本月新增/各类型数量），不随列表筛选变化
export const getArtifactStats = () => request('/artifact/stats')
