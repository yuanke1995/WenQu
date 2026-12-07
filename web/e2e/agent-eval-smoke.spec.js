import { test, expect } from '@playwright/test'

// 智能体评测页整页冒烟：只验「总览能开 + 门禁表渲染 + 进详情 + 三个页内页签能切 + 弹窗能开」。
// 这一页在 2026-12 做过一次大拆分（1241 → 装配层 + 总览/详情/弹窗三个子视图 + 四个域模块），
// 拆分最典型的坏法是装配层错位：子组件静默消失、provide/inject 键名对不上、切页签白屏。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const AGENT = {
  agentId: 'a1',
  agentName: '冒烟智能体',
  agentIcon: '',
  isBuiltin: 0,
  agentVersion: 3,
  caseCount: 2,
  lastRun: { id: 'r2', passRate: 85, finishedAt: '2026-12-07T10:00:00' },
  deltaRate: 5,
  gate: { gate: 'pass', thresholdRate: 80 }
}

const SUMMARY = {
  agentCount: 1,
  suiteCount: 1,
  weekRuns: 4,
  avgPassRate: 85,
  avgPassRateDelta: 5,
  belowCount: 0,
  distribution: { pass: 1, changed: 0, below: 0, unevaluated: 0, none: 0, running: 0 },
  trend: [{ week: '2026-11-30', value: 78 }, { week: '2026-12-07', value: 85 }],
  agents: [AGENT],
  recentRuns: [{ id: 'r2', agentName: '冒烟智能体', agentVersion: 3, total: 2, passRate: 85, status: 'succeeded', finishedAt: '2026-12-07T10:00:00' }],
  todos: []
}

const GATE = { gate: 'pass', thresholdRate: 80, agentVersion: 3, judgeConfigured: true, lastRun: { agentVersion: 3, passRate: 85 } }

const SUITE = {
  caseCount: 2,
  suite: { id: 's1', thresholdRate: 80, passScore: 60 },
  cases: [
    { id: 'c1', question: '冒烟用例一：报销流程怎么走？', note: '', source: 'session', enabled: 1, reviewStatus: 'approved', expectedKnowledgeIds: '["k1"]', expectedDocIds: '[]', origin: '{}' },
    { id: 'c2', question: '冒烟用例二：差旅标准是多少？', note: '', source: 'manual', enabled: 1, reviewStatus: 'approved', expectedKnowledgeIds: '[]', expectedDocIds: '[]', origin: '{}' }
  ]
}

const RUN = {
  running: false,
  run: { id: 'r2', agentVersion: 3, passRate: 85, passed: 1, total: 2, avgScore: 84.5, avgLatencyMs: 2400, totalTokens: 3200, judgeModel: 'p1/m1', finishedAt: '2026-12-07T10:00:00' },
  results: [{
    id: 'res1', caseId: 'c1', question: '冒烟用例一：报销流程怎么走？', passed: 1, score: 88,
    recall: 1, faithfulness: 85, relevance: 90, latencyMs: 2100, sources: '[]'
  }],
  refTitles: { k1: '报销制度' }
}

const ROUTES = [
  { match: (m, p) => p === '/agent-eval/summary', reply: () => json(SUMMARY) },
  { match: (m, p) => p === '/agent-eval/agents/a1/gate', reply: () => json(GATE) },
  { match: (m, p) => p === '/agent-eval/agents/a1/suite', reply: () => json(SUITE) },
  { match: (m, p) => p === '/agent-eval/agents/a1/runs', reply: () => json({ rows: [{ id: 'r2', agentVersion: 3, status: 'succeeded', passRate: 85, passed: 1, total: 2, avgScore: 84.5, finishedAt: '2026-12-07T10:00:00', trigger: 'manual' }], total: 1 }) },
  { match: (m, p) => p === '/agent-eval/runs/r2', reply: () => json(RUN) },
  { match: (m, p) => p === '/provider/available', reply: () => json([]) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
      menus: [{
        path: '/quality', renderAs: 'sidebar',
        children: [{ id: 1, name: '智能体评测', path: '/quality?view=agent', renderAs: 'tab' }]
      }]
    })
  },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) }
]

const apiReply = (method, path) => {
  const hit = ROUTES.find(r => r.match(method, path))
  return hit ? hit.reply() : json(null)
}

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('ai_token', 'smoke-token'))
  await page.route('**/proxy/api/ai/**', route => {
    const req = route.request()
    const path = new URL(req.url()).pathname.replace('/proxy/api/ai', '')
    return route.fulfill(apiReply(req.method(), path))
  })
})

test('智能体评测页能开：门禁表 + 进详情 + 三个页内页签 + 弹窗', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const listed = page.waitForResponse(r => r.url().includes('/agent-eval/summary'))
  await page.goto('/quality?view=agent')
  await listed

  // 1) 总览：统计条 + 门禁表（子组件若装配错位这里整块消失）
  await expect(page.locator('.ae-page')).toBeVisible()
  await expect(page.getByText('已建立评测集')).toBeVisible()
  await expect(page.locator('.stat-row .stat')).toHaveCount(4)
  await expect(page.locator('.agent-name').filter({ hasText: '冒烟智能体' })).toBeVisible()
  await expect(page.getByText('达标', { exact: true }).first()).toBeVisible()

  // 2) 评测口径折叠块能展开
  await page.getByText('查看评测口径').click()
  await expect(page.locator('.help-card')).toBeVisible()

  // 3) 进详情：面包屑 + 概览卡 + 三个页内页签
  await page.locator('.tbl-card a.link').filter({ hasText: '详情' }).first().click()
  await expect(page.locator('.crumb')).toBeVisible()
  await expect(page.locator('.crumb')).toContainText('冒烟智能体')
  await expect(page.locator('.sum-grid')).toBeVisible()
  for (const label of ['本次结果', '历史运行', '评测集']) {
    await expect(page.locator('.inner-tab').filter({ hasText: label })).toBeVisible()
  }
  // 本次结果默认页签：结果行渲染
  await expect(page.getByText('冒烟用例一：报销流程怎么走？').first()).toBeVisible()

  // 4) 历史运行页签
  await page.locator('.inner-tab').filter({ hasText: '历史运行' }).click()
  await expect(page.getByText('手动').first()).toBeVisible()

  // 5) 评测集页签：套件设置 + 用例列表
  await page.locator('.inner-tab').filter({ hasText: '评测集' }).click()
  await expect(page.locator('.suite-set')).toBeVisible()
  await expect(page.getByText('套件设置')).toBeVisible()
  await expect(page.getByText('冒烟用例二：差旅标准是多少？')).toBeVisible()

  // 6) 弹窗：运行回归确认（装配层若漏了 modals 子视图，这里点不动）
  await page.getByRole('button', { name: /运行回归/ }).first().click()
  await expect(page.getByText('预计模型调用')).toBeVisible()
  await page.locator('.ant-modal-close').first().click()
  await expect(page.locator('.ant-modal-wrap')).toBeHidden()

  // 7) 返回总览
  await page.locator('.crumb a.back').click()
  await expect(page.locator('.stat-row')).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
