// @ts-check
// 系统设置页的展示口径（从 SettingsPage.vue 抽出）：导航短名、间隔/时间/时长/倒计时格式化、
// 邮件投递状态与列定义。
//
// 抽出理由：这些函数被导航、运行状态表、执行日志表、邮件弹窗四处共用，
// 且「毫秒 ↔ 人话」的换算口径必须全页一致（间隔写 0 = 暂停是后端约定）。

/** 分组导航短名 */
export const NAV_LABELS = {
  chat: '对话模型', retrieval: '检索设置',
  tool: '工具调用', webSearch: '联网搜索',
  ratelimit: '配额与限流', maintenance: '定时任务',
  sandbox: '沙盒', debug: '调试设置'
}

/** 导航短名优先；未登记的分组回退到 schema 面板标题的中文主干（取「（」前的主体） */
export function groupLabelOf(key, panels) {
  return NAV_LABELS[key]
    || ((panels.find(p => p.key === key)?.title || key).split(/[（(]/)[0].trim() || key)
}

export function fmtInterval(ms) {
  if (ms == null) return '—'
  if (ms <= 0) return '已暂停'
  if (ms % 86400000 === 0) return (ms / 86400000) + ' 天'
  if (ms % 3600000 === 0) return (ms / 3600000) + ' 小时'
  if (ms % 60000 === 0) return (ms / 60000) + ' 分钟'
  if (ms % 1000 === 0) return (ms / 1000) + ' 秒'
  return ms + ' ms'
}

/** 执行日志里的时间是 LocalDateTime 序列化出的 ISO 串（表列只到分钟） */
export const fmtTs = s => (s ? String(s).replace('T', ' ').slice(0, 16) : '—')

/** 任务快照里的时间是纪元毫秒（后端快照统一毫秒，倒计时按同一锚点算）——别与 fmtTs 混用 */
export function fmtEpoch(ms) {
  if (!ms) return '—'
  const d = new Date(ms)
  const p = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

export function fmtDuration(ms) {
  if (ms == null) return '—'
  if (ms < 1000) return ms + 'ms'
  if (ms < 60000) return (ms / 1000).toFixed(1) + 's'
  return Math.floor(ms / 60000) + 'm' + Math.round((ms % 60000) / 1000) + 's'
}

export function fmtCountdown(due, serverNow) {
  if (!due) return '—'
  const left = due - (serverNow || Date.now())
  if (left <= 0) return '即将触发'
  if (left < 60000) return Math.ceil(left / 1000) + ' 秒内'
  if (left < 3600000) return Math.ceil(left / 60000) + ' 分钟内'
  if (left < 86400000) return Math.ceil(left / 3600000) + ' 小时内'
  return Math.ceil(left / 86400000) + ' 天内'
}

export const mailLogStatusText = s => ({ pending: '待投递', success: '已送达', exhausted: '已耗尽', skipped: '未发送' }[s] || s)

export const mailLogCols = [
  { title: '时间', key: 'time', width: 92 },
  { title: '收件人', dataIndex: 'to', key: 'to', width: 190, ellipsis: true },
  { title: '主题', dataIndex: 'subject', key: 'subject', ellipsis: true },
  { title: '状态', key: 'status', width: 86 },
  { title: '重试', dataIndex: 'attempts', key: 'attempts', width: 56 },
  { title: '原因', key: 'error', width: 170 }
]
