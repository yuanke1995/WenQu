// @ts-check
// 租户与开通页的展示口径与静态表（从 TenantsPage.vue 抽出）：套餐档位与上限、状态文案、
// token/时间/字节格式化、申请与邀请的状态色。
//
// 抽出理由：这些口径被列表、抽屉、弹窗三处共用，且「套餐 → 上限」是前后端同一个契约
// （套餐会同步到租户级月 token 配额），单独成文件才看得出它是契约而不是装饰。

export const planOptions = [
  { value: 'trial', label: '试用（50 万 tokens / 月 · 10 人）' },
  { value: 'standard', label: '标准（500 万 tokens / 月 · 100 人）' },
  { value: 'dedicated', label: '专属（5000 万 tokens / 月 · 1000 人）' }
]

export const planLabel = p => ({ trial: '试用', standard: '标准', dedicated: '专属' }[p] || '标准')

/** 套餐 → 月 token 与成员上限（与后端租户配额同一口径） */
export function planLimitsOf(plan) {
  if (plan === 'trial') return { monthlyTokens: 500000, members: 10 }
  if (plan === 'dedicated') return { monthlyTokens: 50000000, members: 1000 }
  return { monthlyTokens: 5000000, members: 100 }
}

export const statusText = s => (s === 1 ? '启用' : (s === 2 ? '已归档' : '已停用'))

export const fmtTokens = n => {
  const v = Number(n) || 0
  if (v >= 1000000) return (v / 1000000).toFixed(1) + 'M'
  if (v >= 1000) return (v / 1000).toFixed(1) + 'K'
  return String(v)
}

export const fmtDate = s => (s ? String(s).slice(0, 10) : '—')

export function fmtBytes(n) {
  if (n == null) return '—'
  if (n < 1024) return n + ' B'
  if (n < 1048576) return (n / 1024).toFixed(1) + ' KB'
  if (n < 1073741824) return (n / 1048576).toFixed(1) + ' MB'
  return (n / 1073741824).toFixed(2) + ' GB'
}

export const reqStatusLabel = s => ({ pending: '待审', approved: '已开通', rejected: '已驳回' }[s] || s)
export const reqStatusColor = s => ({ pending: 'gold', approved: 'green', rejected: 'red' }[s] || 'default')

/** 认证材料可能存成 JSON 字符串（历史数据），两种形态都要认 */
export const materialsOf = r => {
  const m = r.materials
  if (Array.isArray(m)) return m
  try { const a = JSON.parse(m || '[]'); return Array.isArray(a) ? a : [] } catch (e) { return [] }
}

export const inviteStatusLabel = s => ({ active: '有效', revoked: '已撤销', exhausted: '已用尽', expired: '已过期' }[s] || s)
export const inviteStatusColor = s => ({ active: 'green', revoked: 'red', exhausted: 'orange', expired: 'default' }[s] || 'default')

export const tenantCols = [
  { title: '租户', key: 'id', width: 190 },
  { title: '状态', key: 'status', width: 150 },
  { title: '套餐', key: 'plan', width: 90 },
  { title: '成员', key: 'members', width: 80 },
  { title: '本月 Tokens', key: 'tokens', width: 120 },
  { title: '联系人', key: 'contact', width: 110 },
  { title: '备注', key: 'note', ellipsis: true },
  { title: '操作', key: 'action', width: 180 }
]

export const inviteCols = [
  { title: '目标机构', key: 'target', width: 180 },
  { title: '联系人', key: 'contact', width: 190 },
  { title: '使用', key: 'uses', width: 90 },
  { title: '到期', dataIndex: 'expiresAt', key: 'expiresAt', width: 140 },
  { title: '状态', key: 'status', width: 90 },
  { title: '开出', dataIndex: 'openedTenant', key: 'openedTenant', width: 110 },
  { title: '操作', key: 'action', width: 80 }
]
