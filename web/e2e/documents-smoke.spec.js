import { test, expect } from '@playwright/test'

// 文档页整页冒烟：只验「页面能开 + 列表渲染 + 知识块弹层能开」。
// 这一页在 2026-12 做过一次大拆分（页面 → 列表组件 / 知识块弹层 / 四个域模块），
// 拆分最典型的坏法是装配层错位：子组件静默消失、v-model 不通、点开弹层白屏。
// 后端全部假掉，不依赖 8090/线上。
//
// 说明：列表与知识块的数据结构按后端契约字段名写（fileName/status/chunkCount/titlePath…）。

const KB_ID = 'kb-smoke'
const DOC_ID = 'doc-1'
const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const DOC = {
  id: DOC_ID,
  fileName: '冒烟手册.pdf',
  fileType: 'pdf',
  status: 0,
  chunkCount: 2,
  fileSize: 2048,
  createdBy: 'u-smoke',
  updateTime: '2026-12-07 10:00:00'
}
const KB = { id: KB_ID, name: '冒烟知识库', builtin: 0, createdBy: 'u-smoke', docCount: 1 }
const CHUNKS = [
  { id: 'k1', chunkIndex: 1, title: '第一章 概述', content: '这是冒烟知识块内容。', titlePath: '概述', qaCount: 0, status: 0, vectorId: 'v1' },
  { id: 'k2', chunkIndex: 2, title: '第二章 细节', content: '这是第二段内容。', titlePath: '细节', qaCount: 0, status: 0, vectorId: 'v2' }
]

const ROUTES = [
  { match: (m, p) => p === '/kb/list', reply: () => json([KB]) },
  { match: (m, p) => p === '/document/list', reply: () => json([DOC]) },
  { match: (m, p) => p === '/document/stats', reply: () => json({ [DOC_ID]: 3 }) },
  { match: (m, p) => p.startsWith('/document/queue/stats'), reply: () => json({ queued: 0, running: 0, dead: 0 }) },
  { match: (m, p) => p.startsWith('/document/recycle'), reply: () => json([]) },
  { match: (m, p) => p.startsWith('/knowledge/list'), reply: () => json(CHUNKS) },
  { match: (m, p) => /^\/knowledge\/k\d+$/.test(p), reply: () => json({ ...CHUNKS[0], images: [] }) },
  { match: (m, p) => p === '/auth/me', reply: () => json({ user: 'u-smoke', username: 'smoke', role: 'user', admin: false, menus: [] }) },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {}, upload: { maxFileSize: 209715200, maxFileSizeLabel: '200MB', allowedExts: ['pdf', 'docx'] } }) },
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

test('文档页能开：列表渲染 + 展开详情 + 知识块弹层', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))

  const listed = page.waitForResponse(r => r.url().includes('/document/list'))
  await page.goto(`/knowledge/${KB_ID}/docs`)
  await listed

  // 1) 页面骨架与列表：拆分后子组件若装配错位，这里会整块消失
  await expect(page.locator('.app-page-head')).toBeVisible()
  await expect(page.getByText('冒烟手册.pdf')).toBeVisible()
  await expect(page.getByText('2 个文档').or(page.getByText('1 个文档'))).toBeVisible()

  // 2) 行内展开详情（DocumentList 的展开区 + 归属下拉）
  await page.locator('.doc-toggle').first().click()
  await expect(page.locator('.doc-expand')).toBeVisible()
  await expect(page.getByText('暂无描述')).toBeVisible()

  // 3) 知识块弹层（KbPreviewModal）：v-model:open 与按文档加载都要通
  await page.getByRole('button', { name: '知识块', exact: true }).first().click()
  await expect(page.getByText('知识块预览 · 冒烟手册.pdf')).toBeVisible()
  await expect(page.getByText('第一章 概述')).toBeVisible()
  await expect(page.getByText('共 2 块')).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
