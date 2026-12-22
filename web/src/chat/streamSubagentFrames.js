// @ts-check
// 子智能体分支步骤帧（纯函数 + 注入）：派遣卡上的「当前步骤」与迷你时间线、完整过程抽屉的帧累积。
// 帧形如 {i, agent, type, content}；i 在咨询这条通路上恒为 0，归行只能认 agent 名字。

/**
 * @param msg 本轮回答消息
 * @param raw 帧载荷
 * @param {object} ctx 注入项（含下面这些纯函数与滚动）
 * @param {Function} ctx.isDispatchTool 派遣工具判定
 * @param {Function} ctx.consultNameOf 咨询名
 * @param {Function} ctx.stepBriefOf 步骤摘要
 * @param ctx.onScroll 跟随滚动
 */
const applySubagentLiveText = (msg, o, ctx) => {
  const all = Array.isArray(msg.toolCalls) ? msg.toolCalls : []
  const dispatchOf = x => ctx.isDispatchTool(x.name) && x.status === 'start'
  let card = o.agent
    ? [...all].reverse().find(x => dispatchOf(x) && ctx.consultNameOf(x) === o.agent)
    : null
  if (!card) {
    const running = all.filter(dispatchOf)
    // 没有名字可认（或名字没落到）时，只有一支在跑才敢认领：两支并发认领错就是张冠李戴
    if (running.length === 1) card = running[0]
  }
  if (!card) return
  const text = typeof o.content === 'string' ? o.content : String(o.content ?? '')
  if (!text) return
  if (o.type === 'thinking') card._liveThinking = (card._liveThinking || '') + text
  else card._liveText = (card._liveText || '') + text
  // 上限与正文同样的量级：直播是「看得见它在写」，不是把整篇留在过程消息里
  if (card._liveText && card._liveText.length > 20000) card._liveText = card._liveText.slice(-20000)
  if (card._liveThinking && card._liveThinking.length > 20000) card._liveThinking = card._liveThinking.slice(-20000)
  ctx.onScroll()
}

const isPreparingFrame = o => {
  if (o.type !== 'tool_status') return false
  try {
    const pc = typeof o.content === 'string' ? JSON.parse(o.content) : o.content
    return !!(pc && pc.preparing)
  } catch (e) { /* 载荷残缺：当正式帧处理 */ }
  return false
}

const applyPreparingLive = (msg, o, ctx) => {
  const card = [...(Array.isArray(msg.toolCalls) ? msg.toolCalls : [])].reverse()
    .find(x => ctx.isDispatchTool(x.name) && x.status === 'start' && ctx.consultNameOf(x) === o.agent)
  if (!card) return
  try {
    const pc = typeof o.content === 'string' ? JSON.parse(o.content) : o.content
    card._live = ctx.stepBriefOf(pc)
    ctx.onScroll()
  } catch (e) { /* 忽略 */ }
}

const accumulateFrame = (any, o, content, ctx) => {
  const key = (o.type || '') + '|' + content.slice(0, 200)
  any._frameKeys = any._frameKeys instanceof Set ? any._frameKeys : new Set()
  if (any._frameKeys.has(key)) return
  any._frameKeys.add(key)
  any._frames = Array.isArray(any._frames) ? any._frames : []
  any._frames.push({ t: o.type || '', c: content })
  if (any._frames.length > 240) any._frames.splice(0, any._frames.length - 240)
  ctx.onScroll()
}

const applySubagentFrames = (msg, o, ctx) => {
  const all = Array.isArray(msg.toolCalls) ? msg.toolCalls : []
  const dispatchOf = x => ctx.isDispatchTool(x.name) && x.status === 'start' && ctx.consultNameOf(x) === o.agent
  let any = [...all].reverse().find(dispatchOf)
  if (!any) {
    const running = all.filter(x => ctx.isDispatchTool(x.name) && x.status === 'start')
    if (running.length === 1) any = running[0]
  }
  if (!any) return false
  const content = typeof o.content === 'string' ? o.content : JSON.stringify(o.content ?? '')
  // 早产工具卡（preparing）只是「入参还在生成」的进度帧，不是这一步的正式起止：
  // 进抽屉会与随后的 start/done 各画一行，一次调用变成三帧（start 行还永远停在转圈）
  if (isPreparingFrame(o)) {
    // 进度仍要更新卡头那行「当前步骤」，但不进完整过程抽屉
    applyPreparingLive(msg, o, ctx)
    return true
  }
  // 完整过程的直播帧：关键帧全量累积进派遣卡的 _frames，「完整过程」抽屉直播就吃它。
  // 同一帧可能经两条路各到一遍（SSE 直发 + 总线扇出），按类型+内容前缀去重；上限 240 帧，超出丢最早。
  // tool_status 之外的新帧型（检索/产物/提醒/待裁决）在这里只进抽屉，下面的迷你时间线逻辑不变。
  accumulateFrame(any, o, content, ctx)
  return false
}

const pushSubagentStep = (card, c) => {
  card._steps = Array.isArray(card._steps) ? card._steps : []
  card._steps.push({
    name: String(c.name || ''),
    label: String(c.label || ''),
    ms: Number(c.elapsedMs) || 0,
    denied: false,
    st: c.status === 'error' ? 'error' : 'done'
  })
  // 与后端 subChat.steps 同一把尺：时间线只留最近 20 步，更早的看步数就够了
  if (card._steps.length > 20) card._steps.splice(0, card._steps.length - 20)
  if (card._live) card._live = ''
}

const applySubagentToolStatus = (msg, o, ctx) => {
  if (o.type !== 'tool_status' || !o.agent) return
  const c = typeof o.content === 'string' ? JSON.parse(o.content) : o.content
  if (!c || !c.name) return
  const terminal = c.status === 'done' || c.status === 'error'
  if (c.status !== 'start' && !terminal) return
  const list = Array.isArray(msg.toolCalls) ? msg.toolCalls : []
  let card = [...list].reverse()
    .find(x => ctx.isDispatchTool(x.name) && x.status === 'start' && ctx.consultNameOf(x) === o.agent)
  // 名字查不到（助手清单那条旁路没落到）时，只有一支在跑才敢认领：两支并发认领错就是张冠李戴
  if (!card) {
    const running = list.filter(x => ctx.isDispatchTool(x.name) && x.status === 'start')
    if (running.length === 1) card = running[0]
  }
  if (!card) return
  if (c.status === 'start') {
    card._live = ctx.stepBriefOf(c)
    return
  }
  pushSubagentStep(card, c)
}

export const applySubagentStep = (msg, raw, ctx) => {
  try {
    const o = typeof raw === 'string' ? JSON.parse(raw) : raw
    if (!o || (!o.agent && !o.branch && !o.i)) return
    // 子轮<b>正文</b>（token/thinking）：与「步骤」帧同一个消费口，但落点是卡片上的实时正文，
    // 不是过程抽屉。此前这两类帧根本不上翻，父轮卡只能显示「跑了 N 步」——这一支写什么都不见。
    if (o.type === 'token' || o.type === 'thinking') {
      applySubagentLiveText(msg, o, ctx)
      return
    }
    if (!o.agent) return
    if (applySubagentFrames(msg, o, ctx)) return
    applySubagentToolStatus(msg, o, ctx)
  } catch (e) { /* 忽略 */ }
}
