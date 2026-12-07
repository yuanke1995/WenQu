// 工作流（DSL 唯一真源）：编辑 / 运行 / 订阅 / 发布版本 / 凭据 / 知识库管理侧
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { BASE, authToken, authHeaders, request, saveBlob, upload } from './http.js'
import { makeSeqGuard } from './sse.js'

// ---------- 工作流（DSL 唯一真源；画布只是编辑器） ----------
/** 列表：谁建归谁，恒为本人创建的 {mine:[...]}; 每条带 myPermission 与 mine */
export const listWorkflows = () => request('/workflow/list')

/** 节点表单「留空跟随全局」的当前全局值：{chat.temperature, retrieval.minContextScore} */
export const getWorkflowConfigDefaults = () => request('/workflow/config-defaults')

export const getWorkflow = id => request(`/workflow/${id}`)

export const createWorkflow = body => request('/workflow', { method: 'POST', body: JSON.stringify(body) })

export const updateWorkflow = (id, body) => request(`/workflow/${id}`, { method: 'PUT', body: JSON.stringify(body) })

export const deleteWorkflow = id => request(`/workflow/${id}`, { method: 'DELETE' })

/** 导出工作流：{name, description, dsl}——备份 / 跨环境迁移 / 市场上架共用一份格式 */
export const exportWorkflow = id => request(`/workflow/${encodeURIComponent(id)}/export`)

/** 导入工作流：{name?, description?, dsl}（与导出同格式，可来自导出文件或手写 DSL）；创建为自己的草稿 */
export const importWorkflow = body =>
  request('/workflow/import', { method: 'POST', body: JSON.stringify(body) })

/** 校验 + 编译 dry-run：返回 {errors:[], compiled, compileError?, nodeCount, edgeCount} */
export const validateWorkflowDsl = dsl => request('/workflow/validate', { method: 'POST', body: JSON.stringify({ dsl }) })

/** 同步调试运行（LLM/检索耗时可达分钟级，放宽超时）；失败不抛——返回 status=failed 的 run */
export const runWorkflow = (id, inputs) =>
  request(`/workflow/${id}/run`, { method: 'POST', body: JSON.stringify({ inputs }), timeout: 300000 })

/** 异步调试运行——创建即返回 status=queued 的 run，配合 subscribeWorkflowRun 边跑边亮 */
export const runWorkflowAsync = (id, inputs) =>
  request(`/workflow/${id}/run`, { method: 'POST', body: JSON.stringify({ inputs, async: true }) })

/** 取消排队中的运行（仅 queued 可取消；已开始/已结束报错） */
export const cancelWorkflowRun = (id, runId) =>
  request(`/workflow/${id}/run/${runId}/cancel`, { method: 'POST' })

/**
 * 订阅运行进度流（SSE over fetch——EventSource 不能带鉴权头，故用 fetch + reader）。
 * 事件：snapshot（订阅瞬间状态 + 已产生 trace）/ trace（节点完成）/ status（状态迁移）/ done（终态 run 全量）。
 * @returns abort 函数（组件卸载 / 开始新一轮运行前调用）
 */
export function subscribeWorkflowRun (workflowId, runId, onEvent, onError) {
  const controller = new AbortController()
  fetch(`${BASE}/workflow/${workflowId}/run/${runId}/stream`, {
    headers: { Authorization: 'Bearer ' + authToken(), Accept: 'text/event-stream' },
    signal: controller.signal
  }).then(res => {
    if (!res.ok || !res.body) {
      onError && onError(new Error('进度流连接失败(' + res.status + ')'))
      return
    }
    const reader = res.body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''
    let eventName = ''
    // 运行进度流已接进问答那条总线：帧形如 {type,content,seq}，快照自带它覆盖到第几号，
    // 之后重放的那几条（刷新/二次订阅/重试撞上的）按同一个水位丢掉——判据与问答链路共用 makeSeqGuard
    const seqOk = makeSeqGuard()
    const read = () => {
      reader.read().then(({ done, value }) => {
        if (done) { onEvent && onEvent('close', null); return }
        buffer += decoder.decode(value, { stream: true })
        const lines = buffer.split('\n')
        buffer = lines.pop() || ''
        for (const raw of lines) {
          const line = raw.replace(/\r$/, '')
          if (!line) { eventName = ''; continue }          // 空行 = 一个事件结束
          if (line.startsWith(':')) continue               // 心跳注释行
          if (line.startsWith('event:')) { eventName = line.substring(6).trim(); continue }
          if (line.startsWith('data:')) {
            const txt = line.substring(5).trim()
            let frame = null
            try { frame = txt ? JSON.parse(txt) : null } catch (e) { frame = null }
            if (!frame) { onEvent && onEvent(eventName || 'message', null); continue }
            const enveloped = !!frame.type && Object.prototype.hasOwnProperty.call(frame, 'content')
            if (enveloped) {
              if (!seqOk(frame)) continue                  // 快照已含过这条，重复应用会亮两次
              onEvent && onEvent(frame.type, frame.content)
            } else {
              onEvent && onEvent(eventName || 'message', frame)
            }
          }
        }
        read()
      }).catch(e => { if (e.name !== 'AbortError') onError && onError(e) })
    }
    read()
  }).catch(e => { if (e.name !== 'AbortError') onError && onError(e) })
  return () => controller.abort()
}

