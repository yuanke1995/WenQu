// @ts-check
// 数据看板「费用与配额」域（从 DashboardPage.vue 抽出）：费用报表、配额 CRUD、预算水位、明细列定义。
//
// 抽出理由：这一域自洽（一张费用报表 + 一组配额规则），与其余页签无共享态；
// 摊在 1800 行 SFC 里时，改一条配额校验要在模板与其它页签之间翻找。
//
// 依赖注入：api / message / renderCharts（费用数据变化后重绘折线与环形图）。

import { ref, computed, nextTick } from 'vue'
import { isSuperadminSync, profileSync } from '../../utils/auth'
import { fmtCost, fmtTokensCompact } from './dashboardFormat'

/**
 * @param {object} deps
 * @param {any} deps.api 后端接口集合
 * @param {any} deps.message antd message
 * @param {() => void} deps.renderCharts 费用数据变化后重绘图表
 */
const costUserCols = /** @type {any[]} */ ([
    { title: '用户', dataIndex: 'name', key: 'name' },
    { title: '输入 tokens', dataIndex: 'promptTokens', key: 'promptTokens', width: 96, align: 'right', customRender: ({ text }) => fmtTokensCompact(text) },
    { title: '输出 tokens', dataIndex: 'completionTokens', key: 'completionTokens', width: 96, align: 'right', customRender: ({ text }) => fmtTokensCompact(text) },
    { title: '费用', key: 'cost', width: 110, align: 'right' }
])
const costDeptCols = /** @type {any[]} */ ([
    { title: '部门', dataIndex: 'name', key: 'name' },
    { title: '输入 tokens', dataIndex: 'promptTokens', key: 'promptTokens', width: 96, align: 'right', customRender: ({ text }) => fmtTokensCompact(text) },
    { title: '输出 tokens', dataIndex: 'completionTokens', key: 'completionTokens', width: 96, align: 'right', customRender: ({ text }) => fmtTokensCompact(text) },
    { title: '费用', key: 'cost', width: 110, align: 'right' }
])
const costTenantCols = /** @type {any[]} */ ([
    { title: '租户', dataIndex: 'name', key: 'name' },
    { title: '标识', dataIndex: 'tenantId', key: 'tenantId', width: 110 },
    { title: '成员', dataIndex: 'members', key: 'members', width: 72, align: 'right' },
    { title: '输入 tokens', dataIndex: 'promptTokens', key: 'promptTokens', width: 96, align: 'right', customRender: ({ text }) => fmtTokensCompact(text) },
    { title: '输出 tokens', dataIndex: 'completionTokens', key: 'completionTokens', width: 96, align: 'right', customRender: ({ text }) => fmtTokensCompact(text) },
    { title: '费用', key: 'cost', width: 110, align: 'right' }
])
const costModelCols = /** @type {any[]} */ ([
    { title: '模型', dataIndex: 'label', key: 'label' },
    { title: '输入 tokens', dataIndex: 'promptTokens', key: 'promptTokens', width: 96, align: 'right', customRender: ({ text }) => fmtTokensCompact(text) },
    { title: '输出 tokens', dataIndex: 'completionTokens', key: 'completionTokens', width: 96, align: 'right', customRender: ({ text }) => fmtTokensCompact(text) },
    { title: '费用', key: 'cost', width: 110, align: 'right' }
])


/** 预算水位：按 token/费用两个百分比取大者定档（到顶且熔断=danger，只告警=warn） */
function buildBudgetRows(quotas) {
  const rows = (quotas || []).map(q => {
    const tokenPct = Number(q.tokenPercent || 0)
    const costPct = Number(q.costPercent || 0)
    const pct = Math.max(tokenPct, costPct)
    const tone = q.breach ? (Number(q.enforce) === 1 ? 'danger' : 'warn') : pct >= 80 ? 'warn' : 'ok'
    const scope = { tenant: '本租户', department: '部门', user: '成员' }[q.scope] || q.scope
    return {
      id: q.id,
      name: q.scopeName || q.scopeId || scope,
      sub: `${scope} · ${q.period === 'day' ? '按日' : '按月'}`,
      pct,
      tone,
      used: Number(q.tokenLimit) > 0 ? fmtTokensCompact(q.usedTokens) : fmtCost(q.usedCost),
      limit: Number(q.tokenLimit) > 0 ? fmtTokensCompact(q.tokenLimit) : fmtCost(q.costLimit),
      state: q.breach ? (Number(q.enforce) === 1 ? '已拦下' : '只告警') : pct >= 80 ? '接近上限' : ''
    }
  })
  return rows.sort((a, b) => b.pct - a.pct)
}

