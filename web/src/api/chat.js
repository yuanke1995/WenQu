// @ts-check
// 问答主链路：发起一轮问答 / 断线接流 / 探测在跑轮 / 团队成员轮直播
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { BASE, authHeaders, request, parseLooseJson } from './http.js'
import { streamChatSse } from './sse.js'

/**
 * 流式聊天（SSE）：发起一轮问答。
 * signal 用于停止生成（外部 AbortController.abort()）
 * deepThink=true 时后端先流式输出思考过程（thinking / thinking_done 事件）
 */
export function sendQuestion (sessionId, question, images = [], opts = {}) {
  const {
    // on* 回调不逐个解构：非终止事件由 dispatchChatSse 内核按 CHAT_EVENT_CB 直接从 opts 取，
    // 新增事件只改那张表。这里只解构请求体要用的字段。
    deepThink = false, reasoningLevel = '', agentId = '', model = '', attachments = [], skills = [],
    mentions = [], historyRefs = [], regenerate = false, replaceMessageId = '',
    editMessageId = '', planMode = false, fromSteer = false, planBaseId = ''
  } = opts
  return streamChatSse(signal => fetch(`${BASE}/chat`, {
    method: 'POST',
    headers: authHeaders(),
    body: JSON.stringify({
      sessionId, question, images, deepThink,
      // 计划模式（人在回路）：true=本轮先产出执行计划，经用户批准/编辑后再正式回答
      planMode: planMode || undefined,
      // 重新计划血缘：旧计划批准 ID。服务端据此把上一版计划与该轮进度拼进本轮提示词，
      // 并把血缘落进新计划记录；空=不是重新计划
      planBaseId: planBaseId || undefined,
      // 思考强度档位（低/中/高/超高/极致）：仅在模型库登记了支持档位时由界面给出，空串=用模型默认档位
      reasoningLevel: reasoningLevel || '',
      agentId: agentId || '', model: model || '',
      // 重新生成/自动重试的重发标记：后端跳过用户消息重复落库（该问题已随上一轮请求入库）
      regenerate: regenerate || undefined,
      // 重新生成时被替换的旧回答消息 ID：新回答落库前先软删它，历史里只留最新一版
      replaceMessageId: replaceMessageId || undefined,
      // 编辑重发：被编辑的用户消息 ID。后端把该消息起的旧分支软删留档（可切换回看），编辑内容作为新分支重新生成
      editMessageId: editMessageId || undefined,
      // 文档类附件（[{name,mime,data}]，data 为 dataURL，服务端解析文本注入上下文）与本轮指定技能名
      attachments: Array.isArray(attachments) && attachments.length ? attachments : undefined,
      skills: Array.isArray(skills) && skills.length ? skills : undefined,
      // 输入框 @ 引用（[{type:'kb'|'doc'|'agent', id, name}]）：kb 收窄本轮检索范围、doc 强制前置其内容、agent 临时委派本轮作答（服务端校验可见性）
      mentions: Array.isArray(mentions) && mentions.length ? mentions : undefined,
      // 输入框 # 历史引用（[{messageId}]）：服务端按会话归属校验并查库回填内容，前置进本轮上下文
      historyRefs: Array.isArray(historyRefs) && historyRefs.length ? historyRefs : undefined,
      // 插话续发标记：这句话是上一轮跑到一半时补的方向。后端据此跳过用户消息重复落库，
      // 并在那句话后面补一句上下文声明。必须在这里点名——请求体是按白名单拼的，
      // 少这一行调用方传了也到不了后端
      fromSteer: fromSteer || undefined
    }),
    signal
  }), opts)
}

/**
 * 接流协议的终态帧：首帧 snapshot 说这一轮不在跑（running!==true）时，服务端发完即关流，
 * 这是「没有可接续的轮」的正常收场，不是断线（传输层据此安静结束，不触发断线重挂）。
 */
const isResumeNoneSnapshot = d => {
  if (!d || d.type !== 'snapshot') return false
  try {
    const snap = typeof d.content === 'string' ? JSON.parse(d.content) : d.content
    return !!snap && snap.running !== true
  } catch (e) {
    return false
  }
}

/**
 * 断线重连接流：把这条新通道挂到该会话<b>正在跑的那一轮</b>上（后端 ChatRunBus 扇出）。
 * 第一帧是 snapshot（本轮已产出的正文/过程独白/思考/工具卡片/时间线/引用/产物/计划/任务清单，
 * 外加阶段文案这类状态事件的最后一份），此后只送快照之后的增量事件，收尾照常规走 done/error。
 * 没有正在跑的轮、或那一轮不是本人发起的，后端送 snapshot{running:false} 后立即关闭——
 * 调用方据此走普通的历史回显，不会留下一个空转的进行中气泡。
 */
export function resumeChat (sessionId, opts = {}) {
  return streamChatSse(signal => fetch(
    `${BASE}/chat/resume?sessionId=${encodeURIComponent(sessionId)}`,
    { method: 'GET', headers: authHeaders(), signal }
  ), { ...opts, isTerminalEvent: isResumeNoneSnapshot })
}

/** 探测：该会话是否还有一轮在跑（有才值得开一条接流通道，省一次「什么都没有」的流） */
export const getChatRun = sid => request(`/chat/run?sessionId=${encodeURIComponent(sid)}`, { timeout: 8000 })

/**
 * 团队成员轮直播：订阅某位成员<b>正在跑的那一轮</b>。
 * <p>为什么要有这条通道：成员轮由框架唤醒在后台起跑、没有请求线程，它的 SSE 出口是一次性的收集型通道
 * （写完即丢）。成员会话页因此只能等整轮跑完读历史——看到的是「一次性蹦出来的结果」。
 * 后端在起跑那一刻开了直播台，这条 GET 就是观众席：第一帧 snapshot 带这一段已产生的全部帧
 * （按原顺序），之后逐帧增量，事件名与主问答<b>完全同一套</b>（token/thinking/tool_status/
 * approval_required/artifact… 直到 done），所以前端用的是同一个派发器。
 * <p>没有在跑的轮时后端回 204 / 空流：调用方读不到 snapshot 即按「没有直播」退回历史，不当错误。
 * {@code onSnapshot} 拿到的参数是 {sessionId, done, frames:[{event,data,seq}]}。
 */
export function subscribeMemberLive (memberSessionId, opts = {}) {
  const { onSnapshot, onDone, onError, idleTimeoutMs = 180000 } = opts
  if (typeof onSnapshot !== 'function' || typeof onDone !== 'function') return
  // 首帧 snapshot 在这里先被拿走（帧要按原顺序逐条派发），之后的增量走主问答同一个派发器
  return streamChatSse(signal => fetch(
    `${BASE}/team/member/${encodeURIComponent(memberSessionId)}/live`,
    { method: 'GET', headers: authHeaders(), signal }
  ), {
    ...opts,
    idleTimeoutMs,
    onSnapshot: (content) => {
      const snap = parseLooseJson(content)
      // 快照里的帧逐条按主问答同一套回调派发；派发完再通知调用方「补完了」
      const frames = snap && Array.isArray(snap.frames) ? snap.frames : []
      for (const f of frames) {
        if (!f || !f.event) continue
        opts.onFrame && opts.onFrame(f.event, f.data == null ? '' : f.data, f)
      }
      onSnapshot(snap || { sessionId: memberSessionId, done: false, frames: [] })
    },
    onDone: (payload) => onDone(payload),
    onError: (err, kind) => { if (onError) onError(err, kind) },
    seqFloor: -1
  })
}
