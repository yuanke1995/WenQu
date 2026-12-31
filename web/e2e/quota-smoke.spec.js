import { test, expect } from '@playwright/test'

// 配额与限流管理页 + 个人 API 密钥配额弹窗冒烟：
// 验「页面能开 + 概览/默认卡/429 归因/挂起表渲染 + 弹窗生效预览 + Key 配额弹窗」。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const OVERVIEW = {
  tenantId: 't_smoke',
  tenantConcurrencyUsed: 3,
  tenantConcurrencyLimit: 512,
  tenantSuspendedUsed: 1,
  tenantSuspendedLimit: 256,
  denied7d: 10,
  deniedByDimension: [
    { dimension: 'rate.chat', count: 8 },
    { dimension: 'concurrency.run', count: 2 }
  ],
  platformDefaults: [
    { dimension: 'rate.chat', subjectType: null, limit: 10, windowSeconds: 60 },
    { dimension: 'concurrency.run', subjectType: 'api_key', limit: 64, windowSeconds: null },
    { dimension: 'concurrency.run', subjectType: 'tenant', limit: 512, windowSeconds: null }
  ],
  subjects: [
    {
      subjectType: 'api_key', subjectId: 'key-1', subjectName: '知识库问答助手', subjectPrefix: 'sk-smoke', concurrencyUsed: 2, concurrencyLimit: 64,
      concurrencySource: 'subject', suspendedUsed: 0, suspendedLimit: 32, suspendedSource: 'platform',
      rateChatUsed: 4, rateChatLimit: 120, rateChatWindowSeconds: 60, rateChatSource: 'subject',
      usage30dCalls: 42
    }
  ],
  waitingRuns: [
    {
      runId: 'run-wait-1', subjectType: 'user', subjectId: 'u-smoke', subjectName: '冒烟用户', sessionId: 's1',
      waitingKind: 'tool', waitingSince: '2026-12-30T08:00:00', waitingMinutes: 1500
    }
  ]
}

const POLICIES = [
  {
    id: 'p1', tenantId: 't_smoke', subjectType: 'api_key', subjectId: 'key-1', subjectName: '知识库问答助手', subjectPrefix: 'sk-smoke',
    dimension: 'rate.chat', limitValue: 120, windowSeconds: 60, updatedBy: 'u-smoke',
    updateTime: '2026-12-31T14:20:00'
  }
]

const DENIALS = [
  { day: '2026-12-31', apiKeyId: 'key-1', apiKeyName: '知识库问答助手', endpoint: '/v1/agents/{id}/runs', reason: 'rate_limited:rate.chat', calls: 8 }
]

const ROUTES = [
  { match: (m, p) => p === '/quota/overview', reply: () => json(OVERVIEW) },
  { match: (m, p) => p === '/quota/policies' && m === 'GET', reply: () => json(POLICIES) },
  { match: (m, p) => p === '/quota/denials', reply: () => json(DENIALS) },
  {
    match: (m, p) => p === '/quota/denials/overview',
    reply: () => json({
      days: 7, total: 8, today: 8, todayTopDimension: 'rate.chat', affectedSubjects: 1,
      topSubjectName: '知识库问答助手', topSubjectCalls: 8,
      daily: [
        { day: '2026-12-25', count: 0 }, { day: '2026-12-26', count: 0 },
        { day: '2026-12-27', count: 0 }, { day: '2026-12-28', count: 0 },
        { day: '2026-12-29', count: 0 }, { day: '2026-12-30', count: 0 },
        { day: '2026-12-31', count: 8 }
      ]
    })
  },
  {
    match: (m, p) => p === '/api-key/list',
    reply: () => json([
      {
        id: 'key-1', name: '知识库问答助手', keyPrefix: 'sk-smoke', disabled: false, scopes: ['chat'],
        mcpEnabled: false, expired: false, expiring: false, lastUsedAt: '2026-12-31T10:00:00',
        actAsUid: 'u-smoke', createdBy: 'u-smoke', createTime: '2026-12-01T10:00:00',
        usage30dCalls: 42, usage30dTokens: 1200
      }
    ])
  },
  {
    match: (m, p) => p === '/api-key/key-1/quota',
    reply: () => json({
      keyId: 'key-1', name: '知识库问答助手', keyPrefix: 'sk-smoke', rateLimitEnabled: true,
      quotas: [
        { dimension: 'rate.chat', limit: 120, windowSeconds: 60, used: 4, remaining: 116, resetAt: '2026-12-31T12:00:00Z', source: 'subject' },
        { dimension: 'concurrency.run', limit: 64, windowSeconds: null, used: 2, remaining: 62, resetAt: null, source: 'platform' }
      ]
    })
  },
  { match: (m, p) => p === '/api-key/insights', reply: () => json(null) },
  { match: (m, p) => p === '/api-key/scopes', reply: () => json({ all: ['chat'], default: ['chat'] }) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', uid: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
      menus: [
        { path: '/admin', renderAs: 'sidebar', children: [{ id: 1, name: '配额与限流', path: '/quota', renderAs: 'tab' }] }
      ]
    })
  },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) },
  { match: (m, p) => p === '/notification/list', reply: () => json({ items: [], unread: 0 }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) }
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

