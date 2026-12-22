// @ts-check
// 检索索引运维、回收站、成员与部门
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request, saveBlob, authHeaders, BASE } from './http.js'

// ==================== 检索索引运维（管理员：设置 · 定时任务 · 运行状态页签） ====================
/** 关键词索引状态：indexedCount 与 mysqlCount 对比可发现索引漂移 */
export const searchIndexStats = () => request('/search-index/stats')

/** 关键词索引全量重建（后台执行，可通过 stats 观察 indexedCount 增长） */
export const searchIndexReindex = () => request('/search-index/reindex', { method: 'POST', timeout: 120000 })

/** 清空关键词索引全部文档（下次解析/重解析会增量写回） */
export const searchIndexClear = () => request('/search-index', { method: 'DELETE' })

/** 向量索引诊断：库门字段是否就绪 / 存量向量是否已带 ACL 标签（仅管理员） */
export const vectorDiagnose = kbId =>
  request(`/document/vector-diagnose?kbId=${encodeURIComponent(kbId)}`, { timeout: 120000 })

/** 同模型重建库向量（DROP 索引后按当前绑定重新向量化写回，异步；存量向量补 ACL 标签 / 修复 schema 用） */
export const rebuildKbVectors = kbId =>
  request(`/document/rebuild-kb?kbId=${encodeURIComponent(kbId)}`, { method: 'POST' })

/** 补齐文档图片描述：解析时未描述成功的图片后台补描述并回写知识块（重新向量化+索引同步） */
export const backfillDescriptions = id =>
  request(`/document/${encodeURIComponent(id)}/backfill-descriptions`, { method: 'POST', timeout: 120000 })

/** 设置文档标签（逗号分隔；空串=清空）。供智能体检索标签收窄（knowledgeTags）与文档筛选用 */
export const setDocumentTags = (id, tags) =>
  request(`/document/${encodeURIComponent(id)}/tags?tags=${encodeURIComponent(tags)}`, { method: 'PUT' })

/** 知识库健康度：按库聚合文档态分布/块规模/未向量化 + 全局索引漂移信号（仅管理员，只读） */
export const documentHealth = () => request('/document/health', { timeout: 60000 })

/** 启动答案级评测（异步）：每条用例检索→生成回答→评判模型打忠实度/相关性；caseIds 可只测坏题 */
export const runAnswerEval = (caseCount, caseIds) =>
  request('/eval/answer/run', { method: 'POST', body: JSON.stringify({ caseCount, caseIds }), timeout: 60000 })

/** 答案级评测进度与最近报告（running=true 时按 progress 展示；report 含逐条得分与问题说明，history 为最近 10 期摘要） */
export const answerEvalReport = () => request('/eval/answer/report')

// ==================== 回收站（软删保留内容：恢复 / 彻底删除 / 清空） ====================
/** 回收站列表（kbId 空=全部；默认库并入 kb_id 为空的历史行，最近 500 条） */
export const listRecycleDocuments = kbId =>
  request('/document/recycle' + (kbId ? `?kbId=${encodeURIComponent(kbId)}` : ''))

/** 从回收站恢复（同名冲突/所属库已删除时后端拒绝） */
export const restoreDocument = id => request(`/document/${encodeURIComponent(id)}/restore`, { method: 'POST' })

/** 彻底删除（物理清除向量/块/源文件/图片/版本，不可恢复） */
export const purgeDocument = id => request(`/document/${encodeURIComponent(id)}/purge`, { method: 'POST' })

/** 清空回收站（按库；无管理权限的文档后端跳过并计数） */
export const purgeRecycleBin = kbId =>
  request(`/document/recycle/purge?kbId=${encodeURIComponent(kbId)}`, { method: 'POST', timeout: 120000 })

/** 批量恢复（逐个校验，失败项回传原因） */
export const batchRestoreRecycled = ids =>
  request('/document/recycle/batch/restore', { method: 'POST', body: JSON.stringify({ ids }), timeout: 120000 })

/** 批量彻底删除（只认回收站行，生效文档不会被删） */
export const batchPurgeRecycled = ids =>
  request('/document/recycle/batch/purge', { method: 'POST', body: JSON.stringify({ ids }), timeout: 120000 })

/** 删除文档 */
export const deleteDocument = id => request(`/document/${id}`, { method: 'DELETE' })

export const listDepartments = () => request('/department/list')

export const listUsers = () => request('/user/list')

