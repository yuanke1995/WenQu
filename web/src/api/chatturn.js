// @ts-check
// 一轮问答内的动作：附件 / 插话 / 停止 / 目标 / 计划 / 审批 / 文档状态
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request, upload } from './http.js'

/** 聊天附件上传（onProgress 接收 0-100 百分比）：返回 {fileId,name,mime,size}，问答请求只带 fileId */
export function uploadChatAttachment(file, onProgress) {
  const fd = new FormData()
  fd.append('file', file)
  return upload('/chat/attachment', fd, onProgress)
}

/**
 * 游客附件上传（免登录分享链路）：返回形态与登录态一致（{fileId,name,mime,size}），但打的是
 * {@code /share/{token}/attachment}——那个端点按 {@code share-visitor:{visitorId}} 落盘，
 * 于是每个访客各有自己的目录。**不能复用** {@code /chat/attachment}：那条按登录 uid 分目录，
 * 而游客没有登录 uid，所有访客会挤进同一个目录，彼此的 fileId 都能 stat 到。
 * <p>服务端要求发布者已开启「允许游客上传附件」，未开启时返回明确错误（不静默丢弃）。
 */
export function uploadShareAttachment(token, visitorId, file, onProgress) {
  const fd = new FormData()
  fd.append('file', file)
  return upload(`/share/${encodeURIComponent(token)}/attachment?visitorId=${encodeURIComponent(visitorId)}`, fd, onProgress)
}

/**
 * 游客提交回答反馈（👍/👎，可选文字）：发布者在公开链接上唯一拿得到的内容质量信号。
 * <p>不能走登录态的 {@code /feedback}——那条按 RequestUser.uid() 校验归属，游客没有登录 uid，一律 403。
 * 服务端按访客 uid 校验：由 messageId 取回消息，再比对消息所属会话是否属于该访客。
 */
/** 游客回答提问卡（人在回路）：归属按「提问行 → 会话 → 访客」两跳认，见后端 guestAnswerAsk。
 *  答案送回当前那条还开着的 SSE 流里正在阻塞的工具线程，本轮继续，不另起一轮。 */
export const answerShareAsk = (token, askId, visitorId, payload) =>
  request(`/share/${encodeURIComponent(token)}/ask-user/${encodeURIComponent(askId)}?visitorId=${encodeURIComponent(visitorId)}`, {
    method: 'POST',
    body: JSON.stringify(payload || {})
  })

/** 游客待答提问（刷新或换设备后把卡片取回来） */
export const listSharePendingAsks = (token, sessionId, visitorId) =>
  request(`/share/${encodeURIComponent(token)}/ask-user/pending?sessionId=${encodeURIComponent(sessionId)}&visitorId=${encodeURIComponent(visitorId)}`)

/** 游客裁决计划卡：与提问卡同一套两跳归属（卡片行记发布者 uid，不能按 uid 认） */
export const answerSharePlan = (token, planApprovalId, visitorId, payload) =>
  request(`/share/${encodeURIComponent(token)}/deep/plan-approval/${encodeURIComponent(planApprovalId)}?visitorId=${encodeURIComponent(visitorId)}`, {
    method: 'POST',
    body: JSON.stringify(payload || {})
  })

/** 游客待批计划（刷新后取回卡片与版本链） */
export const listSharePendingPlans = (token, sessionId, visitorId) =>
  request(`/share/${encodeURIComponent(token)}/deep/plan-approval/pending?sessionId=${encodeURIComponent(sessionId)}&visitorId=${encodeURIComponent(visitorId)}`)

export const submitShareFeedback = (token, payload) =>
  request(`/share/${encodeURIComponent(token)}/feedback`, {
    method: 'POST',
    body: JSON.stringify(payload || {})
  })

/**
 * 批量问「这些 fileId 的字节还在不在」：返回 {live:[fileId]}。
 * 编辑卡/输入框的内联附件 chip 用它把「已失效」这三个字落到证据上——不在盘上才叫失效，
 * 只是这一端没拿到凭据不叫（服务端保留期默认 24h，刷新页面只需 0 秒）。
 */
export const checkChatAttachmentsLive = fileIds =>
  request('/chat/attachment/live', { method: 'POST', body: JSON.stringify(fileIds || []) })

