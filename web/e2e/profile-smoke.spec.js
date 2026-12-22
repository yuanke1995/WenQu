import { test, expect } from '@playwright/test'

// 个人设置页整页冒烟：只验「页面能开 + 左侧分类能切 + 各面板渲染 + 深链直达」。
// 这一页在 2026-12 做过一次大拆分（1217 → 装配层 + 六个面板子视图 + 五个域模块），
// 拆分最典型的坏法是装配层错位：面板静默消失、provide/inject 键名对不上、切面板白屏。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const ROUTES = [
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '', memoryEnabled: true }) },
  {
    match: (m, p) => p === '/user/settings',
    reply: () => json({
      fields: [
        { path: 'chat.maxContextHits', key: 'maxContextHits', panel: 'retrieval', type: 'number', def: 8, label: '回答最多带几条知识块' },
        { path: 'webSearch.provider', key: 'provider', panel: 'webSearch', type: 'select', def: 'generic', label: '搜索服务商' },
        { path: 'webSearch.maxResults', key: 'maxResults', panel: 'webSearch', type: 'number', def: 10, label: '每次取几条' }
      ],
      values: {}, globals: { 'chat.maxContextHits': 8 }, tips: {}
    })
  },
  {
    match: (m, p) => p === '/notification/preferences',
    reply: () => json({ mutedTypes: [], mailTypes: [], mailEnabled: false, email: '' })
  },
  { match: (m, p) => p === '/webpush/config', reply: () => json({ reason: 'insecure', ok: false, devices: [] }) },
  {
    match: (m, p) => p === '/memory',
    reply: () => json({ content: '## 工作习惯\n- 先读文档\n', size: 30, tokens: 20, maxTokens: 4000, maxChars: 8000, over: false, daily: [], lastConsolidatedAt: '' })
  },
  { match: (m, p) => p === '/agents', reply: () => json([]) },
  { match: (m, p) => p === '/session-shares', reply: () => json([]) },
  // API 密钥面板（独立组件 ApiKeysPanel）：列表 + 接入漏斗 + 能力范围目录
  { match: (m, p) => p === '/api-key/list', reply: () => json([]) },
  { match: (m, p) => p === '/api-key/insights', reply: () => json(null) },
  { match: (m, p) => p === '/api-key/scopes', reply: () => json({ all: ['chat', 'kb'], default: ['chat'] }) },
  { match: (m, p) => p === '/auth/me', reply: () => json({ user: 'u-smoke', username: '冒烟用户', avatar: '', role: 'user', admin: false, menus: [] }) },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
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

test('个人设置页能开：导航 + 六个面板能切 + 深链直达', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  await page.goto('/profile')
  await expect(page.locator('.pf-body')).toBeVisible()

  // 1) 左侧分类导航：三组七项（子组件若装配错位，导航整块消失）
  await expect(page.locator('.pf-nav')).toBeVisible()
  for (const label of ['个人资料', '账号安全', '问答偏好', '通知与推送', '我的记忆', '分享管理', 'API 密钥']) {
    await expect(page.locator('.pf-nav-item').filter({ hasText: label })).toBeVisible()
  }

  // 2) 个人资料（默认面板）：昵称就地编辑框 + 登录账号（e8555dbe 已把独立昵称块改为输入框）
  await expect(page.locator('#pf-nickname')).toBeVisible()
  await expect(page.locator('.pf-identity-account').filter({ hasText: '登录账号' })).toBeVisible()

  // 3) 问答偏好：默认模型选择器 + 个人可覆盖配置分组
  await page.locator('.pf-nav-item').filter({ hasText: '问答偏好' }).click()
  await expect(page.getByText('默认聊天模型')).toBeVisible()
  await expect(page.getByText('回答检索')).toBeVisible()

  // 4) 通知与推送：两条通道卡 + 类型清单
  await page.locator('.pf-nav-item').filter({ hasText: '通知与推送' }).click()
  await expect(page.locator('.np-ways')).toBeVisible()
  await expect(page.getByText('系统级通知')).toBeVisible()
  await expect(page.getByText('邮件提醒')).toBeVisible()

  // 5) 我的记忆：结构化的分类与条目
  await page.locator('.pf-nav-item').filter({ hasText: '我的记忆' }).click()
  await expect(page.locator('.mem-card')).toBeVisible()
  await expect(page.getByText('工作习惯')).toBeVisible()

  // 6) 账号安全：三个密码框
  await page.locator('.pf-nav-item').filter({ hasText: '账号安全' }).click()
  await expect(page.getByText('当前密码')).toBeVisible()
  await expect(page.getByText('确认新密码')).toBeVisible()

  // 7) 分享管理：空态
  await page.locator('.pf-nav-item').filter({ hasText: '分享管理' }).click()
  await expect(page.locator('.shm-card')).toBeVisible()

  // 8) API 密钥面板：工具条 + 空态（面板是独立组件，装配错位就整块消失）
  await page.locator('.pf-nav-item').filter({ hasText: 'API 密钥' }).click()
  await expect(page.locator('.akp .key-bar')).toBeVisible()
  await expect(page.getByRole('button', { name: /创建 API Key/ })).toBeVisible()
  await expect(page.getByText('还没有 API Key')).toBeVisible()

  // 9) 深链直达最后一个面板（?panel= 与 watch 的接线）
  await page.goto('/profile?panel=security')
  await expect(page.getByText('当前密码')).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
