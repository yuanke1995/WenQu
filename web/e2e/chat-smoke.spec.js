import { test, expect } from '@playwright/test'

// 整页冒烟：真实浏览器 + 真实前端包，只有后端是假的（page.route 拦截 /proxy/api/ai/**）。
// 覆盖三件过去只能靠人眼的事：
//   1. 页面能开：拆分后 setup 抛错/TDZ/子组件静默消失；
//   2. 问答能跑：SSE 回调表装配正确（token 上屏、done 收尾）；
//   3. 刷新后还在：历史接口回放同一条回答。
// 后端契约（帧名/字段）以 src/chat/eventContract.generated.js 与 api.js 为准。

const SID = 'smoke-session'
const ANSWER = '这是冒烟回答。'
const MODEL_REF = 'mock/m1'

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data }),
})
const sse = frames => ({ status: 200, contentType: 'text/event-stream', body: frames.map(f => `data:${JSON.stringify(f)}\n\n`).join('') })

const SSE_FRAMES = [
  { type: 'turn_start', content: { wallMs: 0, prepMs: 1 } },
  { type: 'token', content: '这是冒烟' },
  { type: 'token', content: '回答。' },
  {
    type: 'done',
    content: JSON.stringify({
      finalContent: ANSWER,
      messageId: 'm-ai',
      turnId: 't-1',
      model: MODEL_REF,
      sources: [],
      related: [],
      turnWallMs: 1200,
    }),
  },
]

// 自然语言触发团队：服务端开轮前门发 team_state 帧（静默开启，不展示输入框 chip）
const TEAM_INTENT_FRAMES = [
  { type: 'turn_start', content: { wallMs: 0, prepMs: 1 } },
  { type: 'team_state', content: '{"enabled":true}' },
  { type: 'token', content: ANSWER },
  {
    type: 'done',
    content: JSON.stringify({
      finalContent: ANSWER,
      messageId: 'm-ai',
      turnId: 't-1',
      model: MODEL_REF,
      sources: [],
      related: [],
      turnWallMs: 1200,
    }),
  },
]

const HISTORY_ROWS = [
  { role: 'user', content: '冒烟提问', messageId: 'm-user' },
  { role: 'ai', content: ANSWER, messageId: 'm-ai', turnId: 't-1', model: MODEL_REF },
]

const TEAM_MEMBERS = [
  { sessionId: 'smoke-member', memberName: 'researcher', name: 'researcher', agentName: '研究员', state: 'RUNNING', role: '资料调研' },
]
const TEAM_TASKS = {
  nodes: [{ id: 't-1', subject: '资料调研', state: 'IN_PROGRESS', ownerName: 'researcher', description: '收集公开资料' }],
  edges: [],
}
const TEAM_PENDING = {
  items: [{ id: 'p-1', memberSessionId: 'smoke-member', memberName: '研究员', tool: 'bash', label: '等待确认', createdAt: Date.now() - 60_000 }],
}
const TEAM_FEED = {
  items: [{ kind: 'msg', from: '研究员', to: '主助手', text: '资料已整理好', at: new Date(Date.now() - 30_000).toISOString() }],
}
const TEAM_INBOX = {
  items: [{ id: 'i-1', memberSessionId: 'smoke-member', kind: 'MESSAGE', sender: 'lead', textPreview: '补充价格数据', status: 'QUEUED', createdAt: Date.now() - 30_000 }],
  queued: 1,
}

// 团队开关的假后端状态：/team 命令开启（展示 chip），聊天意图开启（静默，不展示 chip）
let teamOn = false
let teamChip = false
let chatFrames = SSE_FRAMES

