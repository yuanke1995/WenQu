import { test, expect } from '@playwright/test'

// 移动壳整页冒烟：只验「页面能开 + 顶栏/输入区渲染 + 发问能跑完 + 会话 sheet 能开」。
// 这一页在 2026-12 做过一次大拆分（1191 → 装配层 + 输入区/覆盖层两个子视图 +
// 目标计划/灯箱两个域模块 + CSS 抽出），拆分最典型的坏法是装配层错位：
// 子组件静默消失、provide/inject 键名对不上、点开 sheet 白屏。
// 后端全部假掉，不依赖 8090/线上。
//
// 说明：移动壳只在 preferMobileShell() 为真时可达（触屏且宽 ≤1024），
// 所以这里用手机视口 + 触屏标记进 /m/chat。

const SID = 'smoke-session'
const ANSWER = '这是移动壳冒烟回答。'
const MODEL_REF = 'mock/m1'

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})
const sse = frames => ({
  status: 200,
  contentType: 'text/event-stream',
  body: frames.map(f => `data:${JSON.stringify(f)}\n\n`).join('')
})

const SSE_FRAMES = [
  { type: 'turn_start', content: { wallMs: 0, prepMs: 1 } },
  { type: 'token', content: '这是移动壳' },
  { type: 'token', content: '冒烟回答。' },
  {
    type: 'done',
    content: JSON.stringify({
      finalContent: ANSWER,
      messageId: 'm-ai',
      turnId: 't-1',
      model: MODEL_REF,
      sources: [],
      related: [],
      turnWallMs: 900
    })
  }
]

let teamOn = false

const ROUTES = [
  { match: (m, p) => m === 'POST' && p === '/chat', reply: () => sse(SSE_FRAMES) },
  { match: (m, p) => p.startsWith('/chat/resume'), reply: () => sse([{ type: 'snapshot', content: JSON.stringify({ running: false }) }]) },
  { match: (m, p) => p.startsWith('/chat/run'), reply: () => json({ running: false }) },
  { match: (m, p) => p === '/auth/me', reply: () => json({ user: 'u-smoke', username: 'smoke', role: 'user', admin: false, menus: [] }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [{ id: SID, title: '冒烟会话', messageCount: 1 }], nextCursor: '', hasMore: false, total: 1 }) },
  { match: (m, p) => p.startsWith('/session/new'), reply: () => json({ sessionId: SID }) },
  { match: (m, p) => p === `/session/${SID}`, reply: () => json([]) },
  { match: (m, p) => p.endsWith('/model'), reply: () => json({ model: '' }) },
  { match: (m, p) => p.endsWith('/todos'), reply: () => json({ todos: null }) },
  { match: (m, p) => p.endsWith('/workspace'), reply: () => json(null) },
  { match: (m, p) => p.endsWith('/procs'), reply: () => json([]) },
  { match: (m, p) => p === '/agent/available' || p === '/agent/consultable', reply: () => json([]) },
  { match: (m, p) => p.startsWith('/skill/available'), reply: () => json([]) },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: MODEL_REF, defaultModelIssue: '' }) },
  { match: (m, p) => p === '/user/think-levels', reply: () => json({ levels: {} }) },
  {
    match: (m, p) => p === '/provider/available',
    reply: () => json([{ name: 'Mock', icon: '', models: [{ ref: MODEL_REF, displayName: 'Mock 模型', type: 'chat' }] }])
  },
  { match: (m, p) => p === '/notification/list', reply: () => json({ items: [], unread: 0 }) },
  {
    match: (m, p) => m === 'GET' && p === '/slash-commands',
    reply: () => json([{
      name: 'team', aliases: ['团队'], title: '智能体团队', description: '开启当前会话的智能体团队（/team off 关闭）',
      argsHint: '[off]', executor: 'server', requiresSession: true, mutates: true, icon: 'team'
    }])
  },
  {
    match: (m, p) => m === 'POST' && p === '/slash-commands/execute',
    reply: () => { teamOn = true; return json({ kind: 'success', text: '已开启智能体团队', effects: { team: true } }) }
  },
  { match: (m, p) => m === 'GET' && /^\/team\/[^/]+\/enabled$/.test(p), reply: () => json({ enabled: teamOn, chip: teamOn }) },
  {
    match: (m, p) => m === 'POST' && /^\/team\/[^/]+\/enabled$/.test(p),
    reply: () => { teamOn = false; return json({ enabled: false }) }
  },
  { match: (m, p) => m === 'GET' && /^\/team\/[^/]+\/tasks$/.test(p), reply: () => json({ nodes: [], edges: [] }) },
  { match: (m, p) => m === 'GET' && /^\/team\/[^/]+\/(members|pending|feed)$/.test(p), reply: () => json([]) }
]

