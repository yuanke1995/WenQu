import { test, expect } from '@playwright/test'

// 工作流编辑器整页冒烟：只验「列表能开 + 新建进编辑器 + 工具栏/节点面板/画布渲染 + 抽屉能开」。
// 这一页在 2026-12 做过一次大拆分（1185 → 装配层 + 抽屉/弹窗两个子视图 +
// flowMeta/flowUtils/useFlowRun 三个域模块 + CSS 抽出），拆分最典型的坏法是装配层错位：
// 子视图静默消失、provide/inject 键名对不上、点节点打不开抽屉。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const WORKFLOW = {
  id: 'wf-smoke',
  name: '冒烟工作流',
  description: '',
  publishedVersion: null,
  dsl: JSON.stringify({
    version: 1,
    nodes: [
      { id: 'start_1', type: 'start', position: { x: 80, y: 160 }, config: { inputs: [{ key: 'question', required: true }] } },
      { id: 'llm_1', type: 'llm', position: { x: 340, y: 160 }, config: { modelRef: '', prompt: '回答：{{start_1.question}}' } },
      { id: 'end_1', type: 'end', position: { x: 600, y: 160 }, config: { outputs: { answer: '{{llm_1.answer}}' } } }
    ],
    edges: [
      { from: 'start_1', to: 'llm_1' },
      { from: 'llm_1', to: 'end_1' }
    ]
  })
}

const ROUTES = [
  { match: (m, p) => p === '/workflow/list', reply: () => json({ mine: [{ id: WORKFLOW.id, name: WORKFLOW.name, publishedVersion: null, nodeCount: 3, isMine: true, myPermission: 'MANAGE' }], shared: [] }) },
  { match: (m, p) => p === `/workflow/${WORKFLOW.id}`, reply: () => json(WORKFLOW) },
  { match: (m, p) => p === '/workflow/config-defaults', reply: () => json({}) },
  { match: (m, p) => p === '/workflow/runs' || p.startsWith('/workflow/runs'), reply: () => json([]) },
  { match: (m, p) => p === '/credential/list', reply: () => json([]) },
  { match: (m, p) => p === '/kb/list', reply: () => json([]) },
  { match: (m, p) => p === '/agent/available' || p === '/agent/consultable', reply: () => json([]) },
  { match: (m, p) => p.startsWith('/skill/available'), reply: () => json([]) },
  { match: (m, p) => p === '/mcp/status', reply: () => json([]) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
      menus: [{
        path: '/agents', renderAs: 'sidebar',
        children: [{ id: 1, name: '工作流', path: '/agents?tab=workflow', renderAs: 'tab' }]
      }]
    })
  },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) },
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

test('工作流编辑器能开：工具栏 + 节点面板 + 画布 + 属性抽屉', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const listed = page.waitForResponse(r => r.url().includes('/workflow/list'))
  await page.goto('/agents?tab=workflow')
  await listed

  // 1) 列表页能看到冒烟工作流（WorkflowPanel 装配正常）
  await expect(page.getByText('冒烟工作流').first()).toBeVisible()

  // 2) 进编辑器：工具栏 + 节点面板 + 画布（FlowEditor 装配层）
  await page.getByRole('button', { name: /编辑画布/ }).first().click()
  await expect(page.locator('.wf-editor')).toBeVisible()
  await expect(page.locator('.wf-toolbar')).toBeVisible()
  await expect(page.locator('.wf-palette')).toBeVisible()
  await expect(page.locator('.wf-palette-item').first()).toBeVisible()
  await expect(page.locator('.vue-flow')).toBeVisible()

  // 3) 点画布上的节点 → 属性抽屉打开（抽屉是独立子视图，键名对不上就白屏）
  const node = page.locator('.vue-flow__node').first()
  await node.click()
  await expect(page.locator('.ant-drawer')).toBeVisible()
  await expect(page.getByText('属性', { exact: true })).toBeVisible()

  // 4) 抽屉的遮罩会盖住工具栏：先 Esc 收起再点校验（否则点击永远等不到可点）
  await page.keyboard.press('Escape')
  await expect(page.locator('.ant-drawer-open')).toBeHidden()
  // 5) 工具栏动作能点：校验（后端假返回，只要不抛错）
  await page.getByRole('button', { name: '校验' }).click()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