test('配额与限流页能开：KPI + 默认卡 + 429 归因 + 挂起表 + 弹窗生效预览', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const loaded = page.waitForResponse(r => r.url().includes('/quota/overview'))
  await page.goto('/quota')
  await loaded

  await expect(page.getByRole('heading', { name: '配额与限流' })).toBeVisible()
  // KPI：生效覆盖策略 / 活跃顶层 Run / 挂起中 / 近 7 天 429
  await expect(page.locator('.quota-kpi', { hasText: '生效覆盖策略' })).toContainText('1')
  await expect(page.locator('.quota-kpi', { hasText: '活跃顶层 Run' })).toContainText('3 / 512')
  await expect(page.locator('.quota-kpi', { hasText: '近 7 天 429 拒绝' })).toContainText('10')
  // 覆盖表：来源列 + 平台默认对照副行
  await expect(page.getByText('平台默认 10 次 / 60 秒').first()).toBeVisible()
  await expect(page.locator('.quota-src', { hasText: '覆盖' }).first()).toBeVisible()
  // 平台默认（热更）卡 + 429 按维度归因
  await expect(page.locator('.quota-card', { hasText: '平台默认（热更）' })).toContainText('10 次 / 60 秒')
  await expect(page.locator('.quota-denyrow', { hasText: '对话请求' })).toContainText('8')
  // 主体用量：rate.chat 与近 30 天调用
  await expect(page.locator('.ant-table-row', { hasText: '42 次' }).first()).toContainText('知识库问答助手')
  // 挂起中的 Run：超过 24h 标记长期挂起
  await expect(page.locator('.quota-long')).toContainText('1 天')
  // 进入「429 拒绝详情」页：KPI3 + 明细表（日期/次数列必须渲染）+ 按日柱状图 + 调整额度直达弹窗
  await page.getByRole('button', { name: '详情 →' }).click()
  await expect(page.getByRole('heading', { name: '429 拒绝详情' })).toBeVisible()
  await expect(page.locator('.quota-kpi', { hasText: '今日拒绝' })).toContainText('8')
  await expect(page.locator('.quota-kpi', { hasText: '受影响主体' })).toContainText('知识库问答助手')
  const denyRow = page.locator('.ant-table-row', { hasText: 'rate_limited:rate.chat' }).first()
  await expect(denyRow).toContainText('2026-12-31')
  await expect(denyRow).toContainText('对话请求')
  await expect(denyRow).toContainText('8')
  await expect(page.locator('.quota-daybar')).toHaveCount(7)
  await expect(page.locator('.quota-daybar', { hasText: '12-31' })).toContainText('8')
  await denyRow.getByRole('button', { name: '调整额度' }).click()
  await expect(page.locator('.quota-preview')).toContainText('生效预览')
  await page.locator('.ant-modal button').filter({ hasText: /取\s*消/ }).first().click()
  await expect(page.locator('.ant-modal')).toBeHidden()
  await page.getByRole('button', { name: /返回总览/ }).click()
  await expect(page.getByRole('heading', { name: '配额与限流' })).toBeVisible()

  // 新建覆盖弹窗：生效预览可见（平台默认 → 覆盖）
  await page.getByRole('button', { name: /新建覆盖/ }).click()
  await expect(page.locator('.quota-preview')).toContainText('生效预览')
  await expect(page.locator('.quota-preview')).toContainText('平台默认')
  await expect(page.locator('.quota-preview')).toContainText('60 次 / 60 秒')

  expect(pageErrors).toEqual([])
})

test('API 密钥面板：配额按钮打开只读配额与用量弹窗', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  await page.goto('/profile?panel=apikeys')
  await expect(page.getByText('知识库问答助手').first()).toBeVisible()
  await page.getByRole('button', { name: '配额', exact: true }).first().click()
  await expect(page.getByText('配额主体是这把 Key 自己')).toBeVisible()
  await expect(page.getByText('120', { exact: true }).first()).toBeVisible()
  await expect(page.getByText('4 / 116').first()).toBeVisible()
  await expect(page.locator('.key-quota-bar').first()).toBeVisible()
  await expect(page.getByText('3%').first()).toBeVisible()
  await expect(page.getByText('主体覆盖').first()).toBeVisible()

  expect(pageErrors).toEqual([])
})