const apiReply = (method, path) => {
  const hit = ROUTES.find(r => r.match(method, path))
  return hit ? hit.reply() : json(null)
}

test.use({ viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true })

test.beforeEach(async ({ page }) => {
  teamOn = false
  await page.addInitScript(() => localStorage.setItem('ai_token', 'smoke-token'))
  await page.route('**/proxy/api/ai/**', route => {
    const req = route.request()
    const path = new URL(req.url()).pathname.replace('/proxy/api/ai', '')
    return route.fulfill(apiReply(req.method(), path))
  })
})

test('移动壳能开：顶栏 + 输入区 + 发问跑完 + 会话 sheet', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const prefLoaded = page.waitForResponse(r => r.url().endsWith('/user/preference'))
  await page.goto('/m/chat')
  await prefLoaded

  // 1) 顶栏：会话/标题/查找/新建/通知五个入口（子组件若装配错位这里整块消失）
  await expect(page.locator('.m-bar')).toBeVisible()
  await expect(page.locator('.m-bar-title')).toBeVisible()
  await expect(page.locator('.m-bar-btn')).toHaveCount(4)

  // 2) 输入区：输入框 + 模型按钮 + 「+」+ 发送键
  await expect(page.locator('.m-composer')).toBeVisible()
  await expect(page.locator('.m-ta')).toBeVisible()
  await expect(page.locator('.m-tool-model')).toBeVisible()

  // 3) 发问 → 流式回答 → done（输入区与引擎的接线）
  await page.locator('.m-ta').fill('冒烟提问')
  await page.locator('.m-send').click()
  await expect(page.getByText(ANSWER, { exact: false }).first()).toBeVisible()

  // 4) 会话 sheet：顶栏第一个按钮（sheet 本体由 MobileOverlays 渲染，装配错位就点不开）
  await page.locator('.m-bar-btn').first().click()
  await expect(page.getByRole('dialog', { name: '会话' })).toBeVisible()
  await expect(page.getByRole('searchbox')).toBeVisible()
  await page.keyboard.press('Escape')

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})

test('移动壳斜杠命令：/team 走命令接口，不进入问答流，聊天窗出现团队 chip', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))
  const chatPosts = []
  page.on('request', req => {
    if (req.method() === 'POST' && req.url().endsWith('/proxy/api/ai/chat')) chatPosts.push(req.url())
  })

  const prefLoaded = page.waitForResponse(r => r.url().endsWith('/user/preference'))
  await page.goto('/m/chat')
  await prefLoaded
  const ta = page.locator('.m-ta')
  await expect(ta).toBeVisible()

  await ta.fill('/team')
  const execReq = page.waitForRequest(r =>
    r.method() === 'POST' && r.url().endsWith('/slash-commands/execute'))
  await page.locator('.m-send').click()
  const req = await execReq
  expect(req.postDataJSON()).toMatchObject({ line: '/team' })

  const chip = page.locator('.m-chip-team')
  await expect(chip).toBeVisible()
  await expect(ta).toHaveValue('')
  expect(chatPosts).toEqual([])

  const offReq = page.waitForRequest(r =>
    r.method() === 'POST' && /\/team\/[^/]+\/enabled\?enabled=false$/.test(r.url()))
  await chip.locator('.m-chip-del').click()
  await offReq
  await expect(chip).toHaveCount(0)
  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
