import { test, expect } from '@playwright/test'

// 检索评估页整页冒烟：只验「页面能开 + 页头统计 + 五个页签能切 + 总览卡渲染」。
// 这一页在 2026-12 做过一次大拆分（1577 → 装配层 + 五个页签子视图 + 弹窗组 + 三个域模块），
// 拆分最典型的坏法是装配层错位：子组件静默消失、provide/inject 键名对不上、切页签白屏。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const OVERVIEW = {
  caseCount: 25,
  qualityScore: 82,
  set: { id: 's1', version: 3, generatedAt: '2026-12-01 10:00:00', source: 'generated', baselineRunId: '' },
  lastRun: {
    id: 'run1', createTime: '2026-12-07 10:00:00', triggerKind: 'manual', status: 'succeeded',
    metrics: { 'recall@5': 0.82, MRR: 0.71, hitRate: 0.92 },
    groups: [{ name: '当前配置', judgeScore: 0.8 }]
  },
  baselineRun: { metrics: { 'recall@5': 0.78 } },
  lastAutoReport: { status: 'ok', metrics: { 'recall@5': 0.82, MRR: 0.71, hitRate: 0.92 } },
  trend: [{ createTime: '2026-12-07 10:00:00', metrics: { 'recall@5': 0.82, MRR: 0.71, hitRate: 0.92 } }],
  issues: { miss: [], low: [], stale: [] }
}

const CASES = {
  rows: [{
    id: 'c1', question: '冒烟问题：报销流程怎么走？', source: 'session', quality: 'verified',
    expectedKnowledgeIds: ['k1'], expectedTitles: [{ id: 'k1', title: '报销制度' }],
    tags: [], note: '', humanVerified: 1, enabled: 1, lastRecall5: 1
  }],
  total: 1, page: 1, counts: { all: 1, miss: 0, low: 0, stale: 0, unverified: 0, verified: 1, disabled: 0 },
  set: { id: 's1', version: 3 }
}

const ROUTES = [
  { match: (m, p) => p === '/eval/overview', reply: () => json(OVERVIEW) },
  { match: (m, p) => p === '/eval/cases', reply: () => json(CASES) },
  { match: (m, p) => p === '/eval/runs', reply: () => json({ rows: [], total: 0, page: 1 }) },
  {
    match: (m, p) => p === '/eval/runs/run1',
    reply: () => json({
      run: { id: 'run1', createTime: '2026-12-07 10:00:00', status: 'succeeded', setVersion: 3 },
      groups: [{ name: '当前配置' }], refTitles: {}
    })
  },
  {
    match: (m, p) => p === '/eval/runs/run1/results',
    reply: () => json({
      total: 1,
      rows: [{
        caseId: 'c1', question: '冒烟问题：报销流程怎么走？', expectedIds: ['k1'],
        hits: [{ knowledgeId: 'k1', title: '报销制度', score: 0.91 }],
        recallAtK: { 'recall@5': 1 }, mrr: 1, firstRank: 1,
        expectedCount: 1, hitCount: 1, judgeCovered: 1
      }]
    })
  },
  { match: (m, p) => p === '/eval/last-report', reply: () => json(null) },
  {
    match: (m, p) => p === '/eval/governance/latest',
    reply: () => json({
      status: 'done', itemCount: 1, staleCount: 1, unverifiedCount: 0, falseAnswerCount: 0,
      report: {
        scannedAt: '2026-12-11 10:00:00', setCount: 1, caseCount: 1,
        stale: [{ caseId: 'c1', question: '冒烟问题：报销流程怎么走？', setId: 's1', setVersion: 3, scopeKbId: null, staleIds: ['k9'] }],
        unverified: [], falseAnswer: []
      }
    })
  },
  { match: (m, p) => p === '/eval/answer-report', reply: () => json({ report: null, history: [], running: false }) },
  { match: (m, p) => p === '/config', reply: () => json({}) },
  { match: (m, p) => p === '/kb/list', reply: () => json([{ id: 'k1', name: '冒烟知识库' }]) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
      menus: [{
        path: '/quality', renderAs: 'sidebar',
        children: [{ id: 1, name: '检索评估', path: '/quality?view=eval', renderAs: 'tab' }]
      }]
    })
  },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) },
  { match: (m, p) => p === '/provider/available', reply: () => json([]) }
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

test('检索评估页能开：页头统计 + 总览卡 + 五屏能切', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const listed = page.waitForResponse(r => r.url().endsWith('/eval/overview'))
  await page.goto('/quality?view=eval')
  await listed

  // 1) 页头与总览：拆分后子组件若装配错位，这里会整块消失
  await expect(page.locator('.ev-page')).toBeVisible()
  await expect(page.getByText('25 条用例')).toBeVisible()
  await expect(page.locator('.ev-health')).toBeVisible()
  await expect(page.getByText('检索健康度')).toBeVisible()

  // 2) 五屏都在，且能切换（各屏是独立子组件，键名对不上就白屏）
  for (const label of ['今日概览', '诊断台', '实验台', '运行档案', '标签治理']) {
    await expect(page.locator('.ev-tab').filter({ hasText: label })).toBeVisible()
  }
  const casesLoaded = page.waitForResponse(r => r.url().includes('/eval/cases?'))
  await page.locator('.ev-tab').filter({ hasText: '诊断台' }).click()
  await casesLoaded
  await expect(page.locator('.ev-case-q').getByText('冒烟问题：报销流程怎么走？')).toBeVisible()
  await page.getByRole('button', { name: '诊断', exact: true }).click()
  await expect(page.getByText('用例诊断')).toBeVisible()
  await expect(page.locator('.ev-diag-summary')).toContainText('命中正常')
  await expect(page.locator('.ev-diag-row.expected')).toContainText('报销制度')
  await page.getByRole('button', { name: '关闭', exact: true }).click()

  await page.locator('.ev-tab').filter({ hasText: '实验台' }).click()
  await expect(page.getByText('用例范围')).toBeVisible()

  await page.locator('.ev-tab').filter({ hasText: '运行档案' }).click()
  await expect(page.getByText('运行历史')).toBeVisible()

  await page.locator('.ev-tab').filter({ hasText: '标签治理' }).click()
  await expect(page.getByText('待处理清单')).toBeVisible()
  await expect(page.locator('.ev-gov-list').getByText('冒烟问题：报销流程怎么走？')).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
