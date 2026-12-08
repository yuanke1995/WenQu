// @ts-check
// 数据看板页签子组件共享的上下文键清单（DashboardOverview/Trace/Pool/Cost.vue）。
//
// 为什么用 provide 而不是 props：每个页签要读的变量与动作有 20~45 个，逐个声明既冗长又容易漏。
// 为什么传「ref 字典」而不是 reactive：reactive 会自动解包 ref，子组件解构后拿到的是值、失去响应性；
// 传普通对象则解构出的仍是 ref，模板顶层自动解包，与写在父页时完全一致（含 v-model 那几处）。

/** 总览页签需要的键 */
export const OVERVIEW_KEYS = [
  'alerts', 'alertsClosed', 'layoutEdit', 'blockOrder', 'orderOf', 'moveBlock', 'resetLayout',
  'rangeLabel', 'compare', 'summary', 'health', 'healthColor', 'healthPill', 'healthText', 'healthDelta',
  'checkupLabel', 'metrics', 'fb', 'citedCount', 'noHitCount', 'citationPct', 'topMax', 'noHitMax', 'barWidth',
  'fmtInt', 'fmtTime', 'fmtAgo',
  'counts', 'aqChips', 'aqFilter', 'filteredActions', 'closedPct', 'srcLabel', 'checkup', 'checkupOpen',
  'checkLoading', 'checkupDot', 'checkMetrics', 'checkCols', 'paramsDriftText', 'doAutoCheck',
  'overviewLoading', 'goAlert', 'drill', 'showBadTraces', 'openAdd', 'openLabel', 'doDismiss', 'addToEval',
  // 图表容器：子组件模板 ref 要落到父页这条 ref 上，父页 renderCharts 才拿得到元素
  'trendEl', 'donutEl'
]

/** 执行记录页签需要的键 */
export const TRACE_KEYS = [
  'traceCards', 'traceKind', 'traceDays', 'traceDaysLabel', 'traceHasCitation', 'traceRating',
  'traceKeyword', 'drillKeyword', 'clearDrill', 'traceRows', 'traceCols', 'traceLoading',
  'tracePagination', 'onTraceTableChange', 'onTraceDaysChange', 'loadTraces', 'durWidth',
  'openTraceDetail', 'wfStatusLabel', 'wfStatusColor', 'traceEl'
]

/** 采样标注页签需要的键 */
export const POOL_KEYS = [
  'counts', 'sampling', 'doSample', 'funnel', 'poolStats', 'fmtTime', 'poolStatus', 'loadPool',
  'poolRows', 'srcClass', 'srcText', 'fmtAgo', 'openLabel', 'doDismiss', 'poolPage', 'poolTotal', 'POOL_SIZE'
]

/** 费用与配额页签需要的键 */
export const COST_KEYS = [
  'costRange', 'loadCost', 'costRangeLabel', 'cost', 'budgetRows', 'openQuota', 'fmtTokensCompact',
  'costEl', 'modelEl', 'modelRows', 'modelColor', 'modelPct', 'fmtCost', 'userBarWidth', 'quotas',
  'quotaCols', 'quotaLoading', 'removeQuota', 'unpricedList', 'UNPRICED_SHOWN', 'shownUnpriced',
  'unpricedAll', 'costTenantCols', 'costUserCols', 'costModelCols', 'costDeptCols', 'costPager'
]

/** 按 key 清单从父页作用域取数（缺键即报错，避免静默 undefined） */
export function pickDashCtx(scope, keys) {
  const out = {}
  for (const k of keys) {
    if (!(k in scope)) throw new Error(`dashCtx 缺键：${k}`)
    out[k] = scope[k]
  }
  return out
}

/** 全部键（四个页签并集；缺键由 pickDashCtx 报错，避免静默 undefined） */
const ALL_KEYS = [...new Set([...OVERVIEW_KEYS, ...TRACE_KEYS, ...POOL_KEYS, ...COST_KEYS])]

/**
 * 组装 provide 出去的上下文：只挑子组件真正用到的键。
 * @param {Record<string, any>} scope 父页作用域（一个对象字面量，键即变量名）
 */
export function buildDashCtx(scope) {
  return pickDashCtx(scope, ALL_KEYS)
}