/**
 * 批量上传（onProgress 接收 0-100 百分比；description/visionRef 可选，应用到所有文件）。
 * 尾两个参数（visionRef / force）走 rest 收集：调用方仍按位置传，签名不必变成对象，
 * 但声明参数保持 5 个以内（规模闸门）。
 */
export function uploadDocumentsBatch(files, onProgress, description, kbId, ...tail) {
  const [visionRef, force = false] = tail
  const fd = new FormData()
  files.forEach(f => fd.append('file', f))
  if (description) fd.append('description', description)
  if (kbId) fd.append('kbId', kbId)
  if (visionRef) fd.append('visionRef', visionRef)
  if (force) fd.append('force', 'true')
  return upload('/document/upload/batch', fd, onProgress)
}

/** 网页 URL 导入（后端抓取 HTML 快照入库，fileType=url；抓取耗时较长，超时放宽到 60s） */
export const importDocumentFromUrl = (url, description, kbId) => {
  const q = new URLSearchParams({ url })
  if (description) q.append('description', description)
  if (kbId) q.append('kbId', kbId)
  return request('/document/import-url?' + q.toString(), { method: 'POST', timeout: 60000 })
}

/** 批量重解析 */
export const batchReparseDocuments = (ids, kbId) =>
  request('/document/batch/reparse', { method: 'POST', body: JSON.stringify({ ids, kbId }) })

/** 运行中插话（steer）：本轮还在跑时补一句方向。这句话交给框架会话自己送进正在跑的那一轮，生效点是
 *  下一次模型调用之前（工具循环由框架持有，掐不断正在执行的这一步）；本轮收尾时模型还没收上的，
 *  会随 done 回落、由前端自动作为下一句发出。
 *  可带图片（data URL）与文档附件（fileId，正文由服务端按号现读）——与本轮提问同一套校验。
 *  返回 {accepted, messageId}，false=没有在跑的轮 / 不是本人的轮 / 框架不收（单条最长 800 字），
 *  调用方把内容放回输入框即可 */
export const steerChatTurn = (sessionId, text, images = [], attachments = []) =>
  request('/chat/steer', {
    method: 'POST',
    body: JSON.stringify({
      sessionId, text,
      ...(images && images.length ? { images } : {}),
      ...(attachments && attachments.length ? { attachments } : {})
    })
  })

/** 插话排队（服务端持有）：生成中先入队、不发请求；刷新后由队列投影恢复。附件随行落库，drain 时一并送出。 */
export const enqueueSteer = (sessionId, text, images = [], attachments = []) =>
  request('/chat/steer/queue', {
    method: 'POST',
    body: JSON.stringify({
      sessionId, text,
      ...(images && images.length ? { images } : {}),
      ...(attachments && attachments.length ? { attachments } : {})
    })
  })

/** 插话队列投影：还在排队与已送出等模型听到的条目。 */
export const steerQueueList = sessionId =>
  request(`/chat/steer/queue?sessionId=${encodeURIComponent(sessionId)}`)

/** 队列里某一条立即发送（送进正在跑的那一轮；没有活轮时留在队列里）。 */
export const steerQueued = (sessionId, itemId) =>
  request(`/chat/steer/queue/${encodeURIComponent(itemId)}/steer`, {
    method: 'POST',
    body: JSON.stringify({ sessionId })
  })

/** 丢弃队列里还在排队的一条（已送出的等模型听到，不能假装撤回）。 */
export const dropQueued = (sessionId, itemId) =>
  request(`/chat/steer/queue/${encodeURIComponent(itemId)}?sessionId=${encodeURIComponent(sessionId)}`,
    { method: 'DELETE' })

/** 服务端停止本轮：真停——掐断生成流、后续工具不再执行、已生成内容按「已停止本轮」落库，并解开正在
 *  等的人工裁决（审批/提问/计划），使该会话立刻能发下一问。与 abort 本地通道不同：通道断开在等人作答时
 *  的语义是后台继续跑完。返回 {stopped}，false=该会话此刻并没有在跑的轮。仅本轮发起者本人可停 */
export const stopChatTurn = sessionId =>
  request('/chat/stop', { method: 'POST', body: JSON.stringify({ sessionId }) })

