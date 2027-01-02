// @ts-check
/** 外部回调文案与状态口径（用户可见文案禁用开发术语） */

export const EVENT_META = {
  'agent.turn.finished': {
    label: '轮次结束',
    desc: '用户或 API 密钥发起的一轮问答结束（含用户停止与失败）',
    idempotent: 'turnId / messageId',
    recommended: true
  },
  'run.finished': {
    label: '运行结束',
    desc: '开放运行进入终态（完成 / 失败 / 停止）',
    idempotent: 'runId'
  },
  'approval.required': {
    label: '审批挂起',
    desc: '工具或操作需要人工确认，轮次挂起等待（只带工具名与摘要，不带完整入参）',
    idempotent: 'approvalId'
  },
  'approval.resolved': {
    label: '审批结果',
    desc: '审批被批准、拒绝、超时或撤销时通知',
    idempotent: 'approvalId + 结果'
  },
  'askuser.required': {
    label: '提问挂起',
    desc: '智能体向用户提问、等待回答时立即通知',
    idempotent: 'askId'
  },
  'askuser.resolved': {
    label: '提问结果',
    desc: '用户已回答或等待超时时通知',
    idempotent: 'askId'
  },
  'webhook.test': {
    label: '测试事件',
    desc: '仅「发送测试」触发，不参与重试与连续失败计数',
    idempotent: 'deliveryId'
  }
}

export const EVENT_ORDER = [
  'agent.turn.finished', 'approval.required', 'approval.resolved',
  'askuser.required', 'askuser.resolved', 'run.finished'
]

export const SOURCE_META = {
  scheduled: '定时任务',
  workflow: '工作流 / 子智能体 / 团队成员',
  team: '团队成员轮',
  share: '分享游客'
}

export const DELIVERY_STATUS = {
  success: { label: '已送达', tone: 'ok' },
  pending: { label: '重试中', tone: 'warn' },
  sending: { label: '发送中', tone: 'info' },
  failed: { label: '失败', tone: 'bad' },
  exhausted: { label: '已耗尽', tone: 'bad' }
}

export const SUB_STATUS = {
  active: { label: '正常', tone: 'ok' },
  paused: { label: '已暂停', tone: 'bad' }
}

/** 格式化时间：ISO → 本机简短时间 */
export function fmtTime (iso) {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return String(iso)
  const pad = n => String(n).padStart(2, '0')
  const now = new Date()
  const sameDay = d.toDateString() === now.toDateString()
  const hm = `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
  return sameDay ? hm : `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${hm}`
}

/** 相对时间（最近送达这类状态胶囊用） */
export function relTime (iso) {
  if (!iso) return '尚未送达'
  const t = new Date(iso).getTime()
  if (Number.isNaN(t)) return '尚未送达'
  const diff = Math.max(0, Date.now() - t)
  if (diff < 60_000) return '刚刚'
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`
  return `${Math.floor(diff / 86_400_000)} 天前`
}

/** 把测试结果翻译成人话 */
export function testMessage (r) {
  if (!r) return ''
  if (r.ok) return `测试送达 · HTTP ${r.status} · ${r.durationMs} ms · 已按当前密钥签名`
  if (!r.status) return `连接失败：${r.error || '请检查回调地址与网络'}`
  if (r.status === 400 || r.status === 401 || r.status === 403 || r.status === 404) {
    return `接收方拒绝（HTTP ${r.status}）：请检查地址、鉴权与请求格式`
  }
  return `接收方异常（HTTP ${r.status} · ${r.durationMs} ms）`
}


/** Node.js 验签片段（对接指引展示） */
export const VERIFY_SNIPPET = `// raw 为请求体原始字节，不要先 JSON.parse 再 stringify
const parts = header.split(',')
const t = parts[0].slice(2)
const sigs = parts.slice(1).filter(x => x.startsWith('v1=')).map(x => x.slice(3))
const expect = crypto.createHmac('sha256', secret).update(t + '.' + raw).digest('hex')
const fresh = Math.abs(Date.now() / 1000 - Number(t)) <= 300
const ok = fresh && sigs.some(v =>
  crypto.timingSafeEqual(Buffer.from(v), Buffer.from(expect)))
// 密钥轮换窗口内会有两个 v1，任一匹配即通过`
