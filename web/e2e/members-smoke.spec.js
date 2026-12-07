import { test, expect } from '@playwright/test'

// 成员管理页整页冒烟：只验「页头 + 概览条 + 三个页签能切 + 用户表渲染 + 新建用户弹窗能开」。
// 这一页在 2026-12 做过一次大拆分（1185 → 装配层 + 五个子视图 + 五个域模块），
// 拆分最典型的坏法是装配层错位：概览条/表格静默消失、provide/inject 键名对不上、
// 点页签不切换、弹窗打不开。后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const USERS = [
  {
    uid: 'smoke_a', username: '冒烟甲', status: 1, roles: ['admin'], roleSources: { admin: 'manual' },
    departmentId: 'd1', lastLoginTime: '2026-12-01T09:00:00', identities: []
  },
  {
    uid: 'smoke_b', username: '冒烟乙', status: 0, roles: ['user'], roleSources: { user: 'manual' },
    departmentId: null, lastLoginTime: null, identities: []
  }
]

const DEPTS = [
  { id: 'd1', name: '研发部', parentId: null, description: '冒烟部门' }
]

const ROUTES = [
  {
    match: (m, p) => p === '/user/overview',
    reply: () => json({
      total: 2, active: 1, pendingInvites: 0, expiringGrants: 0,
      unassignedDept: 1, loggedInToday: 1, departmentCounts: { d1: 1, __unassigned__: 1 }
    })
  },
  { match: (m, p) => p.startsWith('/user/page'), reply: () => json({ items: USERS, total: USERS.length }) },
  { match: (m, p) => p === '/department/list', reply: () => json(DEPTS) },
  { match: (m, p) => p === '/role/options', reply: () => json([{ code: 'admin', name: '管理员', adminFlag: 1 }, { code: 'user', name: '成员', adminFlag: 0 }]) },
  { match: (m, p) => p === '/identity/providers', reply: () => json([]) },
  { match: (m, p) => p === '/tenant', reply: () => json([]) },
  { match: (m, p) => p.startsWith('/role/expiring'), reply: () => json([]) },
  { match: (m, p) => p === '/tenant/invites', reply: () => json([]) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'admin', admin: true, profile: 'standard',
      menus: [{
        path: '/admin', renderAs: 'sidebar',
        children: [{ id: 1, name: '成员管理', path: '/members', renderAs: 'tab' }]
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

test('成员管理页能开：概览条 + 用户表 + 三页签切换 + 新建用户弹窗', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const listed = page.waitForResponse(r => r.url().includes('/user/page'))
  await page.goto('/members')
  await listed

  // 1) 页头 + 概览条（概览条是独立子视图，装配错位就整块消失）
  await expect(page.getByRole('heading', { name: '成员管理' })).toBeVisible()
  await expect(page.locator('.mem-overview .mem-stat')).toHaveCount(6)

  // 2) 用户表：两行都在（表格列渲染依赖 membersFormat 的口径函数）
  await expect(page.locator('.mem-user .mem-name').first()).toBeVisible()
  await expect(page.locator('.mem-name', { hasText: '冒烟甲' })).toBeVisible()
  await expect(page.locator('.mem-name', { hasText: '冒烟乙' })).toBeVisible()

  // 3) 部门页签：左树有「研发部」，点它能出详情（useMembersDepts 接线）
  await page.getByRole('tab', { name: /部门/ }).click()
  await expect(page.locator('.mem-dnode', { hasText: '研发部' }).first()).toBeVisible()
  await page.locator('.mem-dnode', { hasText: '研发部' }).first().click()
  await expect(page.locator('.mem-dept-title', { hasText: '研发部' })).toBeVisible()

  // 4) 邀请页签：左表单在（useMembersInvites 接线）
  await page.getByRole('tab', { name: /邀请与在途/ }).click()
  await expect(page.getByText('生成邀请链接').first()).toBeVisible()

  // 5) 回用户页签，新建用户弹窗能开（弹窗在独立子视图里）
  await page.getByRole('tab', { name: /用户/ }).click()
  await page.getByRole('button', { name: /新建用户/ }).click()
  await expect(page.locator('.ant-modal-wrap')).toBeVisible()
  await expect(page.getByText('新建用户', { exact: true }).last()).toBeVisible()
  await page.locator('.ant-modal-close').first().click()
  await expect(page.locator('.ant-modal-wrap')).toBeHidden()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
