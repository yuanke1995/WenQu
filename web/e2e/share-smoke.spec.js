import { test, expect } from '@playwright/test'

// 分享页整页冒烟（游客链路，免登录）：只验「页头 + 空态 + 发问跑完 + 历史面板 + 输入区能力位」。
// 这一页在 2026-12 做过拆分（1122 行 → 装配层 + 取材域 + CSS），拆分最典型的坏法是：
// 输入区装配错位（发不出/停止键不出现）、历史面板打不开、能力位判错（该禁的入口还在）。
// 后端全部假掉，不依赖 8090/线上。

const TOKEN = 'smoke-share'
const ANSWER = '这是分享页冒烟回答。'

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
  { type: 'token', content: '这是分享页' },
  { type: 'token', content: '冒烟回答。' },
  { type: 'done', content: JSON.stringify({ finalContent: ANSWER, messageId: 'm-ai', turnId: 't-1', sources: [] }) }
]

const ROUTES = [
  // ---- 问答流：smoke 的主角 ----
  { match: (m, p) => m === 'POST' && p === `/share/${TOKEN}/chat`, reply: () => sse(SSE_FRAMES) },
  { match: (m, p) => p === `/share/${TOKEN}/chat/run`, reply: () => json({ running: false }) },
  {
    match: (m, p) => p === `/share/${TOKEN}/chat/resume`,
    reply: () => sse([{ type: 'snapshot', content: JSON.stringify({ running: false }) }])
  },
  { match: (m, p) => p === `/share/${TOKEN}/ask-user/pending`, reply: () => json({ items: [] }) },
  { match: (m, p) => p === `/share/${TOKEN}/deep/plan-approval/pending`, reply: () => json({ items: [] }) },

  // ---- 首屏：分享信息与历史 ----
  {
    match: (m, p) => p === `/share/${TOKEN}/info`,
    reply: () => json({
      name: '报表助手', description: '口径核对与报表答疑',
      guestImages: true, guestFiles: false,
      maxImages: 3, maxImageMb: 10, maxAttachments: 3, maxAttachmentMb: 20, maxQuestionChars: 8000
    })
  },
  {
    match: (m, p) => p.startsWith(`/share/${TOKEN}/history`),
    reply: () => json([{ role: 'user', content: '历史提问' }, { role: 'ai', content: '历史回答', messageId: 'm-old' }])
  },
  {
    match: (m, p) => p === `/share/${TOKEN}/sessions`,
    reply: () => json({ items: [{ id: 's-old', title: '上一段对话', updateTime: Date.now() - 3600e3, messageCount: 2 }] })
  }
]

const apiReply = (method, path) => {
  const hit = ROUTES.find(r => r.match(method, path))
  return hit ? hit.reply() : json(null)
}

test.beforeEach(async ({ page }) => {
  // 访客标识 + 会话指针：有指针才会走「刷新恢复」那条历史回显分支
  await page.addInitScript(() => {
    localStorage.setItem('share_visitor_id', 'v-smoke')
    localStorage.setItem('share_session_smoke-share', 's-cur')
  })
  await page.route('**/proxy/api/ai/**', route => {
    const req = route.request()
    const path = new URL(req.url()).pathname.replace('/proxy/api/ai', '')
    return route.fulfill(apiReply(req.method(), path))
  })
})

test('分享页能开：页头 + 历史回显 + 发问跑完 + 历史面板', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const loaded = page.waitForResponse(r => r.url().includes(`/share/${TOKEN}/info`))
  await page.goto(`/s/${TOKEN}`)
  await loaded

  // 1) 页头：智能体名 + 描述 + 品牌标（页头在装配层）
  await expect(page.locator('.sc-name')).toHaveText('报表助手')
  await expect(page.locator('.sc-desc')).toHaveText('口径核对与报表答疑')
  await expect(page.locator('.sc-brand')).toBeVisible()

  // 2) 历史回显：两行消息都在（mapHistory 口径）
  await expect(page.locator('.sc-list')).toContainText('历史提问')
  await expect(page.locator('.sc-list')).toContainText('历史回答')

  // 3) 发问 → 流式回答跑完（输入区装配 + SSE 回调表）
  const composer = page.locator('.ci-composer-wrap')
  await composer.click()
  await page.keyboard.type('分享页冒烟提问')
  await page.locator('.ci-send').click()
  await expect(page.locator('.sc-list')).toContainText(ANSWER)

  // 4) 历史面板能开（游客会话列表 + 清除入口）
  await page.locator('.sc-tool-hist').click()
  await expect(page.locator('.sc-hist')).toBeVisible()
  await expect(page.locator('.sc-hist-item')).toContainText('上一段对话')
  await expect(page.locator('.sc-hist-clear')).toBeVisible()

  // 5) 能力位：图片开了、附件没开 ⇒ + 入口与占位文案都在，但文件选择器只收图片。
  //    accept 由 cap.guestImages/guestFiles 直接推出，这条接线错了这里立刻红；
  //    只断言 .ci-box 可见（能力位判错它照样在）是守不住装配的。
  await page.keyboard.press('Escape')
  await expect(page.locator('.ci-box')).toBeVisible()
  await expect(page.locator('.ci-attach')).toBeVisible()
  await expect(page.locator('.composer-edit')).toHaveAttribute('data-ph', /输入你的问题/)
  await expect(page.locator('.ci-file')).toHaveAttribute('accept', 'image/*')

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
