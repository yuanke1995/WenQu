import { test, expect } from '@playwright/test'

// 产物页整页冒烟：只验「页面能开 + 列表分组 + 网格切换 + 选择模式批量栏」。
// 这一页在 2026-12 做过一次大拆分（1323 → 装配层 + 三个子视图 + 三个域模块），
// 拆分最典型的坏法是装配层错位：子组件静默消失、provide/inject 键名对不上、切视图白屏。
// 后端全部假掉，不依赖 8090/线上。

const json = data => ({
  status: 200,
  contentType: 'application/json',
  body: JSON.stringify({ success: true, data })
})

const ROW = {
  id: 'f1',
  filename: '冒烟报告.md',
  displayName: '',
  originalFilename: '冒烟报告.md',
  ext: 'md',
  kind: 'doc',
  size: 2048,
  createTime: '2026-12-07 10:00:00',
  expireTime: '',
  url: '/artifacts/f1/冒烟报告.md',
  description: '冒烟用的产物',
  workspaceId: '',
  sessionId: '',
  sessionExists: false
}
const ROW2 = { ...ROW, id: 'f2', filename: '冒烟页面.html', originalFilename: '冒烟页面.html', ext: 'html', kind: 'page', url: '/artifacts/f2/冒烟页面.html' }
// 文件已被清理（服务端列表直接标 fileMissing）：缩略/预览一次都不该请求
const ROW_GONE = {
  ...ROW, id: 'f3', filename: '已清理页面.html', originalFilename: '已清理页面.html',
  ext: 'html', kind: 'page', preview: 'page', url: '/artifacts/f3/已清理页面.html', fileMissing: true
}

const ROUTES = [
  { match: (m, p) => p === '/artifact/list', reply: () => json([ROW, ROW2, ROW_GONE]) },
  { match: (m, p) => p === '/artifact/stats', reply: () => json({ count: 3, size: 6144 }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  {
    match: (m, p) => p === '/auth/me',
    reply: () => json({
      user: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
      menus: [{ path: '/artifacts', renderAs: 'sidebar', children: [] }]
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

test('产物页能开：列表分组 + 网格切换 + 选择模式批量栏', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))
  const assetReqs = []
  page.on('request', req => {
    if (req.url().includes('/artifacts/f3/')) assetReqs.push(req.url())
  })

  const listed = page.waitForResponse(r => r.url().includes('/artifact/list'))
  await page.goto('/artifacts')
  await listed

  // 1) 列表视图：分组标题与产物行（拆分子组件后若装配错位，这里会整块消失）
  await expect(page.locator('.art-page')).toBeVisible()
  await expect(page.locator('.art-row')).toHaveCount(3)
  await expect(page.locator('.art-name').filter({ hasText: '冒烟报告' })).toBeVisible()
  await expect(page.getByText('2.0 KB').first()).toBeVisible()
  // 已清理产物在列表里打标，且不渲染可点的预览/下载死链
  await expect(page.locator('.art-gone')).toHaveCount(1)

  // 2) 切网格视图：卡片出现（网格是独立子组件）
  await page.getByRole('button', { name: '网格视图' }).click()
  await expect(page.locator('.art-cards')).toBeVisible()
  await expect(page.locator('.art-card')).toHaveCount(3)
  // 服务端标 fileMissing 的卡直接占位，不挂 iframe、不发任何资源请求
  await expect(page.locator('.art-missing-text')).toHaveCount(1)
  await page.waitForTimeout(300)
  expect(assetReqs, '已标记缺失的产物不应发任何资源请求').toEqual([])

  // 3) 切回列表再切回网格（组件重挂载）：仍然不发请求
  await page.getByRole('button', { name: '列表视图' }).click()
  await page.getByRole('button', { name: '网格视图' }).click()
  await expect(page.locator('.art-missing-text')).toHaveCount(1)
  await page.waitForTimeout(300)
  expect(assetReqs, '重挂载后不应重复请求已确认缺失的资源').toEqual([])

  // 4) 选择模式：先点「选择」再点卡片，批量栏贴底出现（批量栏是第三个子组件）
  await page.getByRole('button', { name: '选择', exact: true }).click()
  await page.locator('.art-card').first().click()
  await expect(page.locator('.art-bulk')).toBeVisible()
  await expect(page.locator('.art-bulk').getByText('已选 1 项')).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})
