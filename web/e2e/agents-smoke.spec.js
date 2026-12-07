import { test, expect } from '@playwright/test'

// 智能体页整页冒烟：只验「页面能开 + 卡片渲染 + 进配置 + 新建入口」。
// 这一页在 2026-12 做过一次大拆分（2825 → 装配层，五个子视图 + 五个域模块），
// 拆分最典型的坏法是装配层错位：子组件静默消失、provide/inject 键名对不上、点开配置白屏。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const AGENT = {
  id: 'a1',
  name: '冒烟助手',
  description: '冒烟测试用的智能体',
  systemPrompt: '你是冒烟助手。',
  isBuiltin: 0,
  isDefault: 1,
  isSubagent: 0,
  disabled: 0,
  manageable: true,
  published: 0,
  icon: '',
  knowledgeBaseIds: '',
  knowledgeDisabled: 0,
  goalEnabled: 1,
  updateTime: '2026-12-07 10:00:00',
  createTime: '2026-12-01 10:00:00'
}
const SUB = {
  ...AGENT,
  id: 'a2',
  name: '冒烟子助手',
  description: '子智能体',
  isDefault: 0,
  isSubagent: 1
}

const ROUTES = [
  { match: (m, p) => p === '/agent/list', reply: () => json([AGENT, SUB]) },
  { match: (m, p) => p === '/agent/sub', reply: () => json([{ id: 'a2', name: '冒烟子助手' }]) },
  { match: (m, p) => p === '/agent/config-defaults', reply: () => json({ 'tool.enabled': 'true', 'agent.maxToolSteps': '20' }) },
  { match: (m, p) => p === '/agent/tool-catalog', reply: () => json([{ name: 'kb_search', familyLabel: '检索', label: '知识库检索' }]) },
  {
    match: (m, p) => p === '/agent/permission-presets',
    reply: () => json([{ code: 'standard', label: '常规', summary: '常规权限', approvalDefault: '', platformDefault: true }])
  },
  { match: (m, p) => p === '/knowledge/list', reply: () => json([{ id: 'k1', name: '冒烟知识库', docCount: 2 }]) },
  { match: (m, p) => p === '/skill/available', reply: () => json([{ name: '冒烟技能', ref: '冒烟技能', source: 'builtin' }]) },
  { match: (m, p) => p === '/mcp/status', reply: () => json({ servers: [] }) },
  { match: (m, p) => p === '/agent/permission-presets', reply: () => json([]) },
  {
    match: (m, p) => p === '/auth/me',
    // Tab 清单由菜单树驱动（renderAs=tab + parent=/agents）：不给这条，页面会渲染成「没有可用功能 Tab」
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
      menus: [{
        path: '/agents', renderAs: 'sidebar',
        children: [{ id: 1, name: '智能体', path: '/agents?tab=agents', renderAs: 'tab' }]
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

test('智能体页能开：卡片渲染 + 进配置 + 回列表 + 新建入口', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const listed = page.waitForResponse(r => r.url().endsWith('/agent/list'))
  await page.goto('/agents?tab=agents')
  await listed

  // 1) 列表骨架与卡片：拆分后子组件若装配错位，这里会整块消失
  await expect(page.locator('.ap-filter')).toBeVisible()
  await expect(page.getByText('冒烟助手')).toBeVisible()
  await expect(page.getByText('冒烟子助手')).toBeVisible()
  // 分组头（主 / 子两组都在）
  await expect(page.locator('.ap-group-title').first()).toBeVisible()

  // 2) 进配置视图：表单对象走 provide/inject 双向绑定，标题应带出名称
  await page.locator('.ap-card').first().getByRole('button', { name: '配置' }).click()
  await expect(page.locator('.ap-edit-head')).toBeVisible()
  await expect(page.locator('.ap-title')).toHaveText('冒烟助手')
  // 能力行与生效摘要都在（两处都吃 agentDefaults + CAPS）
  await expect(page.getByText('运行方式')).toBeVisible()
  await expect(page.getByText('深度执行', { exact: false }).first()).toBeVisible()

  // 3) 返回列表
  await page.getByRole('button', { name: '取消' }).click()
  await expect(page.locator('.ap-filter')).toBeVisible()

  // 4) 新建入口弹窗：模板先行（空白 + 可复制的智能体）
  await page.getByRole('button', { name: '新建智能体' }).click()
  await expect(page.getByRole('button', { name: /空白创建/ })).toBeVisible()
  await expect(page.getByText('从一个现有智能体复制起步', { exact: false })).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