/** 成员域概览（成员管理页首屏统计条）：在册/启用/未分配部门/今日登录/在途邀请/临期授权/认证方式分布/部门人数 */
export const getUserOverview = () => request('/user/overview')

/** 成员分页查询（成员管理页主列表·服务端分页）：关键字/部门/状态/认证方式/角色来源在库侧过滤。
 *  status 允许 0，判空只认 undefined/空串，别写成 falsy；
 *  authSource=local 表示只看本地账号（无外部身份绑定），否则为认证源 id；
 *  roleSource=manual|idp 按角色授予来源过滤。 */
/** 成员分页的筛选条件 → 查询串（每项只在有值时上送；status 允许 0，判空只认 undefined/null/空串） */
/** @param {{ kw?: string, departmentId?: string, status?: number | string, locked?: boolean, minFail?: number, inactiveDays?: number, loggedInToday?: boolean, authSource?: string, roleSource?: string, unassigned?: boolean, page: number, size: number }} filters */
const userPageQuery = ({ kw, departmentId, status, locked, minFail, inactiveDays, loggedInToday,
  authSource, roleSource, unassigned, page, size }) => {
  const q = new URLSearchParams({ page: String(page), size: String(size) })
  if (kw) q.set('kw', kw)
  if (departmentId) q.set('departmentId', departmentId)
  if (status !== undefined && status !== null && status !== '') q.set('status', String(status))
  if (locked) q.set('locked', 'true')
  if (minFail) q.set('minFail', String(minFail))
  if (inactiveDays) q.set('inactiveDays', String(inactiveDays))
  if (loggedInToday) q.set('loggedInToday', 'true')
  if (authSource) q.set('authSource', authSource)
  if (roleSource) q.set('roleSource', roleSource)
  if (unassigned) q.set('unassigned', 'true')
  return q
}

/** 成员分页查询（成员管理页主列表·服务端分页）：关键字/部门/状态/认证方式/角色来源在库侧过滤。
 *  status 允许 0，判空只认 undefined/空串，别写成 falsy；
 *  authSource=local 表示只看本地账号（无外部身份绑定），否则为认证源 id；
 *  roleSource=manual|idp 按角色授予来源过滤。 */
/** @param {{ kw?: string, departmentId?: string, status?: number | string, locked?: boolean, minFail?: number, inactiveDays?: number, loggedInToday?: boolean, authSource?: string, roleSource?: string, unassigned?: boolean, page?: number, size?: number }} [filters] */
export const pageUsers = (filters = {}) => {
  const f = { page: 1, size: 20, ...filters }
  return request(`/user/page?${userPageQuery(f)}`)
}

/** 批量操作成员：action=setDepartment|addRoles|setStatus；逐条独立成败，返回 {succeeded, failed:[{uid,reason}]} */
export const batchUsers = body => request('/user/batch', { method: 'POST', body: JSON.stringify(body) })

/** 导出成员名单 CSV（当前筛选条件）。走 fetch + blob，与项目其它导出同一套写法 */
export const exportUsersCsv = async (params = {}) => {
  const q = new URLSearchParams()
  if (params.kw) q.set('kw', params.kw)
  if (params.departmentId) q.set('departmentId', params.departmentId)
  if (params.status !== undefined && params.status !== null && params.status !== '') q.set('status', String(params.status))
  if (params.authSource) q.set('authSource', params.authSource)
  if (params.roleSource) q.set('roleSource', params.roleSource)
  if (params.unassigned) q.set('unassigned', 'true')
  if (params.loggedInToday) q.set('loggedInToday', 'true')
  const res = await fetch(`${BASE}/user/export?${q}`, { headers: authHeaders() })
  if (!res.ok) throw new Error(`导出失败(${res.status})`)
  saveBlob(await res.blob(), `wenqu-members-${new Date().toISOString().slice(0, 10)}.csv`)
  return true
}

export const createDepartment = body => request('/department', { method: 'POST', body: JSON.stringify(body) })

export const updateDepartment = (id, body) => request(`/department/${encodeURIComponent(id)}`, { method: 'PUT', body: JSON.stringify(body) })

export const deleteDepartment = id => request(`/department/${encodeURIComponent(id)}`, { method: 'DELETE' })

export const createUser = body => request('/user', { method: 'POST', body: JSON.stringify(body) })

export const updateUser = (uid, body) => request(`/user/${encodeURIComponent(uid)}`, { method: 'PUT', body: JSON.stringify(body) })

export const deleteUser = uid => request(`/user/${encodeURIComponent(uid)}`, { method: 'DELETE' })
