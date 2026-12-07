// @ts-check
// 定时任务页的纯函数：cron 生成与反解析、人类可读周期、时间格式化与相对时间。
//
// 抽出理由：约 260 行、零响应式状态、零 DOM——它们是「怎么把 5 段 cron 说成人话」这一件事，
// 与列表加载、编辑器表单、执行历史抽屉都无关。摊在 1600 行 SFC 里时，
// 改一条周期文案要在模板与七八个函数之间翻找。

/** 星期表：0=周日（与 cron 的 dow 同口径） */
export const WEEK = [
  { v: 1, label: '一' }, { v: 2, label: '二' }, { v: 3, label: '三' }, { v: 4, label: '四' },
  { v: 5, label: '五' }, { v: 6, label: '六' }, { v: 0, label: '日' }
]

export const pad2 = n => String(n).padStart(2, '0')

/** 'HH:mm' → [h, m]（坏值回落 09:00） */
export const parseTime = t => {
  const [h, m] = String(t || '09:00').split(':').map(Number)
  return [Number.isFinite(h) ? h : 9, Number.isFinite(m) ? m : 0]
}

/** 星期集合 → cron dow 段（连续 ≥3 天折成 a-b） */
export const formatDow = days => {
  const s = [...new Set(days)].sort((a, b) => a - b)
  if (s.length === 7) return '*'
  const out = []
  for (let i = 0; i < s.length; i++) {
    let j = i
    while (j + 1 < s.length && s[j + 1] === s[j] + 1) j++
    if (j - i >= 2) out.push(`${s[i]}-${s[j]}`)
    else for (let k = i; k <= j; k++) out.push(String(s[k]))
    i = j
  }
  return out.join(',')
}

/** cron dow 段 → 星期数组（认不出返回 null） */
export const expandDow = s => {
  const out = []
  for (const part of String(s).split(',')) {
    const m = part.match(/^(\d)-(\d)$/)
    if (m) {
      let a = Number(m[1]); const b = Number(m[2])
      while (a !== b) { out.push(a); a = (a + 1) % 7 }
      out.push(b)
    } else if (/^\d$/.test(part)) {
      out.push(Number(part))
    } else return null
  }
  return [...new Set(out)].sort((a, b) => a - b)
}

/** 可视化编辑器状态 → 5 段 cron（高级模式直接用用户输入） */
export const cronOf = form => {
  const [h, m] = parseTime(form.time)
  if (form.scheduleType === 'daily') return `${m} ${h} * * *`
  if (form.scheduleType === 'weekly') {
    const days = formatDow(form.weekdays)
    return `${m} ${h} * * ${days || '*'}`
  }
  if (form.scheduleType === 'monthly') return `${m} ${h} ${form.monthDay || 1} * *`
  if (form.scheduleType === 'interval') {
    const n = Math.max(1, Number(form.intervalValue) || 1)
    return form.intervalUnit === 'minute' ? `*/${n} * * * *` : `${m} */${n} * * *`
  }
  return String(form.advancedCron || '').trim()
}

export const isCronValid = cron => String(cron || '').split(/\s+/).filter(Boolean).length === 5

/** 星期数组 → 「每周一至周五」这类人话 */
export const humanWeekdays = days => {
  const s = [...days].sort((a, b) => a - b)
  if (!s.length) return '每周'
  if (s.length === 7) return '每天'
  if (s.join(',') === '1,2,3,4,5') return '每周一至周五'
  return '每周' + s.map(d => WEEK.find(w => w.v === d)?.label || '').join('、')
}

const humanDow = dow => {
  if (dow === '*' || dow === '1-7' || dow === '0-6') return '每天'
  if (dow === '1-5') return '工作日'
  const days = expandDow(dow)
  if (!days) return '每周'
  if (days.length === 7) return '每天'
  if (days.join(',') === '1,2,3,4,5') return '工作日'
  return '每周' + days.map(d => WEEK.find(w => w.v === d)?.label || '').join('、')
}

/** 「每 N 分钟 / 每小时（第 M 分）/ 每 N 小时（第 M 分）」这三种纯间隔形态 */
const intervalWords = parts => {
  const [mi, ho, dom, mon, dow] = parts
  const allDay = dom === '*' && mon === '*' && dow === '*'
  if (!allDay) return ''
  if (mi.startsWith('*/') && ho === '*') return `每 ${mi.slice(2)} 分钟`
  if (/^\d+$/.test(mi) && ho === '*') return `每小时（第 ${mi} 分）`
  if (/^\d+$/.test(mi) && ho.startsWith('*/')) return `每 ${ho.slice(2)} 小时（第 ${mi} 分）`
  return ''
}

/** 「每天 HH:mm / 每周X HH:mm / 每月 D 日 HH:mm」这三种定点形态 */
const fixedWords = parts => {
  const [mi, ho, dom, mon, dow] = parts
  if (!/^\d+$/.test(mi) || !/^\d+$/.test(ho)) return ''
  const time = `${pad2(ho)}:${pad2(mi)}`
  if (dom === '*' && mon === '*' && dow === '*') return `每天 ${time}`
  if (dom === '*' && mon === '*' && dow !== '*') return `${humanDow(dow)} ${time}`
  if (/^\d+$/.test(dom) && mon === '*' && dow === '*') return `每月 ${dom} 日 ${time}`
  return ''
}