// 假后端路由表：match(method, path) → fulfill 参数。用表而不是 if 链，既压住圈复杂度，
// 也让“这个冒烟依赖哪些端点”一眼可数。
const ROUTES = [
  // ---- 问答流：这是 smoke 的主角 ----
  {
    match: (m, p) => m === 'POST' && p === '/chat',
    reply: () => {
      if (chatFrames === TEAM_INTENT_FRAMES) { teamOn = true; teamChip = false }
      return sse(chatFrames)
    },
  },
  {
    match: (m, p) => p.startsWith('/chat/resume'),
    reply: () => sse([{ type: 'snapshot', content: JSON.stringify({ running: false }) }]),
  },
  { match: (m, p) => p.startsWith('/chat/run'), reply: () => json({ running: false }) },

  // ---- 首屏与身份 ----
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({ user: 'u-smoke', username: 'smoke', role: 'user', admin: false, menus: [] }),
  },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p.startsWith('/session/new'), reply: () => json({ sessionId: SID }) },
  { match: (m, p) => p === `/session/${SID}`, reply: () => json(HISTORY_ROWS) },
  { match: (m, p) => p.endsWith('/model'), reply: () => json({ model: '' }) },
  { match: (m, p) => p.endsWith('/todos'), reply: () => json({ todos: null }) },
  { match: (m, p) => p.endsWith('/workspace'), reply: () => json(null) },
  { match: (m, p) => p.endsWith('/procs'), reply: () => json([]) },

  // ---- 下拉候选与配置 ----
  { match: (m, p) => p === '/agent/available' || p === '/agent/consultable', reply: () => json([]) },
  { match: (m, p) => p.startsWith('/skill/available'), reply: () => json([]) },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: MODEL_REF, defaultModelIssue: '' }) },
  { match: (m, p) => p === '/user/think-levels', reply: () => json({ levels: {} }) },
  {
    match: (m, p) => p === '/provider/available',
    reply: () => json([{ name: 'Mock', icon: '', models: [{ ref: MODEL_REF, displayName: 'Mock 模型', type: 'chat' }] }]),
  },

  // ---- 斜杠命令：目录 + 执行（/team 不进入问答流）；团队开启后流尾出 chip ----
  {
    match: (m, p) => m === 'GET' && p === '/slash-commands',
    reply: () => json([{
      name: 'team', aliases: ['团队'], title: '智能体团队', description: '开启当前会话的智能体团队（/team off 关闭）',
      argsHint: '[off]', executor: 'server', requiresSession: true, mutates: true, icon: 'team',
    }]),
  },
  {
    match: (m, p) => m === 'POST' && p === '/slash-commands/execute',
    reply: () => { teamOn = true; teamChip = true; return json({ kind: 'success', text: '已开启智能体团队', effects: { team: true } }) },
  },
  { match: (m, p) => m === 'GET' && /^\/team\/[^/]+\/enabled$/.test(p), reply: () => json({ enabled: teamOn, chip: teamChip }) },
  {
    match: (m, p) => m === 'POST' && /^\/team\/[^/]+\/enabled$/.test(p),
    reply: () => { teamOn = false; teamChip = false; return json({ enabled: false }) },
  },
  { match: (m, p) => m === 'GET' && /^\/team\/[^/]+\/members$/.test(p), reply: () => json(TEAM_MEMBERS) },
  { match: (m, p) => m === 'GET' && /^\/team\/[^/]+\/tasks$/.test(p), reply: () => json(TEAM_TASKS) },
  { match: (m, p) => m === 'GET' && /^\/team\/[^/]+\/pending$/.test(p), reply: () => json(TEAM_PENDING) },
  { match: (m, p) => m === 'GET' && /^\/team\/[^/]+\/feed$/.test(p), reply: () => json(TEAM_FEED) },
  { match: (m, p) => m === 'GET' && /^\/team\/[^/]+\/inbox$/.test(p), reply: () => json(TEAM_INBOX) },
]

const apiReply = (method, path) => {
  const hit = ROUTES.find(r => r.match(method, path))
  // 其余（通知、待办角标、沙盒目录等）一律给成功空载荷：冒烟不关心它们的内容
  return hit ? hit.reply() : json(null)
}

test.beforeEach(async ({ page }) => {
  teamOn = false
  teamChip = false
  chatFrames = SSE_FRAMES
  // 登录态：路由守卫与 api.js 都只认 localStorage 里的令牌
  await page.addInitScript(() => localStorage.setItem('ai_token', 'smoke-token'))

  await page.route('**/proxy/api/ai/**', route => {
    const req = route.request()
    const path = new URL(req.url()).pathname.replace('/proxy/api/ai', '')
    return route.fulfill(apiReply(req.method(), path))
  })
})

