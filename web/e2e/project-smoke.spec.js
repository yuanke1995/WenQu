import { test, expect } from '@playwright/test'

// 工作区页整页冒烟：只验「页头渲染 + 目录卡列文件 + 事项卡增删 + 记忆卡 + 改名」。
// 这一页在 2026-12 做过一次大拆分（1238 → 装配层 + 五个子视图 + 四个域模块），
// 拆分最典型的坏法是装配层错位：子组件静默消失、provide/inject 键名对不上、
// 点击后没有任何反应。后端全部假掉，不依赖 8090/线上。

const PJ_ID = 'pj-smoke'

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const PROJECT = {
  id: PJ_ID,
  name: '冒烟工作区',
  status: 'active',
  memoryIsolated: 0,
  executorId: 'ex1',
  isSshAlias: false,
  sshAlias: '',
  backendType: 'local',
  icon: '',
  color: '',
  roots: [{ path: '/tmp/smoke', alias: 'smoke', primary: true }]
}

const FILES = {
  total: 2,
  truncated: false,
  entries: [
    { path: 'smoke/notes.md', name: 'notes.md', kind: 'file', size: 2048, mtime: Date.now() - 3600e3 },
    { path: 'smoke/sub', name: 'sub', kind: 'dir', size: 0, mtime: Date.now() - 7200e3 }
  ]
}

const ITEMS = [
  { id: 'i1', title: '冒烟事项：补一份说明', status: 'open', note: '' }
]

const ROUTES = [
  { match: (m, p) => p === `/project/${PJ_ID}`, reply: () => json(PROJECT) },
  { match: (m, p) => p === `/project/${PJ_ID}/workspace-memory`, reply: () => json({ content: '# 冒烟记忆\n约定：先读文档。' }) },
  { match: (m, p) => p === `/project/${PJ_ID}/items`, reply: () => json(ITEMS) },
  { match: (m, p) => p.startsWith(`/project/${PJ_ID}/files`), reply: () => json(FILES) },
  { match: (m, p) => p === '/executor/devices', reply: () => json([{ id: 'ex1', name: '冒烟电脑', online: true }]) },
  { match: (m, p) => p === '/auth/me', reply: () => json({ user: 'u-smoke', username: 'smoke', role: 'user', admin: false, menus: [] }) },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/project/list', reply: () => json([PROJECT]) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) }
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

test('工作区页能开：页头 + 目录卡 + 事项卡 + 记忆卡 + 改名', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const loaded = page.waitForResponse(r => r.url().includes(`/project/${PJ_ID}`))
  await page.goto(`/project/${PJ_ID}`)
  await loaded

  // 1) 页头：工作区名 + 隔离开关 + 新建对话（子组件若装配错位这里整块消失）
  await expect(page.locator('.pj-head')).toBeVisible()
  await expect(page.locator('.pj-title-btn')).toHaveText('冒烟工作区')
  await expect(page.getByText('工作区隔离')).toBeVisible()
  await expect(page.locator('.pj-head .app-btn').filter({ hasText: '新建对话' })).toBeVisible()

  // 2) 目录卡：源文件夹 + 文件列表
  await expect(page.locator('.pj-dir-card')).toBeVisible()
  await expect(page.locator('.pj-root-name')).toContainText('smoke')
  await expect(page.locator('.pj-file-name').filter({ hasText: 'notes.md' })).toBeVisible()
  await expect(page.locator('.pj-file-name').filter({ hasText: 'sub' })).toBeVisible()
  await expect(page.getByText('2 项')).toBeVisible()

  // 3) 事项卡：渲染 + 折叠按钮能点（折叠态是独立子组件，键名对不上就报错）
  await expect(page.locator('.pj-item-card')).toBeVisible()
  await expect(page.locator('.pj-item-title')).toHaveText('冒烟事项：补一份说明')
  await page.locator('.pj-item-card .pj-card-toggle').click()
  await expect(page.locator('.pj-item-body')).toBeHidden()
  await page.locator('.pj-item-card .pj-card-toggle').click()
  await expect(page.locator('.pj-item-body')).toBeVisible()

  // 4) 记忆卡：内容渲染 + 编辑弹窗能开
  await expect(page.locator('.pj-mem-card')).toBeVisible()
  await expect(page.locator('.pj-mem-text')).toContainText('冒烟记忆')
  await page.locator('.pj-mem-card .app-btn').click()
  await expect(page.getByText('编辑工作区记忆')).toBeVisible()
  await page.locator('.ant-modal-close').first().click()
  await expect(page.locator('.ant-modal-wrap')).toBeHidden()

  // 5) 改名：点标题进编辑态
  await page.locator('.pj-title-btn').click()
  await expect(page.locator('.pj-name-input')).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
