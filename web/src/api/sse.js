// @ts-check
// SSE 读流内核与事件派发：空闲看门狗、终态闸门、序号去重、逐行解析
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { CHAT_EVENT_CB } from '../chat/eventContract.generated.js'
import { authToken, raiseUnauthorized } from './http.js'

/**
 * SSE 事件表（登录态与游客分享共用）由后端 RunEventType 生成，
 * 见 chat/eventContract.generated.js；新增事件只改后端枚举再跑生成器。
 * 终止事件 done / error 刻意不进表：两条链路的收尾语义不同。
 */

/**
 * 「这一帧要不要应用」的序号守卫（主链路与分享链路共用一条判据）。
 * <p>总线给每帧带本轮单调 seq，接流首帧 snapshot 自带它已覆盖到第几号。此后任何 seq ≤ 水位的帧
 * 都是重放（前端重试、同一轮二次接流、通知型事件与状态镜像撞车）——文本增量另有 pos 兜着，
 * 而产物、编排步、人在回路卡片这类「应用一次就多一行」的事件只能靠这里收口。
 * 不经总线的老帧没有 seq，不参与判断，照常派发。
 */
export function makeSeqGuard (floorStart) {
  let floor = Number.isFinite(floorStart) ? floorStart : -1
  return d => {
    if (d.type === 'snapshot') {
      const n = readSnapshotSeq(d.content)
      if (n != null && n > floor) floor = n
      return true
    }
    if (Number.isFinite(d.seq)) {
      if (d.seq <= floor) return false
      floor = d.seq
    }
    return true
  }
}

/** 快照里「已覆盖到第几号事件」——接流首帧自带的去重水位 */
export function readSnapshotSeq (content) {
  if (!content) return null
  try {
    const s = typeof content === 'string' ? JSON.parse(content) : content
    const n = Number(s && s.seq)
    return Number.isFinite(n) ? n : null
  } catch (e) { return null }
}

/** 解析一行 SSE `data:` → 事件对象；心跳注释行/非 JSON/无 type 一律返回 null */
export function parseChatEvent (line) {
  if (!line.startsWith('data:')) return null
  try {
    const d = JSON.parse(line.slice(5).trim())
    return d && d.type ? d : null
  } catch (e) {
    console.warn('[SSE] JSON 解析失败，已忽略该行:', e.message)
    return null
  }
}

/**
 * 把一条非终止事件派发给 handlers 上对应的回调（回调没传即忽略——分享页就不关心工具卡与审批）。
 * handlers 直接复用调用方的 options 对象：本表的值就是其中的回调键名，不再另立一份映射字面量。
 * 第二个参数是整条事件：文本增量带 pos（该增量应用后的权威字符数），接流的用户要靠它丢掉快照已含的那一片。
 */
export function dispatchChatEvent (d, handlers) {
  const name = CHAT_EVENT_CB[d.type]
  if (!name) { console.warn('[SSE] 未识别事件类型:', d.type); return false }
  if (typeof handlers[name] === 'function') {
    handlers[name](d.content == null ? '' : d.content, d)
  }
  return true
}

/**
 * SSE 读流内核（发起问答与断线接流共用一条读流逻辑）。
 * <p>{@code start(signal)} 由调用方给出、返回 fetch 的 Promise；内核只管三件事：
 * 空闲看门狗（含页面隐藏时停表）、终态闸门（一条流最多收尾一次）、逐行解析派发。
 * signal 用于停止生成（外部 AbortController.abort()）；
 * idleTimeoutMs：服务端排队/挂起超过该时长未推任何数据即中断并报错（默认 120s），
 * 避免 UI 永久转圈；收到任意数据自动重置计时。
 */
