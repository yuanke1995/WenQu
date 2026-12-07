import { test, expect } from '@playwright/test'

// 市场页整页冒烟：只验「页头 + 类型页签 + 工具行 + 卡片网格 + 详情弹窗」。
// 这一页在 2026-12 做过一次大拆分（974 → 装配层 + 三个子视图 + 两个域模块 + 一份口径表），
// 拆分最典型的坏法是装配层错位：页签不渲染、卡片空、详情弹窗打不开、provide 的名字漏给。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const ITEMS = [
  {
    id: 'm1', itemType: 'skill', name: 'report-helper', summary: '报表口径核对：出现「报表」时用它',
    authorName: '张三', authorUid: 'u1', version: '1.2.0', installed: false, hasUpdate: false,
    online: true, tags: ['报表'], installCount: 7, updateTime: Date.now() - 86400e3
  },
  {
    id: 'm2', itemType: 'skill', name: 'code-review', summary: '代码审查三清单',
    authorName: '李四', authorUid: 'u2', version: '0.9.0', installed: true, installedVersion: '0.8.0',
    hasUpdate: true, online: true, tags: ['代码'], installCount: 3, updateTime: Date.now() - 7200e3
  }
]

const COUNTS = { byType: { skill: 2, agent: 0, workflow: 0, mcp: 0 }, installed: 1, mine: 0, updates: 1 }

const ROUTES = [
  {
    // 首屏探针（pageSize=1）与正常列表共用同一端点：只差 pageSize，回同一份即可
    match: (m, p) => p === '/market/list',
    reply: () => json({ items: ITEMS, total: 2, counts: COUNTS })
  },
  {
    match: (m, p) => p === '/market/m1',
    reply: () => json({ ...ITEMS[0], description: '## 用法\n核对报表口径。' })
  },
  {
    match: (m, p) => p === '/market/m1/versions',
    reply: () => json({ items: [{ version: '1.2.0', createTime: Date.now() - 86400e3 }], newItems: [], matched: true })
  },
  { match: (m, p) => p === '/market/updates', reply: () => json({ count: 1, items: [] }) },
  { match: (m, p) => p === '/market/mine/stats', reply: () => json({ byItem: {} }) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'user', admin: false,
      menus: [{
        path: '/agents', renderAs: 'sidebar',
        children: [{ id: 1, name: '市场', path: '/market', renderAs: 'tab' }]
      }]
    })
  },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) },
  { match: (m, p) => p === '/notification/list', reply: () => json({ items: [], unread: 0 }) },
  { match: (m, p) => p === '/agent/available' || p === '/agent/consultable', reply: () => json([]) },
  { match: (m, p) => p.startsWith('/skill/available'), reply: () => json([]) },
  { match: (m, p) => p === '/mcp/status', reply: () => json({ toolsEnabled: true, servers: [] }) }
]

const apiReply = (method, path) => {
  const hit = ROUTES.find(r => r.match(method, path))
  return hit ? hit.reply() : json(null)
}

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('ai_token', 'smoke-token')
    localStorage.removeItem('market_tab')
  })
  await page.route('**/proxy/api/ai/**', route => {
    const req = route.request()
    const path = new URL(req.url()).pathname.replace('/proxy/api/ai', '')
    return route.fulfill(apiReply(req.method(), path))
  })
})

test('市场页能开：页头 + 类型页签 + 工具行 + 卡片网格 + 详情弹窗', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const loaded = page.waitForResponse(r => r.url().includes('/market/list') && r.url().includes('pageSize=24'))
  await page.goto('/market')
  await loaded

  // 1) 页头：搜索框 + 上架按钮（页头是独立子视图）
  await expect(page.getByPlaceholder('搜索名称/简介/标签')).toBeVisible()
  await expect(page.getByRole('button', { name: /上架/ }).first()).toBeVisible()

  // 2) 类型页签：四个类型 + 我安装的 + 我的上架（页签条留在装配层）
  await expect(page.locator('.mk-tabs .ant-tabs-tab')).toHaveCount(6)
  await expect(page.locator('.mk-tabs .mk-badge').first()).toHaveText('2')

  // 3) 工具行：排序 + 标签 chips（工具行在页签内容子视图里）
  await expect(page.locator('.mk-toolbar .mk-sort')).toBeVisible()
  await expect(page.locator('.mk-toolbar .mk-chip', { hasText: '报表' })).toBeVisible()

  // 4) 卡片网格：两张卡都在，卡面口径走 marketFormat（有更新的那张显示区间版本）
  await expect(page.locator('.mk-card-name', { hasText: 'report-helper' })).toBeVisible()
  await expect(page.locator('.mk-card-name', { hasText: 'code-review' })).toBeVisible()
  await expect(page.locator('.mk-card', { hasText: 'code-review' })).toContainText('已装 v0.8.0 → v0.9.0')

  // 5) 详情按钮 → 详情弹窗打开（弹窗在独立子视图里）
  await page.locator('.mk-card', { hasText: 'report-helper' }).first()
    .getByRole('button', { name: '详情' }).click()
  await expect(page.locator('.ant-modal-wrap')).toBeVisible()
  await expect(page.getByText('核对报表口径')).toBeVisible()
  await expect(page.getByRole('button', { name: '版本历史' })).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