test('发问 → 流式回答 → done；刷新后历史仍在', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const prefLoaded = page.waitForResponse(r => r.url().endsWith('/user/preference'))
  await page.goto('/chat')
  await prefLoaded
  // 个人默认模型是“发得出去”的前提（异步回填），等它落地再输入
  await expect(page.locator('.composer-edit')).toBeVisible()

  const editor = page.locator('.composer-edit')
  await editor.fill('冒烟提问')
  await editor.press('Enter')

  // token 上屏 + done 收尾后正文定格（气泡里能按整句找到）
  await expect(page.getByText(ANSWER, { exact: false }).first()).toBeVisible()
  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])

  // 刷新：同一条历史回放（ask 卡片/计划卡的恢复路径不参与，这里只验正文）
  await page.reload()
  await expect(page.getByText(ANSWER, { exact: false }).first()).toBeVisible()
  expect(pageErrors, `刷新后页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})

test('斜杠命令：/plan 打开计划模式 chip；带任务直接以 planMode=true 发送', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))
  const chatBodies = []
  page.on('request', req => {
    if (req.method() === 'POST' && req.url().endsWith('/proxy/api/ai/chat')) chatBodies.push(req.postDataJSON())
  })

  const prefLoaded = page.waitForResponse(r => r.url().endsWith('/user/preference'))
  await page.goto('/chat')
  await prefLoaded
  const editor = page.locator('.composer-edit')
  await expect(editor).toBeVisible()

  await editor.fill('/plan')
  await editor.press('Enter')
  const chip = editor.locator('.cchip-plan')
  await expect(chip).toBeVisible()
  await expect(chip).toContainText('计划')
  await expect(editor).not.toContainText('/plan')
  expect(chatBodies).toEqual([])

  await chip.locator('.cchip-del').click()
  await expect(chip).toHaveCount(0)

  await editor.fill('/plan 出个方案')
  await editor.press('Enter')
  await expect.poll(() => chatBodies.length).toBe(1)
  expect(chatBodies[0]).toMatchObject({ question: '出个方案', planMode: true })
  await expect(page.getByText(ANSWER, { exact: false }).first()).toBeVisible()

  // 已退役的 /deep 不再拦截，按普通问题发送
  await editor.fill('/deep 做个调研')
  await editor.press('Enter')
  await expect.poll(() => chatBodies.length).toBe(2)
  expect(chatBodies[1]).toMatchObject({ question: '/deep 做个调研' })
  expect(chatBodies[1].planMode).toBeUndefined()
  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})

test('斜杠命令：/team 走命令接口，不进入问答流，聊天窗出现团队 chip', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))
  const chatPosts = []
  page.on('request', req => {
    if (req.method() === 'POST' && req.url().endsWith('/proxy/api/ai/chat')) chatPosts.push(req.url())
  })

  const prefLoaded = page.waitForResponse(r => r.url().endsWith('/user/preference'))
  await page.goto('/chat')
  await prefLoaded
  const editor = page.locator('.composer-edit')
  await expect(editor).toBeVisible()

  await editor.fill('/team')
  const execReq = page.waitForRequest(r =>
    r.method() === 'POST' && r.url().endsWith('/slash-commands/execute'))
  await editor.press('Enter')
  const req = await execReq
  expect(req.postDataJSON()).toMatchObject({ line: '/team' })

  await expect(page.locator('.composer-edit .cchip-team')).toBeVisible()
  const chip = page.locator('.composer-edit .cchip-team')
  await expect(chip).toBeVisible()
  await expect(chip).toContainText('智能体团队')
  await expect(editor).not.toContainText('/team')
  expect(chatPosts).toEqual([])

  // 删除 chip（×）即关闭团队：走同一个团队开关接口，chip 随之消失
  const offReq = page.waitForRequest(r =>
    r.method() === 'POST' && /\/team\/[^/]+\/enabled\?enabled=false$/.test(r.url()))
  await chip.locator('.cchip-del').click()
  await offReq
  await expect(chip).toHaveCount(0)
  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})

test('聊天意图触发团队：输入框不出现团队 chip', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))
  chatFrames = TEAM_INTENT_FRAMES

  const prefLoaded = page.waitForResponse(r => r.url().endsWith('/user/preference'))
  await page.goto('/chat')
  await prefLoaded
  const editor = page.locator('.composer-edit')
  await expect(editor).toBeVisible()

  const teamReload = page.waitForResponse(r => /\/team\/[^/]+\/enabled$/.test(r.url()))
  await editor.fill('用团队模式解决这个问题')
  await editor.press('Enter')
  await teamReload
  await expect(page.getByText(ANSWER, { exact: false }).first()).toBeVisible()
  await expect(editor.locator('.cchip-team')).toHaveCount(0)
  expect(teamOn).toBe(true)
  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})

// 暗色回归：团队面板此前大量沿用浅色写死色（白底页签/浅紫按钮/浅色状态标签），
// 切到暗色后整块发白。这里检查团队条、面板、成员抽屉、任务图都取暗色语义 token。
test('暗色模式：智能体团队 UI 不沿用浅色写死底', async ({ page }) => {
  teamOn = true
  teamChip = true
  await page.addInitScript(() => localStorage.setItem('app_theme', 'dark'))

  const prefLoaded = page.waitForResponse(r => r.url().endsWith('/user/preference'))
  await page.goto('/chat')
  await prefLoaded
  await expect(page.locator('.team-strip')).toBeVisible()

  const rgb = s => (s.match(/[\d.]+/g) || []).map(Number)
  const luma = s => { const [r, g, b] = rgb(s); return 0.2126 * r + 0.7152 * g + 0.0722 * b }
  const brightBackgrounds = selector => page.evaluate(sel => [...document.querySelectorAll(sel)]
    .filter(el => {
      const c = getComputedStyle(el).backgroundColor
      const m = c.match(/[\d.]+/g)
      if (!m) return false
      const [r, g, b, a = 1] = m.map(Number)
      return a > 0.5 && (0.2126 * r + 0.7152 * g + 0.0722 * b) > 180
    }).map(el => String(el.className || el.tagName)), selector)

  expect(luma(await page.locator('.ts-t').evaluate(el => getComputedStyle(el).color))).toBeGreaterThan(140)
  await page.locator('.ts-open').click()
  await expect(page.locator('.team-panel')).toBeVisible()
  await expect(page.locator('.itab.on')).toBeVisible()
  expect(luma(await page.locator('.itab.on').evaluate(el => getComputedStyle(el).backgroundColor))).toBeLessThan(90)
  expect(luma(await page.locator('.mission-title').evaluate(el => getComputedStyle(el).color))).toBeGreaterThan(140)
  expect(await brightBackgrounds('.right-panel *')).toEqual([])

  await page.locator('.itab', { hasText: '成员' }).click()
  await page.locator('.mem-row.nested .mem-main').first().click()
  await expect(page.locator('.member-drawer')).toBeVisible()
  expect(await brightBackgrounds('.member-drawer *')).toEqual([])
  await page.locator('.md-x').click()

  await page.locator('.itab', { hasText: '总览' }).click()
  await page.locator('.sec-link', { hasText: '展开画布' }).click()
  await expect(page.locator('.dag-board')).toBeVisible()
  expect(await brightBackgrounds('.ant-modal *')).toEqual([])
})

test('右栏页签：触屏长按拖动排序，松手后顺序落盘', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))
  await page.addInitScript(() => {
    localStorage.setItem('app_panel', '1')
    localStorage.setItem('app_rail_tabs', JSON.stringify({ keys: ['process', 'files', 'sources'], active: 0 }))
  })

  const prefLoaded = page.waitForResponse(r => r.url().endsWith('/user/preference'))
  await page.goto('/chat')
  await prefLoaded
  const wraps = page.locator('.rp-tab-wrap')
  await expect(wraps).toHaveCount(3)

  const first = await wraps.nth(0).boundingBox()
  const target = await wraps.nth(2).boundingBox()
  expect(first).not.toBeNull()
  expect(target).not.toBeNull()
  const end = { x: target.x + target.width + 8, y: target.y + target.height / 2 }

  // 用 PointerEvent 复现触屏手势：按住 450ms 进入拖动，再移到目标页签右半边松手
  await wraps.nth(0).evaluate(el => {
    const r = el.getBoundingClientRect()
    el.dispatchEvent(new PointerEvent('pointerdown', {
      bubbles: true, cancelable: true, pointerId: 41, pointerType: 'touch', isPrimary: true,
      button: 0, buttons: 1, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2
    }))
  })
  await page.waitForTimeout(520)
  await page.evaluate(point => {
    window.dispatchEvent(new PointerEvent('pointermove', {
      bubbles: true, cancelable: true, pointerId: 41, pointerType: 'touch', isPrimary: true,
      button: 0, buttons: 1, clientX: point.x, clientY: point.y
    }))
  }, end)
  await page.evaluate(point => {
    window.dispatchEvent(new PointerEvent('pointerup', {
      bubbles: true, cancelable: true, pointerId: 41, pointerType: 'touch', isPrimary: true,
      button: 0, buttons: 0, clientX: point.x, clientY: point.y
    }))
  }, end)

  await expect.poll(() => page.evaluate(() => JSON.parse(localStorage.getItem('app_rail_tabs') || '{}').keys))
    .toEqual(['files', 'sources', 'process'])
  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
