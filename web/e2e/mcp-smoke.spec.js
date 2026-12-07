import { test, expect } from '@playwright/test'

// MCP 外部工具页整页冒烟：只验「页头 + 服务卡渲染 + 展开工具清单 + 添加弹窗 + 失败卡详情」。
// 这一页在 2026-12 做过一次大拆分（1039 → 装配层 + 三个子视图 + 三个域模块 + 一份口径表），
// 拆分最典型的坏法是装配层错位：卡片不渲染、展开点了没反应、弹窗打不开、失败原因不显示。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const SERVERS = [
  {
    id: 's1', name: '时间工具', url: 'http://127.0.0.1:8931/mcp', type: 'streamable',
    scope: 'personal', enabled: true, connected: true, toolCount: 2, state: 'ready', hasHeaders: false,
    tools: [
      { name: 'now', label: '当前时间', description: '返回当前时间' },
      { name: 'parse', label: '', description: '解析时间字符串' }
    ]
  },
  {
    id: 's2', name: '坏掉的服务', url: 'http://127.0.0.1:9999/mcp', type: 'streamable',
    scope: 'personal', enabled: true, connected: false, toolCount: 0,
    state: 'failed:connection refused', hasHeaders: false, tools: []
  }
]

const ROUTES = [
  { match: (m, p) => p.startsWith('/mcp/status'), reply: () => json({ toolsEnabled: true, servers: SERVERS }) },
  { match: (m, p) => p.startsWith('/mcp/stats'), reply: () => json({ total: 5, success: 4, failed: 1, avgMs: 120, byServer: [], byTool: [] }) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'user', admin: false,
      menus: [{
        path: '/agents', renderAs: 'sidebar',
        children: [{ id: 1, name: 'MCP 外部工具', path: '/agents?tab=mcp', renderAs: 'tab' }]
      }]
    })
  },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) },
  { match: (m, p) => p === '/notification/list', reply: () => json({ items: [], unread: 0 }) },
  { match: (m, p) => p === '/agent/available' || p === '/agent/consultable', reply: () => json([]) },
  { match: (m, p) => p.startsWith('/skill/available'), reply: () => json([]) }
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

test('MCP 页能开：页头 + 服务卡 + 展开工具 + 失败详情 + 添加弹窗', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const loaded = page.waitForResponse(r => r.url().includes('/mcp/status'))
  await page.goto('/agents?tab=mcp')
  await loaded

  // 1) 页头：计数 + 统计 + 添加按钮（页头是独立子视图）
  await expect(page.locator('.head-count')).toBeVisible()
  await expect(page.locator('.head-stats')).toBeVisible()
  await expect(page.getByRole('button', { name: /添加服务/ })).toBeVisible()

  // 2) 服务卡：两个都在（列表是独立子视图）
  await expect(page.locator('.mcp-card-name', { hasText: '时间工具' })).toBeVisible()
  await expect(page.locator('.mcp-card-name', { hasText: '坏掉的服务' })).toBeVisible()
  await expect(page.locator('.mcp-state', { hasText: '已连接 · 2 个工具' }).first()).toBeVisible()

  // 3) 展开已连接服务 → 工具清单（含中文名与原名两段）
  await page.locator('.mcp-card-top', { hasText: '时间工具' }).click()
  await expect(page.locator('.mcp-tool-label', { hasText: '当前时间' })).toBeVisible()
  await expect(page.locator('.mcp-tool-raw', { hasText: 'now' })).toBeVisible()

  // 4) 展开失败服务 → 人话原因（错误映射表接线）
  await page.locator('.mcp-card-top', { hasText: '坏掉的服务' }).click()
  await expect(page.locator('.mcp-fail-reason')).toBeVisible()
  await expect(page.locator('.mcp-fail-reason')).toContainText('拒绝连接')

  // 5) 添加弹窗能开（弹窗在独立子视图里）
  await page.getByRole('button', { name: /添加服务/ }).click()
  await expect(page.locator('.mcp-form-modal')).toBeVisible()
  await expect(page.getByText('添加服务', { exact: true }).last()).toBeVisible()
  await expect(page.getByText('认证与请求头')).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