/** 会话当前任务清单（writeTodo 整表覆盖的那一份）：切会话/刷新后输入框上方那条「任务清单」据此回显。
 *  带 turnId 时读该轮在事件账本里的最后一份：旧的已批准计划在后续轮次/刷新后仍能显示它那一轮的 N/M。
 *  返回 {todos:{turnId,items:[{content,status}],updatedAt}} 或 null */
export const getSessionTodosApi = (sessionId, turnId = '') =>
  request(`/session/${encodeURIComponent(sessionId)}/todos`
    + (turnId ? `?turnId=${encodeURIComponent(turnId)}` : ''))

/** 目标模式：创建目标（对齐 DSH：只有一句目标原文，没有验收标准、没有启动策略）。
 *  建行即开跑，系统自己跨轮推进到完成；轮数上限只是兜底安全阈值，不是给用户的预算。
 *  返回目标视图模型 {goalId,status,objective,round,maxRounds,hint,endReason,blockedReason,live,createdAt,startedAt,endedAt}。
 *  多余的入参忽略（老调用方仍会多传两个）。 */
export const startGoalApi = (sessionId, objective, agentId) =>
  request('/chat/deep', {
    method: 'POST',
    body: JSON.stringify({ sessionId, objective, agentId: agentId || null })
  })

/** 目标模式：目标动作。action=pause（停止）|resume（继续）|edit（改目标原文，带 objective）|cancel（取消）|delete（删除记录）。
 *  返回目标视图模型（摘要条/目标卡直接可用）。 */
export const goalActionApi = (goalId, action, extra) =>
  request(`/chat/deep/${encodeURIComponent(goalId)}`, {
    method: 'POST',
    body: JSON.stringify({ action, ...(extra || {}) })
  })

/** 目标模式：会话里还活着的目标（RUNNING/PAUSED；切会话、刷新时条子与目标卡的回捞入口，
 *  重启/换副本后 live:false + DB 那份）。返回 {goal:视图模型|null} */
export const getPendingGoalApi = sessionId =>
  request(`/chat/deep/pending?sessionId=${encodeURIComponent(sessionId)}`)

/** 目标模式：会话当前/最近一条目标（含已达成/已删除的终态记录；读 DB 不读框架）。
 *  注意形状与上面那个不同：**直接返回视图模型**（没有 goal 那一层套），没有目标时 data 为 null */
export const getSessionGoalApi = sessionId =>
  request(`/chat/session/${encodeURIComponent(sessionId)}/deep`)

/** 目标模式：按 goal_id 聚合的过程账本（过程面板深链，一个目标覆盖多轮）。
 *  返回 [{id,type,turnId,payload,at}] 正序 */
export const getGoalEventsApi = (sessionId, goalId) =>
  request(`/chat/session/${encodeURIComponent(sessionId)}/deep/events?goalId=${encodeURIComponent(goalId)}`)

/** 工具执行审批（人在回路）：裁决 approval_required 事件下发的请求；仅本轮用户本人可批。
 *  scope='session' = 「本次会话都允许」：同一工具在本次会话内不再弹卡（后端按工具名登记） */
export const approveToolCall = (approvalId, approved, scope) =>
  request(`/tool-approval/${encodeURIComponent(approvalId)}`, {
    method: 'POST',
    body: JSON.stringify(scope === 'session' ? { approved, scope: 'session' } : { approved })
  })

/** 智能体提问（人在回路）：回答 ask_user 事件下发的结构化提问；仅本轮用户本人可答，答案作为工具结果回给模型。
 *  answers 为与问题下标对齐的答案数组（一卡多问批量提交）；单问题也可传单元素数组 */
export const answerAgentAsk = (askId, answers) =>
  request(`/ask-user/${encodeURIComponent(askId)}`, { method: 'POST', body: JSON.stringify({ answers }) })

/** 忽略智能体提问：不作答，让智能体带着「这一题用户没回答」继续推进（与超时同语义） */
export const ignoreAgentAsk = askId =>
  request(`/ask-user/${encodeURIComponent(askId)}`, { method: 'POST', body: JSON.stringify({ ignore: true }) })

/** 待答提问（卡片恢复入口）：列本人该会话仍挂起的 askUser 提问卡。
 *  返回 {items:[{askId,questions,timeoutMs,remainingMs,createdAt,expired,live}]}；
 *  live=false 表示唤醒句柄已随进程重启消失，作答送不到智能体 */