export function useCostDomain({ api, message, renderCharts }) {
  const costRange = ref(30)
  const costLoading = ref(false)
  const cost = ref(/** @type {any} */ ({}))
  const quotas = ref([])
  const quotaLoading = ref(false)
  const quotaModal = ref(false)
  const quotaForm = ref(/** @type {any} */ ({ id: null, scope: 'user', scopeId: undefined, period: 'month',
    tokenLimit: 0, costLimit: null, enforce: true, remark: '', tenantId: undefined }))
  const quotaScopeOptions = [{ value: 'tenant', label: '本租户' }, { value: 'department', label: '按部门' }, { value: 'user', label: '按成员' }]
  const deptOptions = ref(/** @type {any[]} */ ([]))
  const memberOptions = ref(/** @type {any[]} */ ([]))
  const tenantOptions = ref(/** @type {any[]} */ ([]))
  const superadmin = isSuperadminSync()
  // 标准档没有多租户：租户清单端点直接 404，页面上任何「选租户」都是空选择，一律按单租户渲染
  const enterprise = profileSync() !== 'standard'
  const costRangeLabel = computed(() => costRange.value === 7 ? '近 7 日' : '近 30 日')
  const costPager = { pageSize: 10, size: 'small', showSizeChanger: false, hideOnSinglePage: true, showTotal: t => `共 ${t} 条` }

  const modelRows = computed(() => (cost.value.byModel || []))
  const modelTotalCost = computed(() => modelRows.value.reduce((a, m) => a + (Number(m.cost) || 0), 0))
  const modelTotalTokens = computed(() => modelRows.value.reduce((a, m) => a + (Number(m.tokens) || 0), 0))
  /** 全部模型都未登记单价时，环形图退化为 token 占比（并明确标注），不画一个空饼 */
  const modelUsesCost = computed(() => modelRows.value.some(m => m.cost != null))
  const modelPct = m => {
    if (modelUsesCost.value) {
      if (m.cost == null) return '—'
      return modelTotalCost.value ? (Number(m.cost) / modelTotalCost.value * 100).toFixed(0) : '0'
    }
    return modelTotalTokens.value ? (Number(m.tokens) / modelTotalTokens.value * 100).toFixed(0) : '0'
  }
  const userBarMax = computed(() => Math.max(1, ...(cost.value.byUser || []).map(u => Number(u.cost) || 0)))
  const userBarWidth = u => {
    if (u.cost == null) return '2%'
    return Math.max(2, Math.round(Number(u.cost) / userBarMax.value * 100)) + '%'
  }

  const budgetRows = computed(() => buildBudgetRows(quotas.value))

  const unpricedAll = ref(false)
  const UNPRICED_SHOWN = 8
  const unpricedList = computed(() => cost.value.unpricedModels || [])
  const shownUnpriced = computed(() =>
    unpricedAll.value ? unpricedList.value : unpricedList.value.slice(0, UNPRICED_SHOWN))

  /** 配额明细列：多租户时才插「租户」列（单租户下这列全是同一个值，只会挤掉对象名） */
  const quotaCols = computed(() => {
    /** @type {any[]} */
    const base = [
      { title: '作用域', dataIndex: 'scope', key: 'scope', width: 92, customRender: ({ text }) => ({ tenant: '本租户', department: '部门', user: '成员' }[text] || text) }
    ]
    const ids = new Set((quotas.value || []).map(q => q.tenantId || 'default'))
    if (ids.size > 1) {
      base.push({ title: '租户', key: 'tenant', width: 110,
        customRender: ({ record }) => (tenantOptions.value.find(t => t.value === (record.tenantId || 'default')) || {}).label || record.tenantId || 'default' })
    }
    return base.concat([
      { title: '对象', dataIndex: 'scopeName', key: 'scopeName', ellipsis: true },
      { title: '周期', dataIndex: 'period', key: 'period', width: 68, customRender: ({ text }) => (text === 'day' ? '按日' : '按月') },
      { title: 'token 上限', key: 'tokenLimit', width: 108, align: 'right' },
      { title: '费用上限', key: 'costLimit', width: 108, align: 'right' },
      { title: '已用 / 进度', key: 'used', width: 150 },
      { title: '状态', key: 'state', width: 132 },
      { title: '操作', key: 'op', width: 110 }
    ])
  })

  /** 加载与配额 CRUD（与状态声明分开，便于阅读与单测）。 */
  function createActions() {
  const loadCost = async () => {
    costLoading.value = true
    try {
      const r = await api.getUsageCost(costRange.value)
      if (r.success) {
        cost.value = r.data || {}
        await nextTick()
        renderCharts()
      } else message.error(r.msg || '费用报表加载失败')
    } catch (e) { message.error(e.message || '费用报表加载失败') }
    finally { costLoading.value = false }
  }
  const loadQuotas = async () => {
    quotaLoading.value = true
    try {
      const r = await api.listQuotas()
      if (r.success) quotas.value = r.data || []
      else message.error(r.msg || '配额清单加载失败')
      if (enterprise && superadmin && !tenantOptions.value.length) {
        const rt = await api.listTenants()
        if (rt.success) tenantOptions.value = (rt.data || []).map(t => ({ value: t.id, label: t.name || t.id }))
      }
    } catch (e) { message.error(e.message || '配额清单加载失败') } finally { quotaLoading.value = false }
  }

  const openQuota = async record => {
    quotaForm.value = record ? {
      id: record.id, scope: record.scope, scopeId: record.scopeId || undefined, period: record.period,
      tokenLimit: Number(record.tokenLimit || 0), costLimit: record.costLimit == null ? null : Number(record.costLimit),
      enforce: Number(record.enforce) !== 0, remark: record.remark || '',
      tenantId: superadmin ? (record.tenantId || 'default') : undefined
    } : { id: null, scope: 'user', scopeId: undefined, period: 'month', tokenLimit: 0, costLimit: null, enforce: true, remark: '',
      tenantId: superadmin ? 'default' : undefined }
    if (!deptOptions.value.length || !memberOptions.value.length) {
      try {
        const [d, m] = await Promise.all([api.listDepartments(), api.listUsers()])
        if (d.success) deptOptions.value = (d.data || []).map(x => ({ value: x.id, label: x.name }))
        if (m.success) memberOptions.value = (m.data || []).map(x => ({ value: x.uid, label: (x.username || x.uid) + '（' + x.uid + '）' }))
      } catch (e) { message.error('部门或成员名单加载失败：' + e.message) }
    }
    quotaModal.value = true
  }
  const onQuotaScopeChange = () => { quotaForm.value.scopeId = undefined }
  const submitQuota = async () => {
    const f = quotaForm.value
    if (f.scope !== 'tenant' && !f.scopeId) { message.warning('要先选部门或成员'); return }
    if (!(Number(f.tokenLimit) > 0) && !(f.costLimit != null && Number(f.costLimit) > 0)) {
      message.warning('至少填一个上限，否则这条规则不限任何东西'); return
    }
    try {
      const r = await api.saveQuota({ id: f.id, scope: f.scope, scopeId: f.scopeId, period: f.period,
        tokenLimit: Number(f.tokenLimit || 0), costLimit: f.costLimit == null || f.costLimit === '' ? null : Number(f.costLimit),
        enforce: f.enforce ? 1 : 0, remark: f.remark,
        tenantId: superadmin ? (f.tenantId || 'default') : undefined })
      if (!r.success) { message.error(r.msg || '保存失败'); return }
      message.success('已保存')
      quotaModal.value = false
      loadQuotas()
    } catch (e) { message.error(e.message || '保存失败') }
  }
  const removeQuota = async record => {
    const label = (record.scopeName || record.scope) + ' · ' + (record.period === 'day' ? '按日' : '按月')
    if (!window.confirm('删除这条配额「' + label + '」？删除即解除该档约束。')) return
    try {
      const r = await api.deleteQuota(record.id)
      if (!r.success) { message.error(r.msg || '删除失败'); return }
      message.success('已删除')
      loadQuotas()
    } catch (e) { message.error(e.message || '删除失败') }
  }

    return { loadCost, loadQuotas, openQuota, onQuotaScopeChange, submitQuota, removeQuota }
  }
  const actions = createActions()

  return {
    costRange, costLoading, cost, quotas, quotaLoading, quotaModal, quotaForm, quotaScopeOptions,
    deptOptions, memberOptions, tenantOptions, superadmin, enterprise, costRangeLabel, costPager,
    costUserCols, costDeptCols, costTenantCols, costModelCols,
    modelRows, modelTotalCost, modelTotalTokens, modelUsesCost, modelPct, userBarWidth,
    budgetRows, unpricedAll, UNPRICED_SHOWN, unpricedList, shownUnpriced, quotaCols,
    ...actions
  }
}
