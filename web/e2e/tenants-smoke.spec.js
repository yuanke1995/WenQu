import { test, expect } from '@playwright/test'

// 租户与开通页整页冒烟：只验「页头 + 平台概览 + 四个页签能切 + 租户表 + 申请工作台 + 新租户弹窗」。
// 这一页在 2026-12 做过一次大拆分（1076 → 装配层 + 六个子视图 + 三个域模块 + 一份口径表），
// 拆分最典型的坏法是装配层错位：概览条消失、页签切了没内容、provide/inject 键名对不上、
// 弹窗打不开。后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const TENANTS = [
  { id: 'default', name: '默认租户', status: 1, plan: 'standard', members: 2, tokensThisMonth: 123400, contact: '平台', note: '' },
  { id: 'acme', name: '冒烟客户', status: 1, plan: 'trial', members: 1, tokensThisMonth: 500, contact: '张三', note: '测试' }
]

const REQUESTS = [
  {
    id: 'r1', orgName: '冒烟机构', desiredId: 'smokeorg', contactName: '李四', contactEmail: 'li@smoke.dev',
    scale: '20', domain: 'smoke.dev', ssoRequested: false, purpose: '内部知识库', status: 'pending',
    waitingHours: 3, createTime: '2026-12-01T10:00:00', materials: '[]'
  }
]

const ROUTES = [
  {
    match: (m, p) => p === '/tenant/overview',
    reply: () => json({ total: 2, active: 2, suspended: 0, archived: 0, pendingRequests: 1, oldestPendingHours: 3, newThisMonth: 1 })
  },
  { match: (m, p) => p === '/tenant' && m === 'GET', reply: () => json(TENANTS) },
  { match: (m, p) => p === '/tenant/requests', reply: () => json(REQUESTS) },
  { match: (m, p) => p === '/tenant/open-invites', reply: () => json([]) },
  { match: (m, p) => p === '/tenant/auto-approve', reply: () => json({ enabled: false, domains: '' }) },
  { match: (m, p) => p.startsWith('/tenant/availability'), reply: () => json({ available: true, reason: '' }) },
  { match: (m, p) => p === '/tenant/default', reply: () => json(TENANTS[0]) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'superadmin', admin: true, profile: 'enterprise', superadmin: true,
      menus: [{
        path: '/admin', renderAs: 'sidebar',
        children: [{ id: 1, name: '租户与开通', path: '/tenants', renderAs: 'tab' }]
      }]
    })
  },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) },
  { match: (m, p) => p === '/notification/list', reply: () => json({ items: [], unread: 0 }) }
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

test('租户与开通页能开：概览 + 租户表 + 申请工作台 + 邀请/设置页签 + 新租户弹窗', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const listed = page.waitForResponse(r => r.url().includes('/tenant/requests'))
  await page.goto('/tenants')
  await listed

  // 1) 页头 + 平台概览（概览条是独立子视图，装配错位就整块消失）
  await expect(page.getByRole('heading', { name: '租户与开通' })).toBeVisible()
  await expect(page.locator('.tx-kpis .tx-kpi')).toHaveCount(4)

  // 2) 租户表：两行都在（表格列与状态文案依赖 tenantsFormat 的口径）
  await expect(page.locator('.tx-tenant-name', { hasText: '默认租户' })).toBeVisible()
  await expect(page.locator('.tx-tenant-name', { hasText: '冒烟客户' })).toBeVisible()

  // 3) 申请页签：左队列出现冒烟机构（useTenantRequests 接线）
  await page.getByRole('tab', { name: /开通申请/ }).click()
  await expect(page.locator('.tx-queue-item', { hasText: '冒烟机构' }).first()).toBeVisible()
  await expect(page.getByText('批准并开通').first()).toBeVisible()

  // 4) 开通邀请页签：左表单在（useTenantInvites 接线）
  await page.getByRole('tab', { name: /开通邀请/ }).click()
  await expect(page.getByRole('button', { name: /生成开通邀请/ })).toBeVisible()

  // 5) 开通设置页签：白名单开关在
  await page.getByRole('tab', { name: /开通设置/ }).click()
  await expect(page.getByText('域名白名单自动开通')).toBeVisible()

  // 6) 回租户页签，新租户弹窗能开（弹窗在独立子视图里）
  await page.getByRole('tab', { name: /^租户$/ }).click()
  await page.getByRole('button', { name: /新租户/ }).click()
  await expect(page.locator('.ant-modal-wrap')).toBeVisible()
  await expect(page.getByText('直接开通租户')).toBeVisible()
  await page.locator('.ant-modal-close').first().click()
  await expect(page.locator('.ant-modal-wrap')).toBeHidden()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
