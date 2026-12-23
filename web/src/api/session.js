// @ts-check
// 会话：新建 / 历史 / 压缩摘要 / 只读分享 / 列表与置顶重命名 / 归属工作区
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request, said } from './http.js'

/** 新建会话 */
// 新建对话的目标工作区：由侧栏工作区行的「+」/ 工作区页入口设置。
// 为什么放在这里而不是让调用方传参：newSession() 的唯一调用点在 chat/useChatEngine.js
// （对话引擎内部），侧栏与它没有直接引用关系；用一个显式的 setter 比让引擎去读 store 少一层耦合。
// 未设置 = 显式不挂工作区（传 __none__）：顶部「新建对话」落进顶栏「会话」。
const NO_PROJECT = '__none__'

let newSessionProjectId = ''

export const setNewSessionProject = id => { newSessionProjectId = id || '' }

// 只读：侧栏乐观插入会话时要判断它该落进哪个工作区（见 store.markSessionActive）
export const getNewSessionProject = () => newSessionProjectId

export const newSession = () => {
  const target = newSessionProjectId || NO_PROJECT
  return request('/session/new?projectId=' + encodeURIComponent(target), { method: 'POST' })
}

/** 获取会话历史 */
export const getHistory = (sid, opts) => request(`/session/${sid}`, opts)

/**
 * 手动压缩会话上下文（/compact、摘要弹窗的「带要求重新压缩」）：早期对话并入摘要，为后续提问腾出空间。
 * instruction 为这一次摘要的附加要求（可空）：后端把它并进框架的摘要提示词，只作用这一次压缩、不留到之后的轮。
 * 后端就地压缩最长等 120s，故超时给到 300s——默认 30s 会把正常等待误判成超时。
 */
export const compactSessionApi = (sid, instruction = '') =>
  request(`/session/${sid}/compact`, { method: 'POST', body: JSON.stringify({ instruction }), timeout: 300000 })

/** 会话当前那份滚动摘要（对话流「已压缩上下文」分隔线点开）：{summary, summaryTokens, untilSeq, keepTurns}。
 *  会话只有一份摘要、每次压缩往后滚，所以从哪条分隔线点进来看到的都是生效中的这一版 */
export const sessionHistorySummaryApi = sid => request(`/session/${sid}/history-summary`)

// ==================== 会话只读分享（链接持有者可看，不可续聊） ====================
/** 查询分享状态（仅会话所有者）：{enabled, token, visitCount, lastVisitAt} */
export const getSessionShare = sid => request(`/session/${sid}/share`)

/** 开启（或重新生成）分享链接：停止后重新开启会换新 token，旧链接立即失效 */
export const enableSessionShare = sid =>
  said(request(`/session/${sid}/share`, { method: 'POST' }), { k: 'row', sid, shared: 1 })

/** 停止分享：链接立即失效 */
export const disableSessionShare = sid =>
  said(request(`/session/${sid}/share`, { method: 'DELETE' }), { k: 'row', sid, shared: 0 })

/** 公开只读页（免登录）：按 token 取会话标题与消息 */
export const getSharedSession = token => request(`/share/session/${encodeURIComponent(token)}`)

/** 我分享过的全部会话（分享管理页）：含 enabled/orphaned/visitCount/lastVisitAt */
export const listMySessionShares = () => request('/session-shares')

/** 按会话停用分享（分享管理页用；会话已删除的悬空记录同样可停，故不走 /session/{id}/share） */
export const stopShareBySession = sid =>
  said(request(`/session-shares/${encodeURIComponent(sid)}`, { method: 'DELETE' }), { k: 'row', sid, shared: 0 })

/** 彻底清除一条**已停止**的分享记录（生效中的后端会拒 400，须先停止分享） */
export const purgeShareRecord = sid =>
  request(`/session-shares/${encodeURIComponent(sid)}/record`, { method: 'DELETE' })

/**
 * 列出会话（游标分页）：首页不传 cursor；后续页传上一页返回的 nextCursor。
 * keyword 按标题/消息内容模糊搜索（分页同样生效）。
 * 返回 {items, nextCursor, hasMore, groupCounts:{pinned,today,week,earlier}, total}
 */
export const listSessions = (keyword = '', cursor = '', size, projectId = '') => {
  const qs = []
  if (keyword) qs.push('keyword=' + encodeURIComponent(keyword))
  if (cursor) qs.push('cursor=' + encodeURIComponent(cursor))
  if (size) qs.push('size=' + size)
  // 工作区过滤：工作区 id / __unassigned__（真没挂工作区）/ __nospace__（没挂工作区+兜底容器）；空 = 全部
  if (projectId) qs.push('projectId=' + encodeURIComponent(projectId))
  return request('/sessions' + (qs.length ? '?' + qs.join('&') : ''))
}

