import { test, expect } from '@playwright/test'

// 系统设置页整页冒烟：只验「页头 + 分层统计带 + 左侧分组导航 + 表单渲染 + 定时任务页签 + 恢复默认按钮」。
// 这一页在 2026-12 做过一次大拆分（1468 → 装配层 + 八个子视图 + 五个域模块），
// 拆分最典型的坏法是装配层错位：统计带消失、导航空白、表单不渲染、页签切了没内容。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

// 最小可用 schema：一个面板两节、三个字段（含一个工程参数），够验证折叠与分层统计
const SCHEMA = {
  panels: [
    { key: 'chat', title: '对话模型（回答行为）', sections: ['基础', '高级'] },
    { key: 'maintenance', title: '定时任务', sections: ['通用'] }
  ],
  fields: [
    {
      panel: 'chat', section: 0, group: 'chat', key: 'maxQuestionChars', backendKey: 'chat.maxQuestionChars',
      path: 'chat.maxQuestionChars', label: '问题字数上限', type: 'number', def: 60000, tier: 2
    },
    {
      panel: 'chat', section: 1, group: 'chat', key: 'sseTimeoutMs', backendKey: 'chat.sseTimeoutMs',
      path: 'chat.sseTimeoutMs', label: '流式超时', type: 'number', def: 120000, tier: 3
    },
    // 定时任务面板的「参数配置」页签只放不属于任何任务的通用参数（间隔键归运行状态表），
    // 所以这里用一个不归任何任务所有的键
    {
      panel: 'maintenance', section: 0, group: 'graphrag', key: 'enabled', backendKey: 'graphrag.enabled',
      path: 'graphrag.enabled', label: '图谱抽取', type: 'switch', def: false, tier: 2
    }
  ],
  tips: {}
}

const TASKS = [
  {
    name: '聊天附件清理', desc: '清理过期附件', configKey: 'cleanup.intervalMs', editable: true,
    intervalMs: 3600000, paused: false, running: false, relatedKeys: ['cleanup.tempFileRetentionDays'],
    successCount: 3, failCount: 0, lastSuccess: true, lastFinishedAt: Date.now() - 60000,
    lastDurationMs: 120, nextDueAt: Date.now() + 3600000, now: Date.now()
  }
]

const ROUTES = [
  { match: (m, p) => p === '/config/schema', reply: () => json(SCHEMA) },
  {
    match: (m, p) => p === '/config' && m === 'GET',
    reply: () => json({
      chat: { maxQuestionChars: { value: '60000', source: 'DB' }, sseTimeoutMs: { value: '120000', source: 'CODE_DEFAULT' } },
      cleanup: { intervalMs: { value: '3600000', source: 'DB' }, tempFileRetentionDays: { value: '7', source: 'CODE_DEFAULT' } },
      graphrag: { enabled: { value: 'false', source: 'CODE_DEFAULT' } }
    })
  },
  { match: (m, p) => p === '/schedule/tasks', reply: () => json(TASKS) },
  { match: (m, p) => p.startsWith('/schedule/runs'), reply: () => json({ rows: [], total: 0 }) },
  { match: (m, p) => p === '/search-index/stats', reply: () => json({ available: true, engine: 'lucene', indexedCount: 10, mysqlCount: 10 }) },
  { match: (m, p) => p === '/document/health', reply: () => json({ kbs: [], index: {} }) },
  { match: (m, p) => p === '/kb/list', reply: () => json([]) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
      menus: [{
        path: '/admin', renderAs: 'sidebar',
        children: [{ id: 1, name: '系统设置', path: '/settings', renderAs: 'tab' }]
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

test('系统设置页能开：统计带 + 分组导航 + 字段渲染 + 定时任务页签 + 恢复默认', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const schemaLoaded = page.waitForResponse(r => r.url().includes('/config/schema'))
  await page.goto('/settings')
  await schemaLoaded

  // 1) 页头 + 分层统计带（统计带是独立子视图）
  await expect(page.getByRole('heading', { name: '系统设置' })).toBeVisible()
  await expect(page.locator('.tier-stat')).toBeVisible()

  // 2) 左侧分组导航（独立子视图；两个面板都在）
  await expect(page.locator('.set-nav-item', { hasText: '对话模型' })).toBeVisible()
  await expect(page.locator('.set-nav-item', { hasText: '定时任务' })).toBeVisible()

  // 3) 表单：默认落在 chat 面板，字段标签可见（SchemaField 接线）
  await expect(page.getByText('问题字数上限').first()).toBeVisible()
  // 工程参数（tier3）默认铺开（没存过偏好就全显）；点开关收起后应消失
  await expect(page.getByText('流式超时').first()).toBeVisible()
  await page.locator('.engine-switch').first().click()
  await expect(page.getByText('流式超时')).toHaveCount(0)
  await page.locator('.engine-switch').first().click()
  await expect(page.getByText('流式超时').first()).toBeVisible()

  // 4) 切到「定时任务」面板：参数配置页签的字段出现（页签与面板切换接线）
  await page.locator('.set-nav-item', { hasText: '定时任务' }).click()
  await expect(page.getByText('图谱抽取').first()).toBeVisible()

  // 5) 运行状态页签：任务行渲染（useSettingsSchedule 接线 + 子视图装配）
  await page.getByRole('tab', { name: '运行状态' }).click()
  await expect(page.locator('.sched-table')).toBeVisible()
  await expect(page.getByText('聊天附件清理').first()).toBeVisible()

  // 6) 回参数配置页签：定时任务在 NO_RESET 里，不应出现「恢复本组默认」
  await page.getByRole('tab', { name: '参数配置' }).click()
  await expect(page.getByRole('button', { name: /恢复本组默认/ })).toHaveCount(0)
  // 切回对话模型面板：该组可重置，按钮应出现（NO_RESET 判定接线）
  await page.locator('.set-nav-item', { hasText: '对话模型' }).click()
  await expect(page.getByRole('button', { name: /恢复本组默认/ })).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