export const listWorkflowRuns = id => request(`/workflow/${id}/run/list`)

export const getWorkflowRun = (id, runId) => request(`/workflow/${id}/run/${runId}`)

// 内置模板清单（选用即把 dsl 作为新建入参）
export const listWorkflowTemplates = () => request('/workflow/templates')

// 委派编排转工作流：一键把智能体的 subAgentIds 编排转成工作流
export const createWorkflowFromAgent = agentId => request(`/workflow/from-agent/${agentId}`, { method: 'POST' })

// 失败检查点续跑：failed/timeout 且带快照的运行从失败点续跑（同步返回终态 run）
export const resumeWorkflowRun = (id, runId) =>
  request(`/workflow/${id}/run/${runId}/resume`, { method: 'POST', timeout: 300000 })

/** 人工审核：待审批信息（prompt/超时/挂起时刻），无则 null */
export const getWorkflowPendingApproval = (id, runId) => request(`/workflow/${id}/run/${runId}/approval`)

/** 人工审核：裁决并恢复续跑（同步跑完，返回终态 run） */
export const resolveWorkflowApproval = (id, runId, approved) =>
  request(`/workflow/${id}/run/${runId}/approval`, { method: 'POST', body: JSON.stringify({ approved }), timeout: 300000 })

// ---------- 发布与版本 ----------
/** 发布当前草稿为新版本（返回 {id, version, publishedAt, status}）；草稿校验不过会被拒 */
export const publishWorkflow = (id, note) =>
  request(`/workflow/${id}/publish`, { method: 'POST', body: JSON.stringify({ note: note || '' }) })

/** 下线（已发布 → 草稿）：API 触发与智能体绑定随即不可用 */
export const unpublishWorkflow = id => request(`/workflow/${id}/unpublish`, { method: 'POST' })

/** 版本历史（新→旧）：[{version, note, publishedBy, publishedAt, current}] */
export const listWorkflowVersions = id => request(`/workflow/${id}/versions`)

/** 回滚到指定版本：以该版本 DSL 再发一版（返回 {version, rolledBackTo}） */
export const rollbackWorkflow = (id, version) => request(`/workflow/${id}/rollback/${version}`, { method: 'POST' })

// ---------- 定时触发 + 终态回调 ----------
/** 自动化配置（定时 + 回调）：{scheduleEnabled, cron, timezone, nextRunAt, callbackUrl, callbackSecretSet, published} */
export const getWorkflowAutomation = id => request(`/workflow/${id}/automation`)

/** 保存自动化配置：body {scheduleEnabled, cron, timezone, callbackUrl, callbackSecret} */
export const saveWorkflowAutomation = (id, body) =>
  request(`/workflow/${id}/automation`, { method: 'PUT', body: JSON.stringify(body) })

/** 立即触发一次定时运行（跑已发布版本，同步返回终态 run） */
export const runWorkflowScheduleNow = id =>
  request(`/workflow/${id}/schedule/run-now`, { method: 'POST', timeout: 300000 })

// ---------- 批量操作：逐条执行、部分成功是批量固有语义，返回 {succeeded:[id], failed:[{id,name,error}]} ----------
export const batchDeleteWorkflows = ids => request('/workflow/batch-delete', { method: 'POST', body: JSON.stringify({ ids }) })

export const batchPublishWorkflows = (ids, note = '') => request('/workflow/batch-publish', { method: 'POST', body: JSON.stringify({ ids, note }) })

export const batchUnpublishWorkflows = ids => request('/workflow/batch-unpublish', { method: 'POST', body: JSON.stringify({ ids }) })

// ---------- 工作流凭据（http 节点 {{credential:名称}} 引用；个人资产，值加密落库、出参脱敏） ----------
export const listCredentials = () => request('/credential/list')

export const createCredential = body => request('/credential', { method: 'POST', body: JSON.stringify(body) })

export const updateCredential = (id, body) => request(`/credential/${id}`, { method: 'PUT', body: JSON.stringify(body) })

export const deleteCredential = id => request(`/credential/${id}`, { method: 'DELETE' })

/** 新建知识库：{name(必填), embeddingRef(必填), description, icon, queryParams, parseParams, graphEnabled, graphModelRef}；
 *  isDefault 由系统管理（默认库每人一个、系统懒创建），提交会被忽略 */
export const createKnowledgeBase = body => request('/kb', { method: 'POST', body: JSON.stringify(body) })