export const listPendingAsks = sessionId =>
  request(`/ask-user/pending?sessionId=${encodeURIComponent(sessionId)}`)

/** 执行计划裁决（计划模式，人在回路）：批准可带编辑后的计划全文（空串=按模型原稿执行）；
 *  拒绝（approved:false）=本轮终止。仅本轮用户本人可裁决 */
export const resolvePlanApproval = (planApprovalId, approved, plan = '') =>
  request(`/deep/plan-approval/${encodeURIComponent(planApprovalId)}`, { method: 'POST', body: JSON.stringify({ approved, plan }) })

/** 执行计划「继续对话」取代：用户带着修改意见继续对话，本版计划作废（服务端随即收口本轮，前端随后
 *  把那条意见作为用户消息发出，新一轮按意见重做计划）。意见全文一并带上，落在待办终态的 answer 里。
 *  仅本轮用户本人可裁决 */
export const supersedePlanApproval = (planApprovalId, feedback = '') =>
  request(`/deep/plan-approval/${encodeURIComponent(planApprovalId)}`, { method: 'POST', body: JSON.stringify({ supersede: true, plan: feedback }) })

/** 执行计划「同一轮退回重出」（计划模式，人在回路）：用户不满意本版，带上修改意见让模型在同一轮内
 *  产出下一版（可反复），消息流不新增气泡；返回后新一轮计划仍走 deep_plan_delta / deep_plan_approval 事件。
 *  仅本轮用户本人可裁决 */
export const revisePlanApproval = (planApprovalId, feedback = '') =>
  request(`/deep/plan-approval/${encodeURIComponent(planApprovalId)}`, { method: 'POST', body: JSON.stringify({ revise: true, plan: feedback }) })

/** 待批准计划（卡片恢复入口）：列本人该会话仍挂起的执行计划批准卡。
 *  返回 {items:[{planApprovalId,plan,versions:[{plan,feedback}],timeoutMs,remainingMs,createdAt,expired,live}]}；
 *  versions=本轮退回重出的版本链（feedback=产出该版的用户意见）；live=false 表示唤醒句柄已随进程重启消失，
 *  批准送不到模型 */
export const listPendingPlans = sessionId =>
  request(`/deep/plan-approval/pending?sessionId=${encodeURIComponent(sessionId)}`)

/** 知识块级启停用（status: 0=生效 1=停用，停用后不参与召回） */
export const updateKnowledgeStatus = (id, status) =>
  request(`/knowledge/${id}/status`, { method: 'PUT', body: JSON.stringify({ status }) })

/** 跨文档全局搜索知识块（含已停用，管理端排查用） */
export const searchKnowledge = keyword =>
  request('/knowledge/search?keyword=' + encodeURIComponent(keyword))

/** 文档启停用：status 0 生效 / 1 弃用 */
export const updateDocumentStatus = (id, status) =>
  request(`/document/${id}/status`, { method: 'PUT', body: JSON.stringify({ status }) })

/** 文档重解析 */
export const reparseDocument = id =>
  request(`/document/${id}/reparse`, { method: 'POST' })

export const refreshConfigDocument = (id, autoRefresh, refreshCron) =>
  request(`/document/${id}/refresh-config?autoRefresh=${autoRefresh}${refreshCron ? `&refreshCron=${encodeURIComponent(refreshCron)}` : ''}`, { method: 'PUT' })

/** 文档解析队列状态（排队 / 执行 / 作废计数）：上传只登记任务，解析由后台队列推进。
 *  kbId 传当前库时只统计该库的任务（页头指标不串库），不传=全平台 */
export const getDocumentQueueStats = (kbId) => request('/document/queue/stats' + (kbId ? `?kbId=${encodeURIComponent(kbId)}` : ''))

/** 作废（终态失败）解析任务清单：文档管理页「作废」胶囊下钻，列出 status=4 的任务明细 */
export const getDocumentDeadTasks = (kbId) => request('/document/queue/dead' + (kbId ? `?kbId=${encodeURIComponent(kbId)}` : ''))

/** 删除一条解析任务（清理已无意义的作废/孤儿任务行） */
export const deleteParseTask = (taskId) => request(`/document/queue/task/${taskId}`, { method: 'DELETE' })