/** 回前台增量对齐：since 毫秒后的变更/移除会话与各工作区计数 */
export const getSessionDelta = since =>
  request('/sessions/delta?since=' + encodeURIComponent(String(since || 0)))

/** 置顶/取消置顶会话 */
export const pinSession = (sid, pinned) =>
  said(request(`/session/${sid}/pin`, { method: 'PUT', body: JSON.stringify({ pinned }) }),
    { k: 'row', sid, isPinned: pinned ? 1 : 0 })

/** 收藏/取消收藏会话 */
export const favoriteSession = (sid, favorite) =>
  said(request(`/session/${sid}/favorite`, { method: 'PUT', body: JSON.stringify({ favorite }) }),
    { k: 'row', sid, isFavorite: favorite ? 1 : 0 })

/** 重命名会话 */
export const renameSessionApi = (sid, title) =>
  said(request(`/session/${sid}/rename`, { method: 'PUT', body: JSON.stringify({ title }) }),
    { k: 'row', sid, title })

/** 会话级模型覆盖（聊天页切换模型即存；model 传空串=清除覆盖回到个人默认） */
export const updateSessionModelApi = (sid, model) =>
  request(`/session/${sid}/model`, { method: 'PUT', body: JSON.stringify({ model }) })

/** 会话级权限档位：research=仅可查看 / standard=工作区内修改 / autonomous=完全权限；空串=跟随智能体 */
export const setSessionPermission = (sid, preset) =>
  request(`/session/${sid}/permission`, { method: 'PUT', body: JSON.stringify({ preset: preset || '' }) })

/** 读取会话已存的模型覆盖（切到列表未加载的会话时按需恢复选择器） */
export const getSessionModelApi = sid => request(`/session/${sid}/model`)

/** 当前会话所属工作区摘要：头部标识 + 会话级权限档位。没挂工作区的会话仍返回（projectId 为空）；
 *  工作区已不存在/非本人会话返回 data=null */
export const getSessionWorkspace = sid => request(`/session/${sid}/workspace`)

/** 移动会话到其他工作区（连同其产物一起改归属）；projectId 空串 = 摘掉归属 */
export const moveSessionProject = (sid, projectId) =>
  said(request(`/session/${sid}/project`, { method: 'PUT', body: JSON.stringify({ projectId: projectId || '' }) }),
    { k: 'row', sid, projectId: projectId || '' })

/** 移动单个产物到其他工作区；projectId 空串 = 摘掉归属 */
export const moveArtifactProject = (id, projectId) =>
  request(`/artifact/${id}/project`, { method: 'PUT', body: JSON.stringify({ projectId: projectId || '' }) })

/** 删除会话（MySQL 软删除 + Redis 清理） */
export const deleteSessionApi = sid =>
  said(request(`/session/${sid}`, { method: 'DELETE' }), { k: 'drop', ids: [sid] })

/** 批量删除会话（按 ID 列表，软删除） */
export const batchDeleteSessionsApi = ids =>
  said(request('/sessions/batch-delete', { method: 'POST', body: JSON.stringify({ ids }) }), { k: 'drop', ids })

/** 归档会话（移出主列表，到个人设置「归档管理」找回） */
export const archiveSessionApi = sid =>
  said(request(`/session/${sid}/archive`, { method: 'PUT' }), { k: 'archive', sid })

/** 恢复归档会话（回到主列表） */
export const unarchiveSessionApi = sid => request(`/session/${sid}/unarchive`, { method: 'PUT' })

/** 归档列表（分页）：{items, hasMore, nextCursor} */
export const listArchivedSessions = (keyword = '', cursor = null, size = 20) => {
  const q = new URLSearchParams({ size: String(size) })
  if (keyword) q.set('keyword', keyword)
  if (cursor != null) q.set('cursor', String(cursor))
  return request(`/session-archives?${q.toString()}`)
}

/** 归档会话总数：{count} */
export const countArchivedSessions = () => request('/session-archives/count')

/** 永久删除归档会话（ids 批量 / all=true 删全部；物理删除不可恢复） */
export const purgeArchivedSessions = (ids = [], all = false) =>
  request('/session-archives/purge', { method: 'POST', body: JSON.stringify({ ids, all }) })

/** 文档列表 */
export const listDocuments = kbId => request('/document/list' + (kbId ? '?kbId=' + encodeURIComponent(kbId) : ''))