/** 编辑知识库：仅更新 body 中出现的字段；queryParams 传空串表示清空库级覆盖（恢复跟随内置默认）；isDefault 同上（会被忽略） */
export const updateKnowledgeBase = (id, body) => request(`/kb/${id}`, { method: 'PUT', body: JSON.stringify(body) })

/** 删除知识库（默认库或库内仍有文档时后端会拒绝并返回原因） */
export const deleteKnowledgeBase = id => request(`/kb/${id}`, { method: 'DELETE' })

/** 导出知识库为 zip（纯文件：各文档源文件平铺、按原名，不带清单）并触发浏览器下载 */
export async function exportKnowledgeBase (id, kbName) {
  const r = await fetch(`${BASE}/kb/${id}/export`, { headers: authHeaders() })
  if (!r.ok) {
    let msg = '导出失败'
    try { const j = await r.json(); if (j && j.msg) msg = j.msg } catch (e) { /* 非 JSON 响应保留默认文案 */ }
    throw new Error(msg)
  }
  saveBlob(await r.blob(), (kbName || '知识库') + '.zip')
}

/** 导入资料到知识库：files 可为多篇文档或压缩包（问渠导出的包也在此导入），摊平后逐篇走解析管线；
 *  conflictStrategy: replace(默认)/skip/keepBoth */
export function importKnowledgeBase (kbId, files, conflictStrategy = 'replace') {
  const fd = new FormData()
  asFileList(files).forEach(f => fd.append('file', f))
  return upload(`/kb/${encodeURIComponent(kbId)}/import?conflictStrategy=${encodeURIComponent(conflictStrategy)}`, fd)
}

/** 导入前预览：只展开清单（解包/格式准入/同名冲突），不落库 */
export function previewKnowledgeBaseImport (kbId, files) {
  const fd = new FormData()
  asFileList(files).forEach(f => fd.append('file', f))
  return upload(`/kb/${encodeURIComponent(kbId)}/import/preview`, fd)
}

/** 单文件与多文件两种入参统一成数组（调用方既有传单个 File 的写法，也有传数组的） */
function asFileList (files) {
  if (!files) return []
  return Array.isArray(files) ? files : [files]
}

/** 知识库概览（含体检数据与归档库） */
export const getKbOverview = () => request('/kb/overview')

/** 单库洞察（趋势/Top 文档/未命中/最近活动） */
export const getKbInsights = (id, days = 30) => request(`/kb/${encodeURIComponent(id)}/insights?days=${days}`)

/** 未命中问题（洞察子集） */
export const getKbUnmatched = (id, days = 30) => request(`/kb/${encodeURIComponent(id)}/unmatched?days=${days}`)

/** 绑定该库的智能体（删除影响面） */
export const getKbAgents = id => request(`/kb/${encodeURIComponent(id)}/agents`)

/** 试检索：只走检索/重排链路，不调用聊天模型 */
export const probeKnowledgeBase = (id, body) =>
  request(`/kb/${encodeURIComponent(id)}/probe`, { method: 'POST', body: JSON.stringify(body) })

/** 引用反馈：useful=true/false；差评回流未命中 */
export const feedbackKnowledgeBase = (id, body) =>
  request(`/kb/${encodeURIComponent(id)}/feedback`, { method: 'POST', body: JSON.stringify(body) })

/** 对话引用反馈：kbId 由后端按 knowledgeId/docId 反查 */
export const feedbackKnowledgeByChunk = body =>
  request('/kb/feedback', { method: 'POST', body: JSON.stringify(body) })

/** 记录试检索无命中（只存问题，进未命中列表） */
export const recordKbMiss = (id, body) =>
  request(`/kb/${encodeURIComponent(id)}/miss`, { method: 'POST', body: JSON.stringify(body) })

/** 归档（可恢复；从智能体绑定中摘除） */
export const archiveKnowledgeBase = id => request(`/kb/${encodeURIComponent(id)}/archive`, { method: 'POST' })

export const unarchiveKnowledgeBase = id => request(`/kb/${encodeURIComponent(id)}/unarchive`, { method: 'POST' })

/** 移动文档到知识库；kbId 传空表示移回默认库 */
export const moveDocToKb = (docId, kbId) => request(`/kb/doc/${docId}`, { method: 'PUT', body: JSON.stringify({ kbId: kbId || null }) })

/**
 * 下载文档源文件（个人文件区：取回上传的原始文件）。
 * 走 fetch 带鉴权头取 blob（直接 a[href] 无法带 Authorization/管理员口令），再触发浏览器下载。
 */
export async function downloadDocumentSource (id, fileName) {
  const r = await fetch(`${BASE}/document/${id}/source`, { headers: authHeaders() })
  if (!r.ok) {
    let msg = '下载失败'
    try { const j = await r.json(); if (j && j.msg) msg = j.msg } catch (e) { /* 非 JSON 响应保留默认文案 */ }
    throw new Error(msg)
  }
  saveBlob(await r.blob(), fileName || 'document')
}