/** 5 段 cron → 人话（认不出的形态原样回显「自定义 · …」） */
export const humanCron = cron => {
  const p = String(cron || '').trim().split(/\s+/)
  if (p.length !== 5) return cron || '—'
  return intervalWords(p) || fixedWords(p) || `自定义 · ${cron}`
}

/** 间隔形态 → 编辑器（认不出返回 false） */
const applyIntervalCron = (form, parts) => {
  const [mi, ho, dom, mon, dow] = parts
  if (!(dom === '*' && mon === '*' && dow === '*')) return false
  if (mi.startsWith('*/') && ho === '*') {
    form.scheduleType = 'interval'; form.intervalUnit = 'minute'; form.intervalValue = Number(mi.slice(2)) || 1
    return true
  }
  if (/^\d+$/.test(mi) && ho === '*') {
    form.scheduleType = 'interval'; form.intervalUnit = 'hour'; form.intervalValue = 1
    form.time = `00:${pad2(mi)}`
    return true
  }
  if (/^\d+$/.test(mi) && ho.startsWith('*/')) {
    form.scheduleType = 'interval'; form.intervalUnit = 'hour'; form.intervalValue = Number(ho.slice(2)) || 1
    form.time = `00:${pad2(mi)}`
    return true
  }
  return false
}

/** 5 段 cron → 可视化编辑器状态（认不出的形态落进「高级」并把原文留在输入框） */
export const applyCronToForm = (form, cron) => {
  const p = String(cron || '').trim().split(/\s+/)
  if (p.length !== 5) { form.scheduleType = 'advanced'; form.advancedCron = cron || ''; return }
  const [mi, ho, dom, mon, dow] = p
  if (applyIntervalCron(form, p)) return
  if (!/^\d+$/.test(mi) || !/^\d+$/.test(ho)) { form.scheduleType = 'advanced'; form.advancedCron = cron; return }
  form.time = `${pad2(ho)}:${pad2(mi)}`
  if (dom !== '*' && mon === '*' && dow === '*') {
    form.scheduleType = 'monthly'; form.monthDay = Number(dom) || 1
  } else if (dom === '*' && mon === '*' && dow !== '*') {
    form.scheduleType = 'weekly'
    form.weekdays = expandDow(dow) || [1, 2, 3, 4, 5]
  } else if (dom === '*' && mon === '*' && dow === '*') {
    form.scheduleType = 'daily'
  } else {
    form.scheduleType = 'advanced'; form.advancedCron = cron
  }
}

/** 时区名 → 「Asia/Shanghai（北京）」 */
export const zoneLabel = z => ({
  'Asia/Shanghai': 'Asia/Shanghai（北京）',
  'Asia/Tokyo': 'Asia/Tokyo（东京）',
  'America/New_York': 'America/New_York（纽约）',
  'Europe/London': 'Europe/London（伦敦）',
  'UTC': 'UTC'
}[z] || z || 'Asia/Shanghai')

export const FALLBACK_ZONES = ['Asia/Shanghai', 'Asia/Tokyo', 'Asia/Singapore', 'UTC', 'Europe/London', 'America/New_York', 'America/Los_Angeles']

export const notifyLabel = v => ({ all: '完成和失败', failure: '仅失败', none: '不通知' }[v] || '完成和失败')

export const runLabel = s => ({ running: '执行中', succeeded: '成功', failed: '失败', skipped: '已跳过' }[s] || s || '—')
export const runStatusClass = s => ({ succeeded: 'ok', failed: 'bad', skipped: 'skip', running: 'run' }[s] || '')
export const lastClass = s => ({ succeeded: 'ok', failed: 'bad', skipped: 'warn' }[s] || '')

export const shortError = e => {
  const s = String(e || '').replace(/\s+/g, ' ').trim()
  return s.length > 80 ? s.slice(0, 80) + '…' : s
}

/** 后端时间串 → Date（空格换 T；坏值 null） */
export const parseTs = t => {
  if (!t) return null
  const d = new Date(String(t).replace(' ', 'T'))
  return Number.isFinite(d.getTime()) ? d : null
}

export const fmtDateTime = t => {
  const d = parseTs(t)
  if (!d) return '—'
  const now = new Date()
  const sameYear = d.getFullYear() === now.getFullYear()
  return `${sameYear ? '' : d.getFullYear() + '-'}${pad2(d.getMonth() + 1)}-${pad2(d.getDate())} ${pad2(d.getHours())}:${pad2(d.getMinutes())}`
}
export const fmtDate = t => {
  const d = parseTs(t)
  return d ? `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}` : '—'
}
export const fmtTime = t => {
  const d = parseTs(t)
  return d ? `${pad2(d.getHours())}:${pad2(d.getMinutes())}` : '—'
}

