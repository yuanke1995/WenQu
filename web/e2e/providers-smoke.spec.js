import { test, expect } from '@playwright/test'

// 模型供应商页整页冒烟：只验「页面能开 + 卡片渲染 + 三个弹窗能开」。
// 这一页在 2026-12 做过一次大拆分（2582 → 439 行：六个子组件 + 七个域模块），
// 拆分最典型的坏法是装配层错位：子组件静默消失、provide/inject 键名对不上、点开弹窗白屏。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const PROVIDER = {
  id: 'p1',
  name: '冒烟网关',
  icon: 'deepseek',
  baseUrl: 'https://api.example.com',
  enabled: true,
  manageable: true,
  modelCount: 2,
  typeCounts: { chat: 2 },
  modelBriefs: [
    { modelId: 'smoke-chat', displayName: '冒烟模型', modelType: 'chat', inputPrice: 1, outputPrice: 2, contextWindow: 1000000 },
    { modelId: 'smoke-embed', displayName: '', modelType: 'embedding' }
  ],
  verifyStatus: 'ok',
  lastVerifyMs: 120,
  lastVerifiedAt: '2026-12-07T10:00:00Z',
  usage7d: { calls: 3, cost: 0.42 },
  remark: ''
}
const MODELS = [
  {
    id: 'm1', modelId: 'smoke-chat', displayName: '冒烟模型', modelType: 'chat', thinkingRaw: 'auto', thinking: 'none',
    visionCapable: null, visionResolved: false, toolCapable: null, toolCapableResolved: true,
    reasoningLevels: [], contextWindow: 1000000, maxOutput: 8192, inputPrice: 1, outputPrice: 2, enabled: true
  }
]

const ROUTES = [
  { match: (m, p) => p === '/provider', reply: () => json([PROVIDER]) },
  { match: (m, p) => /^\/provider\/[^/]+\/references$/.test(p), reply: () => json({ items: [], total: 0, editableCount: 0 }) },
  { match: (m, p) => p === '/provider/matrix', reply: () => json([]) },
  { match: (m, p) => p === '/provider/verify-stale', reply: () => json([]) },
  { match: (m, p) => /^\/provider\/[^/]+\/models$/.test(p), reply: () => json(MODELS) },
  { match: (m, p) => p === '/provider/reasoning-dialects', reply: () => json([{ value: 'OPENAI_EFFORT', label: 'OpenAI effort', effort: { low: 'low' } }]) },
  {
    match: (m, p) => p === '/auth/me',
    // Tab 清单由菜单树驱动（renderAs=tab + parent=/agents）：不给这条，页面会渲染成「没有可用功能 Tab」
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
      menus: [{
        path: '/agents', renderAs: 'sidebar',
        children: [{ id: 1, name: '模型供应商', path: '/agents?tab=providers', renderAs: 'tab' }]
      }]
    })
  },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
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

test('供应商页能开：卡片渲染 + 新建弹窗 + 管理模型弹窗 + 模型配置弹窗', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const listed = page.waitForResponse(r => r.url().endsWith('/provider'))
  await page.goto('/agents?tab=providers')
  await listed

  // 1) 页面骨架与卡片：拆分后子组件若装配错位，这里会整块消失
  await expect(page.locator('.pv-page-head')).toBeVisible()
  await expect(page.getByText('冒烟网关')).toBeVisible()
  await expect(page.getByText('冒烟模型')).toBeVisible()

  // 1b) 样式确实落到子组件：scoped CSS 不穿透子组件内部，样式块漏了这里必红
  //     （2026-12 拆分回归：卡片墙退化成整宽单列、状态圆点消失）
  await expect(page.locator('.pv-grid').first()).toHaveCSS('display', 'grid')
  await expect(page.locator('.pv-card').first()).toHaveCSS('display', 'flex')
  await expect(page.locator('.pv-dot').first()).toHaveCSS('width', '7px')

  // 2) 新建供应商弹窗（provide/inject 的表单状态：品牌区在新建态才出现）
  await page.getByRole('button', { name: '新建供应商' }).click()
  await expect(page.getByText('常用品牌')).toBeVisible()
  await expect(page.getByText('从品牌开始新建').or(page.locator('.pv-brand-chip').first())).toBeVisible()
  await page.getByRole('button', { name: '取消' }).click()

  // 3) 管理模型弹窗：按供应商拉一次模型清单
  await page.getByRole('button', { name: /管理模型/ }).first().click()
  await expect(page.getByText('管理模型 — 冒烟网关')).toBeVisible()
  await expect(page.getByText('smoke-chat')).toBeVisible()

  // 4) 模型配置弹窗：编辑行带出已登记值（dialect 目录与能力门控都要通）
  await page.getByRole('button', { name: '编辑', exact: true }).first().click()
  await expect(page.getByText('编辑模型配置')).toBeVisible()
  // 能力摘要默认可见；高级区默认折叠，点开才露出方言/档位等异常覆盖项
  await expect(page.locator('.pm-ability').first()).toBeVisible()
  await expect(page.getByText('参数方言')).toBeHidden()
  await page.getByText('高级配置（默认自动，异常时再改）').click()
  await expect(page.getByText('参数方言')).toBeVisible()

  // 5) 「确定」写回待保存列表：编辑域与登记域必须共享同一份列表。
  //    2026-12-08 回归：页面用「占位 ref 再回填另一个 ref」交接，ref 套 ref 后
  //    models.find 不是函数——弹窗开着、只点确定才炸，前面几步都拦不住。
  await page.locator('.ant-modal').last().getByRole('button', { name: '确定' }).click()
  await expect(page.getByText('编辑模型配置')).toBeHidden()
  await expect(page.getByText('smoke-chat')).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
