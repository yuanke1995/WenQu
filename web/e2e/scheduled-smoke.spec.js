import { test, expect } from '@playwright/test'

// 定时任务页整页冒烟：只验「页面能开 + 卡片渲染 + 新建弹窗 + 执行历史抽屉」。
// 这一页在 2026-12 做过一次大拆分（1614 → 装配层 + 三个子视图 + 四个域模块），
// 拆分最典型的坏法是装配层错位：子组件静默消失、provide/inject 键名对不上、点开弹窗白屏。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const JOB = {
  id: 'j1',
  name: '冒烟早报',
  prompt: '汇总最近新增文档',
  cron: '0 9 * * 1-5',
  timezone: 'Asia/Shanghai',
  enabled: true,
  running: false,
  deepThink: false,
  modelRef: '',
  notifyOn: 'all',
  maxRetries: 0,
  retryIntervalSec: 60,
  nextRunAt: '2026-12-09T01:00:00Z',
  createTime: '2026-12-01 10:00:00',
  agentName: '',
  projectName: '',
  health: { runs7d: 3, failed7d: 0, successRate7d: 100, consecutiveFailures: 0, recentRuns: ['succeeded', 'succeeded', 'succeeded'] },
  lastRun: { status: 'succeeded', startedAt: '2026-12-08 09:00:00', durationMs: 4200 }
}
const RUN = {
  id: 'r1', status: 'succeeded', trigger: 'schedule', attempt: 1,
  startedAt: '2026-12-08 09:00:00', finishedAt: '2026-12-08 09:00:05',
  durationMs: 4200, answer: '本轮汇总：新增 2 篇文档。', sessionId: 's1'
}

const ROUTES = [
  { match: (m, p) => p === '/scheduled/list', reply: () => json([JOB]) },
  { match: (m, p) => p === '/scheduled/overview', reply: () => json({ total: 1, enabled: 1, running: 0, todayRuns: 1, todayDue: 0, runs7d: 3, successRate7d: 100 }) },
  { match: (m, p) => /^\/scheduled\/[^/]+\/runs$/.test(p), reply: () => json([RUN]) },
  { match: (m, p) => p === '/scheduled/preview', reply: () => json(['2026-12-09T01:00:00Z', '2026-12-10T01:00:00Z']) },
  { match: (m, p) => p === '/agent/available', reply: () => json([{ id: 'a1', name: '冒烟助手' }]) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
      menus: [{
        path: '/agents', renderAs: 'sidebar',
        children: [{ id: 1, name: '定时任务', path: '/agents?tab=scheduled', renderAs: 'tab' }]
      }]
    })
  },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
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

test('定时任务页能开：卡片渲染 + 新建弹窗 + 执行历史抽屉', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const listed = page.waitForResponse(r => r.url().endsWith('/scheduled/list'))
  await page.goto('/agents?tab=scheduled')
  await listed

  // 1) 列表骨架与卡片：拆分后子组件若装配错位，这里会整块消失
  await expect(page.locator('.sched-page')).toBeVisible()
  await expect(page.locator('.tc-name').filter({ hasText: '冒烟早报' })).toBeVisible()
  await expect(page.locator('.filter-row')).toBeVisible()
  // 周期被人话化（cron 解析模块）
  await expect(page.getByText('工作日 09:00').first()).toBeVisible()

  // 2) 新建弹窗：模板行 + 表单（双向绑定的 form 走 provide/inject）
  await page.getByRole('button', { name: /新建任务/ }).click()
  await expect(page.getByText('知识库早报')).toBeVisible()
  await expect(page.getByText('执行周期')).toBeVisible()
  await page.getByRole('button', { name: '取消' }).click()

  // 3) 执行历史抽屉：点卡片打开，记录按天分组
  await page.locator('.sched-card').first().click()
  await expect(page.getByRole('button', { name: '执行记录' })).toBeVisible()
  await expect(page.getByText('本轮汇总：新增 2 篇文档。')).toBeVisible()
  await expect(page.getByText('近 7 天运行').first()).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