/** 下次运行：今天/明天直接说，更远给「MM-DD 周X HH:mm」 */
export const nextLabel = (t, short = false) => {
  const d = parseTs(t)
  if (!d) return '—'
  const now = new Date()
  const day = new Date(now.getFullYear(), now.getMonth(), now.getDate())
  const target = new Date(d.getFullYear(), d.getMonth(), d.getDate())
  const diff = Math.round((target.getTime() - day.getTime()) / 86400000)
  const hm = `${pad2(d.getHours())}:${pad2(d.getMinutes())}`
  if (diff === 0) return `今天 ${hm}`
  if (diff === 1) return `明天 ${hm}`
  if (short) {
    const w = '日一二三四五六'[d.getDay()]
    return `${pad2(d.getMonth() + 1)}-${pad2(d.getDate())} 周${w} ${hm}`
  }
  return `${pad2(d.getMonth() + 1)}-${pad2(d.getDate())} ${hm}`
}

/** 相对时间：需要「现在」由调用方传进来（本模块不持有时钟） */
export const relative = (t, nowMs) => {
  const d = parseTs(t)
  if (!d) return ''
  const ms = d.getTime() - nowMs
  if (ms <= 0) return '即将执行'
  const min = Math.round(ms / 60000)
  if (min < 60) return `${min} 分钟后`
  const hour = Math.floor(min / 60)
  if (hour < 24) return `${hour} 小时后`
  return `${Math.floor(hour / 24)} 天后`
}

export const elapsed = (row, nowMs) => {
  const start = parseTs(row.lastRun?.startedAt)
  if (!start) return ''
  const sec = Math.max(0, Math.round((nowMs - start.getTime()) / 1000))
  if (sec < 60) return `00:${pad2(sec)}`
  return `${pad2(Math.floor(sec / 60))}:${pad2(sec % 60)}`
}

export const runElapsed = (x, nowMs) => {
  const start = parseTs(x.startedAt)
  if (!start) return ''
  const sec = Math.max(0, Math.round((nowMs - start.getTime()) / 1000))
  return sec < 60 ? `${sec} 秒` : `${Math.floor(sec / 60)} 分 ${sec % 60} 秒`
}

export const durationText = x => {
  if (!x) return '—'
  if (x.durationMs != null) {
    const ms = Number(x.durationMs)
    return ms >= 60000 ? `${(ms / 60000).toFixed(1)} 分钟` : `${Math.max(1, Math.round(ms / 1000))} 秒`
  }
  const a = parseTs(x.startedAt); const b = parseTs(x.finishedAt)
  if (!a || !b) return '—'
  const ms = b.getTime() - a.getTime()
  return ms >= 60000 ? `${(ms / 60000).toFixed(1)} 分钟` : `${Math.max(1, Math.round(ms / 1000))} 秒`
}

/** 健康度点串：最近 7 次的结果字母（s=成功 f=失败 k=跳过 r=运行中 m=其它） */
export const dotsOf = r => {
  const list = (r.health?.recentRuns || []).slice().reverse()
  return list.map(s => ({ succeeded: 's', failed: 'f', skipped: 'k', running: 'r' }[s] || 'm'))
}
export const healthText = r => {
  const h = r.health
  if (!h) return ''
  const finished = (h.runs7d || 0)
  return h.successRate7d == null ? `近 7 天 ${finished} 次` : `${h.successRate7d}% · ${finished} 次`
}
export const healthTitle = r => {
  const h = r.health
  if (!h) return ''
  return `近 7 天运行 ${h.runs7d} 次，失败 ${h.failed7d} 次` + (h.consecutiveFailures ? `，已连续失败 ${h.consecutiveFailures} 次` : '')
}

/** 执行记录分组头：今天/昨天/MM-DD */
export const dayLabel = d => {
  const now = new Date()
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate())
  const target = new Date(d.getFullYear(), d.getMonth(), d.getDate())
  const diff = Math.round((today.getTime() - target.getTime()) / 86400000)
  if (diff === 0) return '今天'
  if (diff === 1) return '昨天'
  return `${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`
}

/** 失败原因 → 可操作的建议（按错误文本分类；认不出给通用两条） */
export const failureTips = err => {
  const s = String(err || '')
  if (/超时|timeout/i.test(s)) {
    return [
      '确认该时段的模型供应商可用；可在「运行配置」调大单轮超时。',
      '若知识库文档量突增，可把指令拆成「先列清单、再逐篇总结」两步。'
    ]
  }
  if (/401|403|unauthorized|api ?key|密钥|鉴权/i.test(s)) {
    return ['检查任务指定的模型供应商凭据是否过期。', '如果使用个人默认模型，确认个人模型设置仍然有效。']
  }
  if (/归档|archiv/i.test(s)) {
    return ['任务归属的工作区已归档：恢复工作区后再启用。', '或把任务改绑到正常的工作区。']
  }
  if (/线程池|繁忙|queue|reject/i.test(s)) {
    return ['同一时段任务过多：错开执行时间，或减少并发任务。', '已排队的轮次会在下个周期照常触发，不会丢失后续任务。']
  }
  return ['查看该任务的结果会话，确认模型是否返回了错误。', '必要时调整指令或智能体，再手动重跑一次验证。']
}
