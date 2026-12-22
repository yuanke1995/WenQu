// @ts-check
// 市场（技能/应用模板/工作流上架与安装）、智能体清单与配置读写
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { BASE, authToken, saveBlob, request } from './http.js'

// ==================== 市场（技能 / 应用模板 / 工作流：上架 → 发现 → 一键安装；安装即复制） ====================
/** 市场列表：{type?: skill|agent|workflow, keyword?, tag?, mine?}——上架中的物品 + 我上架的（mine=true 含已下架） */
export const listMarketItems = (params = {}) => {
  const q = new URLSearchParams()
  if (params.type) q.set('type', params.type)
  if (params.keyword) q.set('keyword', params.keyword)
  if (params.tag) q.set('tag', params.tag)
  if (params.mine) q.set('mine', 'true')
  if (params.sort) q.set('sort', params.sort)
  if (params.page) q.set('page', String(params.page))
  if (params.pageSize) q.set('pageSize', String(params.pageSize))
  const s = q.toString()
  return request('/market/list' + (s ? '?' + s : ''))
}

/** 物品详情：元信息 + 详细介绍 + skillMd（技能）或 configJson（应用模板/工作流的载荷预览） */
export const getMarketItem = id => request(`/market/${encodeURIComponent(id || '')}`)

/** 我安装的：安装记录 join 现存条目（MCP 只展示「已在 MCP」，不参与更新） */
export const listMarketInstalled = (params = {}) => {
  const q = new URLSearchParams()
  if (params.type) q.set('type', params.type)
  if (params.keyword) q.set('keyword', params.keyword)
  if (params.page) q.set('page', String(params.page))
  if (params.pageSize) q.set('pageSize', String(params.pageSize))
  const s = q.toString()
  return request('/market/installed' + (s ? '?' + s : ''))
}

/** 可更新清单（侧栏红点与批量更新共用） */
export const listMarketUpdates = () => request('/market/updates')

/** 版本历史：items=全部（≤20），newItems=已装版本之后的新说明，matched=是否按指纹匹配到已装版本 */
export const getMarketItemVersions = id =>
  request(`/market/${encodeURIComponent(id || '')}/versions`)

/** 编辑展示信息：只改卡片文案，不产生新版本 */
export const updateMarketItemMeta = (id, body) =>
  request(`/market/${encodeURIComponent(id || '')}/meta`, {
    method: 'PUT', body: JSON.stringify(body)
  })

/** 我上架内容的近 N 天安装趋势 + 最近安装人 */
export const getMyMarketStats = (days = 30) =>
  request(`/market/mine/stats?days=${Number(days) || 30}`)

/**
 * 上架：{type: skill|agent|workflow, ref, summary?, description?, tags?, version?}
 * ref——skill=技能名（仅「我的技能」）、agent=智能体 id、workflow=工作流 id（后两者须本人可管理）。
 * 同一物品重复上架=更新同一条（快照覆盖）
 */
export const publishMarketItem = body =>
  request('/market/publish', { method: 'POST', body: JSON.stringify(body) })

/**
 * 一键安装（安装即复制）：skill=复制进技能目录（{overwrite} 同名整包替换）；
 * agent/workflow=每次安装新建一份副本，返回 warnings 逐项说明被裁剪的引用
 */
export const installMarketItem = (id, overwrite) =>
  request(`/market/${encodeURIComponent(id)}/install`, {
    method: 'POST', body: JSON.stringify({ overwrite: !!overwrite })
  })

/** 上架/下架我的物品 */
export const setMarketItemStatus = (id, online) =>
  request(`/market/${encodeURIComponent(id)}/status`, {
    method: 'PUT', body: JSON.stringify({ online: !!online })
  })

/** 删除我的物品（连快照与安装记录；已装进别人目录的副本不受影响） */
export const deleteMarketItem = id =>
  request(`/market/${encodeURIComponent(id)}`, { method: 'DELETE' })

/** 下载物品包（skill=zip、agent/workflow=JSON；装前留档/离线分发）：带登录令牌取 blob，避免 window.open 丢 Authorization */
export async function downloadMarketItem (id, name, type) {
  const bt = authToken()
  const res = await fetch(BASE + '/market/' + encodeURIComponent(id || '') + '/download', {
    headers: bt ? { Authorization: 'Bearer ' + bt } : {}
  })
  if (!res.ok) {
    let msg = ''
    try { const data = await res.json(); msg = data && data.msg } catch (e) { /* 非 JSON */ }
    throw new Error(msg || ('下载失败(' + res.status + ')'))
  }
  saveBlob(await res.blob(), (name || 'market-item') + (type === 'skill' ? '.zip' : '.json'))
}

export const listAgents = () => request('/agent/list')

export const listSubAgents = () => request('/agent/sub')

/** 能力名册（登录用户可读）：智能体配置页的「指定内置工具」可选项从这里来，
 *  中文名以工具注册中心为唯一来源，不再前端手抄一张表 */
export const getToolCatalog = () => request('/agent/tool-catalog')

/** 权限档位名册（登录用户可读）：配置页的档位选项、以及「管理员有没有放开这一档」从这里来，
 *  前端不抄第二份档位表（抄了就等于界面上能选一个后端不给的档位） */
export const getPermissionPresets = () => request('/agent/permission-presets')

/** 配置页「跟随默认」当前的默认值（登录用户可读）：{agent.maxToolSteps,
 *  tool.enabled, webSearch.enabled}。值由后端按运行时口径解析后下发，
 *  前端不再判管理员身份去够 /config——那是普通用户 403 的根因（界面上只剩「跟随系统默认」五个字） */
export const getAgentConfigDefaults = () => request('/agent/config-defaults')

export const createAgent = body => request('/agent', { method: 'POST', body: JSON.stringify(body) })

export const updateAgent = (id, body) => request(`/agent/${id}`, { method: 'PUT', body: JSON.stringify(body) })

export const deleteAgent = id => request(`/agent/${id}`, { method: 'DELETE' })

// 批量删除：逐条判权（内置智能体不可删），返回 {succeeded:[id], failed:[{id,name,error}]}
export const batchDeleteAgents = ids =>
  request('/agent/batch-delete', { method: 'POST', body: JSON.stringify({ ids }) })

export const setAgentDefault = id => request(`/agent/${id}/default`, { method: 'POST' })

// 配置版本管理：每次保存落一版快照（人设/知识范围/工具集等调优字段），可查 diff、一键回滚
/** 版本列表（新→旧）：每版 {version,reason,operator,createTime,config,changes:[{field,label,from,to}],current,identical} */
export const listAgentVersions = id => request(`/agent/${id}/versions`)

/** 回滚到历史版本（把该版配置重新应用并落一版新快照，历史不被改写） */
export const rollbackAgent = (id, version) =>
  request(`/agent/${id}/rollback`, { method: 'POST', body: JSON.stringify({ version }) })

/** HTTP 工具集导入预览：解析 OpenAPI 3 规格得到操作清单（与保存同一解析器，预览即所见） */
export const previewAgentHttpTools = spec =>
  request('/agent/http-tools/preview', { method: 'POST', body: JSON.stringify({ spec }) })
