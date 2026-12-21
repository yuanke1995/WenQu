import { test, expect } from '@playwright/test'

// 技能页整页冒烟：只验「统计条 + 筛选行 + 卡片网格 + 卡片展开详情 + 新建弹窗」。
// 这一页在 2026-12 做过一次大拆分（1028 → 装配层 + 五个子视图 + 两个域模块 + 一份口径表），
// 拆分最典型的坏法是装配层错位：统计条消失、卡片不渲染、点卡片不开抽屉、弹窗打不开。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const SKILLS = [
  {
    name: 'report-helper', description: '报表口径核对：出现「报表」「口径」时用它', category: '表单表格',
    source: 'user', disabled: false, reads30d: 12, lastUsedAt: Date.now() - 3600e3,
    updatedAt: Date.now() - 7200e3, series7d: [1, 2, 1, 3, 2, 2, 1], editable: true, deletable: true,
    disableable: true, bodyExcerpt: '步骤骨架'
  },
  {
    name: 'code-review', description: '代码审查三清单', category: '代码审查',
    source: 'builtin', disabled: false, reads30d: 0, lastUsedAt: null,
    updatedAt: Date.now() - 86400e3, series7d: [0, 0, 0, 0, 0, 0, 0], editable: false, deletable: false,
    disableable: true, bodyExcerpt: '分栈清单'
  }
]

const ROUTES = [
  {
    match: (m, p) => p === '/skill/list',
    reply: () => json({
      skills: SKILLS,
      summary: { total: 2, active: 2, reads30dTotal: 12, zeroCall: 1, missingDesc: 0 },
      limits: { zipMB: 24, files: 120 }
    })
  },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'user', admin: false,
      menus: [{
        path: '/agents', renderAs: 'sidebar',
        children: [{ id: 1, name: '技能', path: '/agents?tab=skills', renderAs: 'tab' }]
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
  await page.addInitScript(() => localStorage.setItem('ai_token', 'smoke-token'))
  await page.route('**/proxy/api/ai/**', route => {
    const req = route.request()
    const path = new URL(req.url()).pathname.replace('/proxy/api/ai', '')
    return route.fulfill(apiReply(req.method(), path))
  })
})

test('技能页能开：统计条 + 筛选行 + 卡片网格 + 新建弹窗', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const loaded = page.waitForResponse(r => r.url().includes('/skill/list'))
  await page.goto('/agents?tab=skills')
  await loaded

  // 1) 统计条：五张卡 + 搜索/新建（统计条是独立子视图）
  await expect(page.locator('.statbar .stat')).toHaveCount(5)
  await expect(page.getByRole('button', { name: /新建技能/ })).toBeVisible()

  // 2) 筛选行：状态分段 + 分类 chips（筛选行是独立子视图）
  await expect(page.locator('.filterbar .seg-item').first()).toBeVisible()
  await expect(page.locator('.filterbar .chip', { hasText: '全部分类' })).toBeVisible()

  // 3) 卡片网格：两张卡都在（卡面口径走 skillsFormat）
  await expect(page.locator('.skill-card-name', { hasText: 'report-helper' })).toBeVisible()
  await expect(page.locator('.skill-card-name', { hasText: 'code-review' })).toBeVisible()
  // 零调用那张有「从未被读取」字样（isZero 口径）
  await expect(page.locator('.skill-card', { hasText: 'code-review' })).toContainText('从未被读取')

  // 4) 点卡片 → 详情抽屉打开（卡片点击与抽屉装配）
  await page.locator('.skill-card', { hasText: 'report-helper' }).first().click()
  await expect(page.locator('.ant-drawer')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.locator('.ant-drawer-open')).toBeHidden()

  // 5) 新建弹窗能开（弹窗在独立子视图里）
  await page.getByRole('button', { name: /新建技能/ }).click()
  await expect(page.locator('.ant-modal-wrap')).toBeVisible()
  await expect(page.getByText('创建方式')).toBeVisible()
  await expect(page.getByText('SKILL.md 实时预览')).toBeVisible()
  await page.locator('.ant-modal-wrap .key-modal-foot .ghost').click()
  await expect(page.locator('.ant-modal-wrap')).toBeHidden()

  // 6) ⋯ 菜单 → 删除：装配层必须把 onCardMenu 提供进来，否则点击只抛 TypeError、确认框不出现
  await page.locator('.skill-card', { hasText: 'report-helper' }).locator('.dots-btn').click()
  const delItem = page.locator('.ant-dropdown:not(.ant-dropdown-hidden) .ant-dropdown-menu-item',
    { hasText: '删除' })
  await expect(delItem).toBeVisible()
  await delItem.click()
  await expect(page.locator('.ant-modal-confirm-title')).toContainText('删除技能「report-helper」？')
  await page.locator('.ant-modal-confirm-btns .ant-btn').first().click()
  await expect(page.locator('.ant-modal-confirm')).toBeHidden()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
