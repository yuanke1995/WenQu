import { test, expect } from '@playwright/test'

// 数据看板整页冒烟：看板在 2026-12 做过一次大拆分（2291 → 841 行 + 四个页签子组件 + 三个域模块），
// 靠 `provide('dashCtx', buildDashCtx({...}))` 装配。这类装配最典型的坏法是 setup 里
// 字面量提前求值触发 TDZ（fmtTime 曾被留在 provide 之后，整页白屏），或子页签静默不渲染。
// 后端全部假掉，不依赖 8090/线上。
test.use({ permissions: ['clipboard-read', 'clipboard-write'] })

const summary = {
  total: 120,
  noHitRate: 8,
  citationRate: 92,
  dataThrough: new Date().toISOString(),
  trend: [],
  feedback: { good: 10, bad: 2, rate: 83.3 },
  topQuestions: [],
  noHitQuestions: []
}

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const ROUTES = [
  { match: (m, p) => p === '/auth/me', reply: () => json({
    user: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
    menus: [{
      id: 'menu-evaluation', path: '/quality', name: '质量',
      // 前面故意放一个别的 Tab：看板页内切 Tab 若把 ?view=dashboard 冲掉，
      // QualityPage 会回落到第一个 Tab（检索评估），整页消失——这是真实报过的回归
      children: [
        { id: 'menu-eval', path: '/quality?view=eval', name: '检索评估', renderAs: 'tab' },
        { id: 'menu-dashboard', path: '/quality?view=dashboard', name: '数据看板', renderAs: 'tab' }
      ]
    }]
  }) },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) },
  { match: (m, p) => p.startsWith('/analytics/summary'), reply: () => json(summary) },
  { match: (m, p) => p.startsWith('/analytics/actions'), reply: () => json({ counts: { total: 3, bad: 1, gap: 1, pool: 1 }, rows: [] }) },
  { match: (m, p) => p === '/analytics/alerts', reply: () => json({ triggered: false, items: [] }) },
  { match: (m, p) => p.startsWith('/trace/overview'), reply: () => json({ total: 10, successRate: 95, p95: 1200, noCitationRate: 5, trend: [] }) },
  { match: (m, p) => p.startsWith('/trace/list'), reply: () => json({ total: 0, items: [], rows: [] }) },
  { match: (m, p) => p === '/trace/stats', reply: () => json({ pending: 0, labeled: 0, dismissed: 0, lastSampledAt: '' }) },
  { match: (m, p) => p.startsWith('/trace/pool'), reply: () => json({ total: 0, items: [] }) },
  { match: (m, p) => p === '/eval/last-report', reply: () => json(null) },
  { match: (m, p) => p.startsWith('/stats/cost'), reply: () => json({ totalCost: 0, totalTokens: 0, users: [], models: [], departments: [], tenants: [] }) },
  { match: (m, p) => p === '/quota', reply: () => json([]) },
  { match: (m, p) => p === '/department/list', reply: () => json([]) },
  { match: (m, p) => p === '/user/list', reply: () => json([]) },
  { match: (m, p) => p === '/tenant', reply: () => json([]) }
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

test('数据看板能开：四个页签都能挂载（装配层不漏键）', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  await page.goto('/quality?view=dashboard')

  // 1) 页头：标题 + 数据截至（fmtTime 若 TDZ，这两处会整页报错）
  await expect(page.locator('.app-page-title', { hasText: '数据看板' })).toBeVisible()
  await expect(page.locator('.data-ts')).toContainText('数据截至')

  // 2) 总览页签：健康度卡 + KPI 行渲染
  await expect(page.getByText('问答健康度')).toBeVisible()

  // 3) 执行记录：子组件挂载出指标条与筛选表；切 Tab 不得丢掉 ?view=dashboard
  await page.getByRole('tab', { name: '执行记录' }).click()
  await expect(page.getByText('每日执行量')).toBeVisible()
  expect(page.url()).toContain('view=dashboard')

  // 4) 采样标注：漏斗渲染
  await page.getByRole('tab', { name: '采样标注' }).click()
  await expect(page.getByText('采样闭环漏斗')).toBeVisible()
  expect(page.url()).toContain('view=dashboard')

  // 5) 费用与配额：预算水位渲染
  await page.getByRole('tab', { name: '费用与配额' }).click()
  await expect(page.getByText('预算水位')).toBeVisible()
  expect(page.url()).toContain('view=dashboard')

  // 6) 切回总览仍在本页（路由改写不能把 view 冲掉）
  await page.getByRole('tab', { name: '总览' }).click()
  await expect(page.getByText('问答健康度')).toBeVisible()

  // 7) 复制链接：生成的地址必须自带 view=dashboard（新开页能直达看板）
  await page.getByRole('button', { name: '复制链接' }).click()
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toContain('view=dashboard')

  expect(pageErrors, '看板加载过程不得有未捕获异常：\n' + pageErrors.join('\n')).toEqual([])
})