export function streamChatSse (start, opts) {
  const { onDone, onError, signal, idleTimeoutMs = 120000 } = opts
  if (typeof onError !== 'function' || typeof onDone !== 'function') return
  // start 会在本函数返回前同步发起请求，这里取到的就是这次接流实际带上的令牌
  const token = authToken()

  const inner = new AbortController()
  let idleTimedOut = false
  let idleTimer = null
  // 页面隐藏（切后台/切标签）时暂停看门狗。iOS Safari 切后台 30s+ 会冻结 JS 定时器，
  // 回前台时 setTimeout 立即到期 → 误判「长时间未收到响应」而报错。
  // 正确处理是**冻结期间不计超时**（隐藏时停表、回前台重新给满），
  // 而不是放宽 idleTimeoutMs —— 放宽会让真正的服务端卡死迟迟不报。
  let idlePaused = false
  const armIdle = () => {
    clearTimeout(idleTimer)
    if (idlePaused) return          // 隐藏期间不重置计时：冻结时长不该算进超时
    idleTimer = setTimeout(() => {
      idleTimedOut = true
      inner.abort()
    }, idleTimeoutMs)
  }
  const stopIdle = () => clearTimeout(idleTimer)
  // 隐藏时收表，回前台补满整段
  const onVisibility = () => {
    if (document.visibilityState === 'hidden') { idlePaused = true; stopIdle() }
    else if (idlePaused) { idlePaused = false; if (!ended) armIdle() }
  }
  document.addEventListener('visibilitychange', onVisibility)
  if (signal) {
    if (signal.aborted) inner.abort()
    else signal.addEventListener('abort', () => inner.abort())
  }
  // 终态闸门：整条流最多收尾一次，所有终态路径统一走这里。
  let ended = false
  let donePayload = null
  // 协议终态帧：某些通道（如 /chat/resume）没有可接续的轮时，以一条约定帧宣告结束并立即关流。
  // 由通道适配层用 opts.isTerminalEvent(frame) 声明；派发完这条帧即安静收尾，不按断线上报。
  const isTerminalEvent = d => typeof opts.isTerminalEvent === 'function' && opts.isTerminalEvent(d)
  const finishQuietly = () => {
    ended = true
    stopIdle()
    document.removeEventListener('visibilitychange', onVisibility)
    try { inner.abort() } catch (e) { /* 已结束 */ }
  }
  // kind 区分失败性质，供 UI 决定文案与「重试」语义：
  //   'spoken'      —— 服务端 error 帧里那句人话（额度／限流／无响应／没启动都由后端说过一遍）。
  //                    再按文本分类一遍会把它落进兜底那句「生成失败，可重试或更换模型」，
  //                    后端挑好的指引就白写了——原样显示才是这一类的正确用法。
  //   'interrupted' —— 断线/读失败/连接被掐断/idle 超时。**后端已把半程回答按截断态落库**
  //                    （TurnRecorder.persistPartialAnswer，尾部带「⏹ 中断」标记），
  //                    所以「重试」= 重新生成本轮，后端会软删那条截态回答并挂进同一版本组。
  //   'aborted'     —— 用户主动停止（signal abort），属正常结束。
  //   其他/未传      —— 本地这条流出问题（fetch 抛错、非 2xx 响应体里的 msg），才需要按文本分类。
  // 断线重连：内核本身**不自动重发**——重发整个 POST /chat 会被后端当成一轮全新问答（重复落库+重复计费）。
  // 接流走 resumeChat() 那条通道：后端一轮的执行已与连接解耦（ChatRunBus），它按事件序号只送快照之后的增量。
  const end = (err, kind) => {
    if (ended) return
    ended = true
    stopIdle()
    document.removeEventListener('visibilitychange', onVisibility)
    if (err) onError(err, kind)
    else onDone(donePayload)
  }

  start(inner.signal).then(res => {
    if (!res.ok) {
      if (res.status === 401) raiseUnauthorized(token)
      res.json().then(d => end(d?.msg || '请求失败: ' + res.status)).catch(() => end('请求失败: ' + res.status))
      return
    }
    armIdle()
    const reader = res.body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''
    // 接流去重的水位：总线给每一帧都带本轮单调 seq，快照自带它已覆盖到第几号。
    // 快照之后任何 seq ≤ 水位的帧都是重放（前端重试、二次接流、通知型事件与镜像撞车），
    // 文本增量另有 pos 兜着，而产物/编排步/人在回路卡片这类「应用一次就多一行」的事件只能这样收。
    // 不经总线的老帧没有 seq —— 不参与判断，照常派发。
    const seqOk = makeSeqGuard(opts.seqFloor)
    const read = () => {
      reader.read().then(({ done, value }) => {
        // 流关闭但从未收到 done/error 事件：连接被中间层/服务端提前掐断，
        // 按失败上报（fail-loud），不能假装正常结束把半截回答留在屏上
        if (done) {
          end(donePayload !== null ? undefined : '连接被提前关闭，回答未正常结束，请重试', 'interrupted'); return
        }
        armIdle() // 收到数据（任意字节）即视为存活
        buffer += decoder.decode(value, { stream: true })
        const lines = buffer.split('\n')
        buffer = lines.pop() || ''
        for (const line of lines) {
          // Spring SseEmitter 输出 "data:{...}"（冒号后无空格），需兼容带/不带空格两种
          const d = parseChatEvent(line)
          if (!d) continue
          if (d.type === 'done') { donePayload = d.content; end(); return } // content 为 {sources,related,finalImages,degradations,…} JSON 字符串
          if (d.type === 'error') { end(d.content || '回答失败', 'spoken'); return }
          if (!seqOk(d)) continue              // 快照已含过这条事件，重复应用会多出一行
          dispatchChatEvent(d, opts)
          if (isTerminalEvent(d)) { finishQuietly(); return }
        }
        read()
      }).catch(e => {
        // 空闲看门狗超时按"可重试错误"上报；用户主动停止（signal abort）按正常结束处理
        if (idleTimedOut) end('长时间未收到响应，连接已中断，请重试', 'interrupted')
        else if (e.name === 'AbortError') end()
        else end('读取失败: ' + e.message, 'interrupted')
      })
    }
    read()
  }).catch(e => {
    // 同一道闸门收尾：用户主动停止按正常结束（onDone 无载荷 → 前端收尾为「已停止生成」），
    // 空闲超时与其它错误按可重试错误上报。
    if (e.name === 'AbortError') end(idleTimedOut ? '长时间未收到响应，连接已中断，请重试' : undefined, idleTimedOut ? 'interrupted' : undefined)
    else end('请求失败: ' + e.message, 'interrupted')
  })
}
