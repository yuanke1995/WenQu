import { test, expect } from '@playwright/test'

// 权限管理页整页冒烟：只验「页头 + 概览 + 二级导航 + 三个页签能切 + 角色工作台渲染 + 新建角色弹窗」。
// 这一页在 2026-12 做过一次大拆分（1127 → 装配层 + 四个子视图 + 三个域模块 + 元数据），
// 拆分最典型的坏法是装配层错位：页签切了但内容不出现、provide/inject 键名对不上、
// 弹窗打不开。后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const ROLES = [
  { code: 'admin', name: '管理员', description: '内置管理员', adminFlag: 1, status: 1, builtin: 1 },
  { code: 'editor', name: '内容编辑', description: '', adminFlag: 0, status: 1, builtin: 0 }
]

const MENUS = [
  { id: 1, name: '智能体', path: '/agents', renderAs: 'sidebar', sortOrder: 10, builtin: 1, visible: 1, icon: 'RobotOutlined' },
  { id: 2, name: '工作流', path: '/agents?tab=workflow', renderAs: 'tab', parentId: 1, sortOrder: 10, builtin: 1, visible: 1 }
]

const APIS = [
  { id: 1, method: 'GET', path: '/api/ai/agent/list', name: '智能体列表', module: '智能体', permissionCode: 'agent:read', menuIds: [1], builtin: 1 }
]

const ROUTES = [
  {
    match: (m, p) => p === '/role/overview',
    reply: () => json({
      summary: { roles: 2, menus: 2, apis: 1, pending: 0 },
      roles: [{ code: 'admin', name: '管理员', memberCount: 1 }, { code: 'editor', name: '内容编辑', memberCount: 0 }]
    })
  },
  { match: (m, p) => p === '/role/list', reply: () => json(ROLES) },
  { match: (m, p) => p === '/role/options', reply: () => json(ROLES.map(r => ({ code: r.code, name: r.name }))) },
  { match: (m, p) => p === '/menu/list', reply: () => json(MENUS) },
  { match: (m, p) => p === '/api/list', reply: () => json(APIS) },
  { match: (m, p) => p === '/role/permission-catalog', reply: () => json([{ code: 'agent:read', name: '查看智能体', module: '智能体' }]) },
  { match: (m, p) => p === '/role/permission-roles', reply: () => json({ 'agent:read': ['admin'] }) },
  { match: (m, p) => p === '/role/menu-roles', reply: () => json({ 1: ['admin'], 2: ['admin'] }) },
  { match: (m, p) => p === '/role/members-counts', reply: () => json({ admin: 1, editor: 0 }) },
  { match: (m, p) => p === '/department/list', reply: () => json([]) },
  { match: (m, p) => p.startsWith('/role/') && p.endsWith('/members'), reply: () => json([]) },
  { match: (m, p) => p.startsWith('/role/') && p.endsWith('/permissions'), reply: () => json({ menuIds: [], permissions: [], denies: [] }) },
  { match: (m, p) => p.startsWith('/role/') && p.endsWith('/data-scope'), reply: () => json({ scopeType: 'own', departmentId: null }) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'admin', admin: true, profile: 'standard',
      menus: [{
        path: '/admin', renderAs: 'sidebar',
        children: [{ id: 1, name: '权限管理', path: '/permissions', renderAs: 'tab' }]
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

test('权限管理页能开：概览 + 二级导航 + 三页签切换 + 角色工作台 + 新建角色弹窗', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const rolesLoaded = page.waitForResponse(r => r.url().includes('/role/list'))
  await page.goto('/permissions')
  await rolesLoaded

  // 1) 页头 + 二级导航（概览条与导航是 usePermissionsNav 的接线）
  await expect(page.getByRole('heading', { name: '权限管理' })).toBeVisible()
  await expect(page.locator('.pg-nav .pg-nav-item')).toHaveCount(5)

  // 2) 角色页签：工作台渲染出两个角色（RoleWorkbench 在独立子视图里）
  await expect(page.locator('.pg-card').first()).toBeVisible()
  await expect(page.getByText('内容编辑').first()).toBeVisible()

  // 3) 菜单页签：树形表里有「智能体」（usePermissionsMenus 接线 + 元数据图标）
  await page.getByRole('tab', { name: /菜单/ }).click()
  await expect(page.locator('.pg-name', { hasText: '智能体' }).first()).toBeVisible()

  // 4) 接口页签：一行接口 + 治理结论（usePermissionsApis 接线）
  await page.getByRole('tab', { name: /接口/ }).click()
  await expect(page.locator('.pg-path', { hasText: '/api/ai/agent/list' }).first()).toBeVisible()

  // 5) 回角色页签，新建角色弹窗能开（弹窗在独立子视图里）
  await page.getByRole('tab', { name: /角色/ }).click()
  await page.getByRole('button', { name: /新建角色/ }).click()
  await expect(page.locator('.ant-modal-wrap')).toBeVisible()
  await expect(page.getByText('新建角色', { exact: true }).last()).toBeVisible()
  await page.locator('.ant-modal-close').first().click()
  await expect(page.locator('.ant-modal-wrap')).toBeHidden()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
