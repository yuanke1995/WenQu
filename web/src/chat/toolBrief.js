// @ts-check
// 工具卡标题摘要、入参/输出格式、运行中实时输出。纯函数，不读 .value。
import { consultNameOf, isDispatchTool } from './consult.js'
import { toolLabel } from './tools.js'

// 团队工具那四个键排在 message 之前：给成员发消息时标题该亮「发给谁」，
// 而不是把消息正文整段搬到卡片标题上（message 只服务 askUser 那种一问一答）。
export const TOOL_BRIEF_KEYS = ['command', 'query', 'path', 'dir', 'filename', 'url', 'kbIds',
  'member_name', 'subject', 'to_member', 'task_id', 'message']
const SKILL_READ_TOOL_NAMES = new Set(['load_skill_through_path', 'read_skill', 'use_skill'])
// 会话/轮次 id 是 UUID：裸显在卡片标题上既不友好也无意义（用户关心的是搜了什么词、读了哪段）。
// 这类字段一律不进摘要；读取类工具因此尾巴留空，标题只留「读取历史对话」。
const ID_BRIEF_KEYS = new Set(['sessionId', 'turnId', 'parentSessionId'])

const bareSkillNameOf = id => {
  const s = String(id || '').trim()
  if (!s) return ''
  const i = s.lastIndexOf('_/')
  if (i > 0) return s.slice(0, i)
  const j = s.lastIndexOf('_')
  return j > 0 ? s.slice(0, j) : s
}

export const oneLine = (s, n) => {
  const x = String(s).replace(/\s+/g, ' ').trim()
  return x.length > n ? x.slice(0, n) + '…' : x
}

/** 团队动作这次拿什么去做：优先成员名/任务标题，其次任务 id；都没有返回空串。 */
const teamActionDetail = obj => {
  for (const k of ['member_name', 'to_member', 'subject', 'task_id']) {
    const v = obj[k]
    if (typeof v === 'string' && v.trim()) return oneLine(v, 40)
  }
  return ''
}

const preparingBrief = t => {
  const n = Number(t.chars) || 0
  const state = n > 0 ? '正在生成 ' + n.toLocaleString() + ' 字' : '正在生成内容'
  return t.brief ? oneLine(t.brief, 40) + ' · ' + state : state
}

const dispatchBrief = t => {
  if (!isDispatchTool(t.name)) return ''
  const who = consultNameOf(t)
  return who ? oneLine(who, 56) : ''
}

const teamBriefOf = (t, obj) => {
  if (t.name !== 'team' || typeof obj.action !== 'string' || !obj.action.trim()) return ''
  const act = toolLabel(obj.action.trim())
  const detail = teamActionDetail(obj)
  return oneLine(detail ? act + ' · ' + detail : act, 56)
}

const skillBriefOf = (t, obj) => {
  if (!SKILL_READ_TOOL_NAMES.has(t.name)) return ''
  const nm = bareSkillNameOf(obj.skillId || obj.skill_id || obj.skill_name || obj.skillName || obj.name)
  return nm ? oneLine(nm, 56) : ''
}

const firstBriefValue = obj => {
  for (const k of TOOL_BRIEF_KEYS) {
    const v = obj[k]
    if (typeof v === 'string' && v.trim()) return oneLine(v, 56)
    if (Array.isArray(v) && v.length) return oneLine(JSON.stringify(v), 56)
  }
  return ''
}

const fallbackBriefOf = obj => {
  for (const k of Object.keys(obj)) { // 兜底：第一个非空字符串字段（跳过 content/newString 等大文本）
    if (k === 'content' || k === 'newString' || ID_BRIEF_KEYS.has(k)) continue
    const v = obj[k]
    if (typeof v === 'string' && v.trim()) return oneLine(v, 56)
  }
  return ''
}

export const toolBrief = t => {
  // 早产卡：入参还在生成，只能报「正在生成多少字」；后端边生成边捞出的 brief 优先
  if (t && t.preparing) return preparingBrief(t)
  if (!t?.args) return ''
  let obj = null
  try { obj = JSON.parse(t.args) } catch (e) { return oneLine(t.args, 56) } // 非 JSON（MCP 兼容）：纯文本截断
  // 派遣助手：标题行亮出「问的是谁」
  const dispatch = dispatchBrief(t)
  if (dispatch) return dispatch
  if (!obj || typeof obj !== 'object') return oneLine(t.args, 56)
  // 统一入口 team(action=…)：动作名是 camelCase 英文，卡片上要换成对应的中文动作名，
  // 再拼上这次动作的关键入参（发给谁 / 任务标题）。只靠下面那张白名单的话，
  // team(action=listTasks) 这类无入参的调用会退化成「第一个非空字符串字段」= 英文 action。
  const team = teamBriefOf(t, obj)
  if (team) return team
  const skill = skillBriefOf(t, obj)
  if (skill) return skill
  const brief = firstBriefValue(obj)
  if (brief) return brief
  // 所有字段都被跳过（如 readConversation 只传了 sessionId）时，绝不能退回整串 args——
  // 那等于把刚跳过的 UUID 又原样吐出来。
  return fallbackBriefOf(obj)
}

export const prettyIo = s => {
  if (s == null || s === '') return ''
  try {
    const o = JSON.parse(s)
    return o && typeof o === 'object' ? JSON.stringify(o, null, 2) : String(s)
  } catch (e) { return String(s) }
}

export const LIVE_TAIL_CHARS = 4000

/** 运行中只展示尾部（避免无界增长）；结束后展示落库的最终全文。 */
export const liveOutput = t => {
  if (t.status === 'start') {
    if (t.preparing) {
      const n = Number(t.chars) || 0
      return n > 0 ? '正在生成内容…（已写入 ' + n.toLocaleString() + ' 字）' : '正在生成内容…'
    }
    if (!t.liveOutput) return ''
    return (t.outputTruncated ? '…（前面输出已省略）\n' : '') + t.liveOutput.slice(-LIVE_TAIL_CHARS)
  }
  return t.result != null ? t.result : ''
}

/** 分支里那一步的一行文案：工具名 + 关键参数，与主管线工具卡同一把尺。 */
export const stepBriefOf = c => {
  if (!c || !c.name) return ''
  const brief = toolBrief(c)
  const label = toolLabel(c.name, c.label)
  return brief ? label + ' · ' + brief : label
}
