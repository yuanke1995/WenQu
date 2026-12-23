// @ts-check
// API Key 面板的纯常量与格式化助手（从 ApiKeysPanel.vue 抽出）。
export const FUNNEL_DAYS = 30

export const fmtPct = v => (v === null || v === undefined ? '—' : (v * 100).toFixed(v > 0 && v < 0.1 ? 1 : 0) + '%')

/** 趋势柱：一天一根，成功在下、失败在上；高度按窗口内单日最大值归一。 */
export const buildFunnelBars = daily => {
  if (!daily || !daily.length) return []
  const max = Math.max(...daily.map(d => d.calls), 1)
  const H = 26
  return daily.map(d => {
    const total = Math.max(d.calls, 0)
    if (!total) {
      return { date: d.date, empty: true, okH: 0, badH: 0, title: `${d.date}：无调用` }
    }
    return {
      date: d.date,
      empty: false,
      okH: Math.max(2, Math.round((d.ok / max) * H)),
      badH: d.failed > 0 ? Math.max(2, Math.round((d.failed / max) * H)) : 0,
      title: `${d.date}：${d.calls} 次（成功 ${d.ok}，失败 ${d.failed}）`
    }
  })
}

export const KEY_COLS = [
  { title: '名称', key: 'name', ellipsis: true },
  { title: 'Key', key: 'prefix', width: 230 },
  { title: '启用', key: 'status', width: 50 },
  { title: '范围', key: 'scopes', width: 64 },
  { title: 'MCP 入口', key: 'mcp', width: 76 },
  { title: '最近使用', key: 'lastUsed', width: 128 },
  { title: '近30天用量', key: 'usage30d', width: 110 },
  { title: '创建时间', key: 'created', width: 86 },
  { title: '有效期', key: 'expire', width: 86 },
  { title: '操作', key: 'act', width: 124 }
]

export const AUDIT_COLS = [
  { title: '时间', key: 'time', width: 118 },
  { title: '渠道', key: 'channel', width: 100 },
  { title: '工具', key: 'tool', width: 170, ellipsis: true },
  { title: '凭据', key: 'cred', width: 150, ellipsis: true },
  { title: '归属', key: 'owner', width: 110, ellipsis: true },
  { title: '调用者 IP', key: 'ip', width: 110, ellipsis: true },
  { title: '耗时', key: 'dur', width: 70 },
  { title: '结果', key: 'ok', width: 80 }
]

export const SCOPE_LABELS = {
  chat: '问答', embedding: '向量化', 'kb.read': '知识库只读',
  'kb.write': '知识库写入', 'workflow.run': '工作流触发',
  'runs.read': '运行读取', 'runs.write': '运行控制'
}

export const KEY_TEMPLATES = [
  { key: 'chat', label: '问答', name: '问答对接', scopes: ['chat'], hint: '只发问：chat。适合业务系统里内嵌一个提问入口。' },
  { key: 'retrieval', label: '检索', name: '知识检索对接', scopes: ['kb.read'], hint: '只读检索：kb.read。适合把问渠当检索引擎做自己的 RAG。' },
  { key: 'workflow', label: '工作流', name: '工作流对接', scopes: ['workflow.run'], hint: '触发已发布工作流：workflow.run。适合把固定流程当 RPC 调。' },
  { key: 'all', label: '全量', name: '系统对接', scopes: null, hint: '平台默认集（除知识库写入外全部）；写库需另行勾选 kb.write。' }
]

export const scopeNamesOf = (list, defaultList) =>
  (list || defaultList || []).map(s => SCOPE_LABELS[s] || s)

export const fmtTs = s => (s ? String(s).replace('T', ' ').slice(0, 16) : '—')
export const fmtTokens = n => (n >= 1000000 ? (n / 1000000).toFixed(1) + 'M'
  : n >= 1000 ? (n / 1000).toFixed(1) + 'K' : String(n))
export const fmtDate = s => (s ? String(s).slice(0, 10) : '长期')

/** 有效期选择 → 提交给后端的 expireAt（yyyy-MM-dd；空串=长期）。创建与编辑两个弹窗共用。 */
export const expirePayload = form => {
  const m = form.expireMode
  if (m === 'never') return ''
  const ymd = d => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  if (m === 'custom') {
    const d = form.expireDate
    if (!d) return ''
    return d.format ? d.format('YYYY-MM-DD') : ymd(new Date(d))
  }
  const d = new Date()
  d.setDate(d.getDate() + Number(m))
  return ymd(d)
}
