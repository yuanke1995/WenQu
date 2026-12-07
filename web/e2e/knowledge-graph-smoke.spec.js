import { test, expect } from '@playwright/test'

// 知识图谱工作台整页冒烟：只验「能打开 + 三栏装配 + 工具栏 + 实体列表 + 点实体出右栏详情 + 列表视图」。
// 这一页在 2026-12 做过一次大拆分（904 → 装配层 + 四个子视图 + 两个域模块 + 一份口径表），
// 拆分最典型的坏法是装配层错位：某一栏静默消失、provide/inject 键名对不上、
// 点实体右栏空白、视图切换没反应。后端全部假掉，不依赖 8090/线上。
//
// 入口：知识库页卡片菜单「⋯ → 知识图谱」。

const KB = { id: 'kb-smoke', name: '冒烟知识库', builtin: 0, isDefault: 0, archived: 0, createdBy: 'u-smoke', docTotal: 1, chunkTotal: 2 }
const ENTITY = { id: 'e1', name: '冒烟实体', type: '概念', degree: 2, mentionCount: 3 }
const ENTITY2 = { id: 'e2', name: '第二实体', type: '机构', degree: 1, mentionCount: 1 }

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const ROUTES = [
  { match: (m, p) => p === '/kb/overview', reply: () => json({ knowledgeBases: [KB], stats: {} }) },
  { match: (m, p) => p === '/kb/list', reply: () => json([KB]) },
  { match: (m, p) => p === '/graph/kb-smoke/status', reply: () => json({ entities: 2, triples: 1, building: false }) },
  {
    match: (m, p) => p.startsWith('/graph/kb-smoke/view'),
    reply: () => json({ nodes: [ENTITY, ENTITY2], edges: [{ source: 'e1', target: 'e2', predicate: '相关', count: 1 }], limit: 300, truncated: false })
  },
  { match: (m, p) => p.startsWith('/graph/kb-smoke/triples'), reply: () => json({ rows: [{ id: 't1', subject: '冒烟实体', predicate: '相关', object: '第二实体', doc: '冒烟手册.pdf' }], total: 1 }) },
  {
    match: (m, p) => p === '/graph/kb-smoke/entity/e1',
    reply: () => json({
      entity: ENTITY, degree: 2,
      triples: [{ id: 't1', subject: '冒烟实体', predicate: '相关', object: '第二实体', doc: '冒烟手册.pdf', chunkId: 'k1' }],
      groupedByDoc: [{ doc: '冒烟手册.pdf', count: 1, facts: [{ predicate: '相关', other: '第二实体', chunkId: 'k1' }] }],
      groupedByPredicate: [{ predicate: '相关', count: 1, facts: [{ other: '第二实体', doc: '冒烟手册.pdf', chunkId: 'k1' }] }]
    })
  },
  { match: (m, p) => p === '/auth/me', reply: () => json({ user: 'u-smoke', username: 'smoke', role: 'admin', admin: true, menus: [] }) },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) },
  { match: (m, p) => p === '/provider/available', reply: () => json([{ name: 'Mock', models: [{ ref: 'mock/embed', displayName: 'Mock 向量', type: 'embedding' }] }]) },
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

test('知识图谱工作台能开：三栏 + 工具栏 + 实体列表 + 点实体出详情 + 列表视图', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const kbLoaded = page.waitForResponse(r => r.url().includes('/kb/overview'))
  await page.goto('/knowledge')
  await kbLoaded

  // 1) 从卡片菜单进图谱（装配入口）。
  //    图谱视图请求的等待必须**先挂**再点菜单：请求可能在点击返回前就已完成，
  //    先点后挂会偶发等不到（整轮并发跑时命中过一次）。
  const viewLoaded = page.waitForResponse(r => r.url().includes('/graph/kb-smoke/view'))
  await page.locator('.kb-card').first().click({ button: 'right' }).catch(() => {})
  await page.locator('.kb-card .app-icon-btn').first().click()
  await page.getByRole('menuitem', { name: '知识图谱' }).click()

  // 2) 三栏都在（左中右各是独立子视图，装配错位就整栏消失）
  await viewLoaded
  await expect(page.locator('.gx-left')).toBeVisible()
  await expect(page.locator('.gx-center')).toBeVisible()
  await expect(page.locator('.gx-right')).toBeVisible()

  // 3) 工具栏：视图切换 + 构建按钮（中栏装配）
  await expect(page.getByRole('button', { name: /构建图谱/ })).toBeVisible()
  await expect(page.locator('.graph-toolbar .ant-segmented')).toBeVisible()

  // 4) 左栏实体列表：两个实体都在（类型筛选与列表装配）
  await expect(page.locator('.gx-entity', { hasText: '冒烟实体' }).first()).toBeVisible()
  await expect(page.locator('.gx-entity', { hasText: '第二实体' }).first()).toBeVisible()

  // 5) 点实体 → 右栏出详情（provide/inject 键名对不上就白屏）
  const detailLoaded = page.waitForResponse(r => r.url().includes('/graph/kb-smoke/entity/'))
  await page.locator('.gx-entity', { hasText: '冒烟实体' }).first().click()
  await detailLoaded
  await expect(page.locator('.gx-detail-head')).toBeVisible()
  await expect(page.getByRole('tab', { name: '按来源文档' })).toBeVisible()
  await expect(page.getByRole('tab', { name: '按关系类型' })).toBeVisible()
  await expect(page.getByRole('tab', { name: '全部' })).toBeVisible()

  // 6) 切到列表视图：三元组表出现（列表是另一条渲染分支）
  await page.locator('.graph-toolbar .ant-segmented-item', { hasText: '列表' }).click()
  await expect(page.locator('.gx-list .ant-table')).toBeVisible()
  await expect(page.locator('.gx-list').getByText('冒烟实体').first()).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
