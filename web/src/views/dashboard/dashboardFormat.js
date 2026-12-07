// @ts-check
// 数据看板：图表与格式化（从 DashboardPage.vue 抽出）。
//
// 抽出理由：图表渲染与格式化函数是「纯展示」，与页签状态/数据加载无关；
// 摊在 2000 行的 SFC 里时，改一个坐标轴颜色要在模板与状态之间翻找。

/** 读取 CSS 变量（主题色以变量为唯一真源，深浅主题切换后重绘即可跟随） */
export function cssVar(name) {
  return getComputedStyle(document.documentElement).getPropertyValue(name).trim()
}

/** 主色（缺省回落蓝） */
export function accentColor() {
  return cssVar('--app-accent') || '#2e6be6'
}

/** 坐标轴/面板配色（深色主题由 CSS 变量承载，这里只取，不判主题） */
export function axisColors() {
  return {
    text3: cssVar('--app-text3') || '#98a0aa',
    border: cssVar('--app-border') || '#e6e9ed',
    panel: cssVar('--app-panel') || '#fff',
    text2: cssVar('--app-text2') || '#5f6570'
  }
}

/** tooltip 外观（跟随深浅主题） */
export function tooltipStyle(c, dark) {
  return {
    backgroundColor: dark ? '#262b33' : '#fff',
    borderColor: c.border,
    textStyle: { color: dark ? '#e8eaed' : '#1f2329', fontSize: 12 }
  }
}

/** 日期串 → "M/D" 轴标签 */
export function dayLabel(date) {
  const p = String(date).split('-')
  return `${+p[1]}/${+p[2]}`
}

/**
 * 轴标签抽稀间隔：按总点数摊到约 8 个刻度，避免密集日期互相压叠。
 * @param {number} n 点数
 */
export function axisInterval(n, slots = 8) {
  return Math.max(0, Math.floor(n / slots) - 1)
}

// ---------------- 格式化 ----------------

export function fmtInt(n) {
  return (Number(n) || 0).toLocaleString('zh-CN')
}

/** 今天只显示时分，跨天给完整日期（看板「数据截至 14:32」更紧凑） */
export function isToday(s) {
  const now = new Date()
  const ymd = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
  return s.replace('T', ' ').startsWith(ymd)
}

/** 本地时钟文案（原始串截断，不做时区换算；fmtClock 由调用方注入以复用 utils） */
export function clockLocal(t, fmtClock) {
  if (!t) return '—'
  const s = String(t).replace('T', ' ')
  return isToday(s) ? s.slice(11, 16) : fmtClock(s)
}

/** 相对时间（刚刚 / N 分钟前 / N 小时前 / N 天前 / 日期） */
export function fmtAgo(t) {
  if (!t) return ''
  const ts = new Date(String(t).replace(' ', 'T')).getTime()
  if (!Number.isFinite(ts)) return ''
  const diff = Date.now() - ts
  if (diff < 60 * 1000) return '刚刚'
  if (diff < 3600 * 1000) return Math.floor(diff / 60000) + ' 分钟前'
  if (diff < 86400 * 1000) return Math.floor(diff / 3600000) + ' 小时前'
  if (diff < 30 * 86400 * 1000) return Math.floor(diff / 86400000) + ' 天前'
  return String(t).slice(0, 10)
}

/** 费用文案（0 元显示 ¥0，极小额显示 <¥0.01，非法值显示 —） */
export function fmtCost(v) {
  const n = Number(v)
  if (!Number.isFinite(n)) return '—'
  if (n === 0) return '¥0'
  if (n < 0.01) return '<¥0.01'
  return '¥' + n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

/** token 数压缩（亿 / 万） */
export function fmtTokensCompact(n) {
  const v = Number(n) || 0
  if (v >= 1e8) return (Math.round(v / 1e7) / 10) + '亿'
  if (v >= 1e4) return (Math.round(v / 1e3) / 10) + '万'
  return String(v)
}

/** 环比文案：pt=显示百分点差 */
export function deltaText(prev, cur, pt, enabled) {
  if (prev == null || cur == null || !enabled) return ''
  const a = Number(prev), b = Number(cur)
  if (!Number.isFinite(a) || !Number.isFinite(b)) return ''
  if (pt) {
    const d = Math.round((b - a) * 10) / 10
    return (d > 0 ? '▲ +' : d < 0 ? '▼ ' : '— ') + Math.abs(d).toFixed(1) + 'pt'
  }
  if (a === 0) return b === 0 ? '—' : '新增'
  const d = Math.round((b - a) / a * 1000) / 10
  return (d > 0 ? '▲ ' : d < 0 ? '▼ ' : '— ') + Math.abs(d).toFixed(1) + '%'
}

/** 环比涨跌色（higherBetter=false 时下降算好） */
export function deltaClass(prev, cur, pt, higherBetter, enabled) {
  if (prev == null || cur == null || !enabled) return 'flat'
  const d = Number(cur) - Number(prev)
  if (Math.abs(d) < 0.05) return 'flat'
  const good = higherBetter ? d > 0 : d < 0
  return good ? 'up' : 'down'
}

/** 迷你趋势线：返回 line / area 两条 path（全平序列居中画，避免贴底像没数据） */
export function sparkOf(values) {
  const vals = (values && values.length ? values : [0, 0]).map(v => v == null ? 0 : Number(v))
  const max = Math.max(...vals), min = Math.min(...vals)
  const span = max - min
  const pts = vals.map((v, i) => [
    2 + i * 96 / Math.max(1, vals.length - 1),
    span === 0 ? 16 : 2 + (1 - (v - min) / span) * 26
  ])
  const line = pts.map((p, i) => `${i ? 'L' : 'M'}${p[0].toFixed(1)},${p[1].toFixed(1)}`).join(' ')
  const area = `${line} L98,30 L2,30 Z`
  return { line, area }
}
