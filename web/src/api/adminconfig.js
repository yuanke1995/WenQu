// @ts-check
// 系统配置与知识运营（配置读写 / 知识块维护 / 文档版本 / 检索调试 / 旧版评估）
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request } from './http.js'

/** 追加单条评估 case（差评回流：问题 → 引用过的知识块） */
export const addEvalCase = (question, knowledgeIds) =>
  request('/eval/case', { method: 'POST', body: JSON.stringify({ question, knowledgeIds }) })

/** 知识块详情（引用溯源全文） */
export const getKnowledgeDetail = id => request(`/knowledge/${id}`)

/** 批量删除文档 */
export const batchDeleteDocuments = ids =>
  request('/document/batch/delete', { method: 'POST', body: JSON.stringify({ ids }) })

/** 批量启停用文档 */
export const batchUpdateDocumentStatus = (ids, status) =>
  request('/document/batch/status', { method: 'POST', body: JSON.stringify({ ids, status }) })

/** 文档命中次数统计（{docId: count}） */
export const getDocumentStats = () => request('/document/stats')

/** 模型配置：获取全量（分组 + editable 标记） */
export const getConfig = () => request('/config')

// 配置字段定义：设置页渲染与后端保存校验的唯一定义源（config-schema.json 后端下发，前端不再内置副本）
export const getConfigSchema = () => request('/config/schema')

/** 前端运行时配置（文档上传上限/支持格式等，与后端一致） */
export const getRuntimeConfig = () => request('/config/public')

/**
 * 通用连通性探测（设置页各地址旁的「测试连接」按钮）。
 * 用表单里尚未保存的值真实探测，实现"先测后存"；group=chat|vision|embedding|rerank|keyword|sandbox。
 * 返回 { available, latencyMs, detail }。
 */
export const probeConnectivity = payload =>
  request('/config/probe', { method: 'POST', body: JSON.stringify(payload), timeout: 20000 })

/** 模型配置：保存可编辑项 {"chat":{...},"vision":{...}} */
export const saveConfig = payload => request('/config', { method: 'PUT', body: JSON.stringify(payload) })

/** 恢复指定配置分组为默认值（不触碰 embedding 组与各模型 API Key） */
export const resetConfig = groups =>
  request('/config/reset', { method: 'POST', body: JSON.stringify({ groups }) })

/** 删除一轮对话（按对话组：回答 ID + 其前面的用户问题一起软删除） */
export const deleteMessageGroup = assistantMessageId =>
  request(`/message-group/${assistantMessageId}`, { method: 'DELETE' })

// 切换消息分支版本（编辑重发/重新生成的历史版本回看）：messageId=当前可见版本的消息 ID，delta=-1|1
// 后端把当前分支软删留档、按快照恢复目标版本；返回 {restored}，前端随后重拉会话历史刷新视图
export const switchMessageVariant = (messageId, delta) =>
  request('/message-group/switch', { method: 'POST', body: JSON.stringify({ messageId, delta }) })

/** 按文档列出知识块（知识块预览） */
export const listKnowledgeByDoc = docId => request('/knowledge/list?docId=' + encodeURIComponent(docId))

/** 单个知识块的问答对（解析期生成，只读排查用） */
export const listKnowledgeQa = id => request(`/knowledge/${id}/qa`)

/** 获取无命中问题列表（按频次降序） */
export const getUnmatchedQuestions = () => request('/knowledge/unmatched')

/** 新增知识块（手动补充知识库缺口） */
export const createKnowledge = (title, content, docId) =>
  request('/knowledge', {
    method: 'POST',
    body: JSON.stringify({ title, content, docId: docId || null })
  })

/** 编辑知识块（重新向量化） */
export const updateKnowledge = (id, title, content) =>
  request(`/knowledge/${id}`, {
    method: 'PUT',
    body: JSON.stringify({ title, content })
  })

/** 删除知识块 */
export const deleteKnowledge = id => request(`/knowledge/${id}`, { method: 'DELETE' })

/** 文档版本列表 */
export const listDocumentVersions = id => request(`/document/${id}/versions`)

/** 回滚文档到指定版本 */
export const rollbackDocument = (id, version) =>
  request(`/document/${id}/rollback`, { method: 'POST', body: JSON.stringify({ version }) })

/**
 * 检索调试：分步查看关键词/向量/合并/重排/最终上下文/被排除。
 * opts.sessionId + opts.modelRef 时后端会真实跑一次追问改写，并按「改写词 + 原词」两路合并。
 */
export const debugRetrieval = (question, opts = {}) =>
  request('/debug/retrieval', {
    method: 'POST',
    body: JSON.stringify({
      question,
      sessionId: opts.sessionId || undefined,
      modelRef: opts.modelRef || undefined
    })
  })

/** 检索评估：从历史问答回放生成评估集（scopeKbId 非空时只保留该知识库的期望块） */
export const evalGenerate = (maxCases, scopeKbId) =>
  request('/eval/generate', { method: 'POST', body: JSON.stringify({ maxCases, scopeKbId }) })

/** 检索评估：读取当前评估集 */
export const getEvalSet = () => request('/eval/set')

/** 检索评估：批量参数组对比运行 */
export const runEvaluation = payload =>
  request('/eval/run', { method: 'POST', body: JSON.stringify(payload) })

/** 检索评估：最近一次自动体检报告（无则 null） */
export const getEvalLastReport = () => request('/eval/last-report')

/** 检索评估：立即自动体检（按线上参数全量跑，耗时数十秒） */
export const runEvalAutoCheck = () => request('/eval/run-auto', { method: 'POST', timeout: 300000 })
