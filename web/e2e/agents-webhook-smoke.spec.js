// @ts-check
import { test, expect } from '@playwright/test'

const AGENT = {
  id: 'agt-cb-smoke', name: '合同审查助手', description: '审查合同', icon: 'wenqu',
  isBuiltin: 0, isDefault: 0, disabled: 0, manageable: true, published: false
}

const SUB_A = {
  id: 'whs_a', agentId: AGENT.id, name: 'CRM 回写',
  url: 'https://crm.example.com/wenqu/callback', secretSet: true,
  secretUpdatedAt: '2027-01-02T09:00:00', events: ['agent.turn.finished', 'approval.required'],
  sources: [], payloadVersion: 2, signatureVersion: 2, enabled: true,
  status: 'active', pausedReason: null, consecutiveFailures: 0,
  lastSuccessAt: '2027-01-02T10:20:00', lastFailureAt: null, customHeadersSet: false
}
const SUB_B = {
  id: 'whs_b', agentId: AGENT.id, name: '测试环境',
  url: 'https://staging.example.com/hooks/wenqu', secretSet: false,
  secretUpdatedAt: null, events: ['agent.turn.finished'], sources: ['scheduled'],
  payloadVersion: 2, signatureVersion: 2, enabled: true,
  status: 'paused', pausedReason: '连续 10 次投递失败，已自动暂停',
  consecutiveFailures: 10, lastSuccessAt: null, lastFailureAt: '2027-01-02T09:00:00', customHeadersSet: false
}
const DELIVERY = {
  id: 'whd_a', subscriptionId: 'whs_a', event: 'agent.turn.finished',
  eventId: 'evt_a', turnId: 'turn_1', runId: null, sessionId: 'sess_1',
  url: SUB_A.url, payload: '{"id":"evt_a","event":"agent.turn.finished","version":"2","data":{"status":"completed"}}',
  payloadVersion: 2, status: 'success', attempts: 1, nextRetryAt: null,
  lastStatus: 200, lastError: null, responseBody: 'ok', durationMs: 62,
  lastAttemptAt: '2027-01-02T10:20:00', createTime: '2027-01-02T10:20:00', finishTime: '2027-01-02T10:20:00'
}
const OVERVIEW = {
  totalSubscriptions: 2, enabledSubscriptions: 1, pausedSubscriptions: 1,
  success24h: 98, total24h: 100, pendingDeliveries: 2
}

const json = data => ({ status: 200, contentType: 'application/json', body: JSON.stringify({ success: true, data }) })
const ROUTES = [
  { match: (m, p) => m === 'GET' && p === '/agent/list', reply: () => json([AGENT]) },
  { match: (m, p) => m === 'GET' && p === '/agent/agt-cb-smoke/webhook-subscriptions', reply: () => json([SUB_A, SUB_B]) },
  { match: (m, p) => m === 'GET' && p === '/agent/agt-cb-smoke/webhook-overview', reply: () => json(OVERVIEW) },
  { match: (m, p) => m === 'GET' && p === '/agent/agt-cb-smoke/webhook-events',
    reply: () => json({ events: ['agent.turn.finished', 'run.finished', 'approval.required', 'approval.resolved', 'askuser.required', 'askuser.resolved'], sources: ['scheduled'] }) },
  { match: (m, p) => m === 'GET' && p === '/agent/agt-cb-smoke/webhook-deliveries', reply: () => json([DELIVERY]) },
  { match: (m, p) => m === 'GET' && p === '/agent/agt-cb-smoke/webhook-deliveries/whd_a',
    reply: () => json({ delivery: DELIVERY, attempts: [{ attempt: 1, status: 200, error: null, durationMs: 62 }] }) },
  { match: (m, p) => m === 'POST' && p === '/agent/agt-cb-smoke/webhook-subscriptions/whs_a/test',
    reply: () => json({ status: 200, error: null, durationMs: 62, signature: 't=1767320358,v1=3f6c9d', ok: true }) },
  { match: (m, p) => m === 'POST' && p === '/agent/agt-cb-smoke/webhook-subscriptions/whs_a/rotate-secret',
    reply: () => json({ secret: 'new-secret-visible-once', prevExpireAt: '2027-01-03T10:00:00' }) },
  { match: (m, p) => m === 'POST' && p === '/agent/agt-cb-smoke/webhook-subscriptions/whs_a/pause', reply: () => json(SUB_A) },
  { match: (m, p) => m === 'POST' && p === '/agent/agt-cb-smoke/webhook-subscriptions/whs_b/resume', reply: () => json(SUB_B) },
  { match: (m, p) => m === 'POST' && p === '/agent/agt-cb-smoke/webhook-deliveries/whd_a/resend', reply: () => json(DELIVERY) },
  { match: (m, p) => m === 'PUT' && p === '/agent/agt-cb-smoke/webhook-subscriptions/whs_a', reply: () => json(SUB_A) },
  { match: (m, p) => m === 'POST' && p === '/agent/agt-cb-smoke/webhook-subscriptions', reply: () => json(SUB_A) },
  { match: (m, p) => p === '/auth/me', reply: () => json({
    user: 'u-smoke', username: 'smoke', role: 'admin', admin: true,
    menus: [{ path: '/agents', renderAs: 'sidebar', children: [{ id: 1, name: '智能体', path: '/agents?tab=agents', renderAs: 'tab' }] }]
  }) },
  { match: (m, p) => p === '/config/public', reply: () => json({ ui: {} }) },
  { match: (m, p) => p === '/project/list', reply: () => json([]) },
  { match: (m, p) => p === '/sessions', reply: () => json({ items: [], nextCursor: '', hasMore: false, total: 0 }) },
  { match: (m, p) => p === '/user/preference', reply: () => json({ defaultModel: '', defaultModelIssue: '' }) }
]

test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('ai_token', 'smoke-token'))
  await page.route('**/proxy/api/ai/**', route => {
    const req = route.request()
    const path = new URL(req.url()).pathname.replace('/proxy/api/ai', '')
    const hit = ROUTES.find(r => r.match(req.method(), path))
    return route.fulfill(hit ? hit.reply() : json(null))
  })
})

test('外部回调整页：订阅列表、编辑抽屉、发送测试、记录与详情、对接指引', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))
  const me = page.waitForResponse(r => r.url().endsWith('/auth/me'))
  await page.goto('/agents/agt-cb-smoke/callbacks')
  await me
  await expect(page.getByRole('heading', { name: '外部回调' })).toBeVisible()
  await expect(page.getByText('合同审查助手', { exact: false }).first()).toBeVisible()
  // 概览条
  await expect(page.getByText('启用订阅')).toBeVisible()
  await expect(page.getByText('最近 24 小时送达')).toBeVisible()
  // 订阅表与状态
  await expect(page.getByText('CRM 回写').first()).toBeVisible()
  await expect(page.getByText('连续 10 次投递失败，已自动暂停').first()).toBeVisible()
  await expect(page.getByRole('button', { name: '新建回调' })).toBeVisible()

  // 编辑抽屉 + 事件多选 + 测试发送
  await page.getByRole('button', { name: '编辑' }).first().click()
  await expect(page.getByText('编辑回调订阅')).toBeVisible()
  await expect(page.getByText('订阅事件 勾选哪些事件发生时通知')).toBeVisible()
  await expect(page.getByRole('button', { name: /审批挂起 approval.required/ })).toBeVisible()
  await page.getByRole('button', { name: '发送测试' }).click()
  await expect(page.getByText('测试送达', { exact: false }).first()).toBeVisible()
  await page.getByRole('button', { name: '保存订阅' }).click()
  await expect(page.getByText('编辑回调订阅')).toHaveCount(0)

  // 投递记录页 + 详情抽屉
  await page.getByRole('button', { name: '记录' }).first().click()
  await expect(page.getByRole('heading', { name: '投递记录' })).toBeVisible()
  await expect(page.getByText('agent.turn.finished').first()).toBeVisible()
  await page.getByRole('button', { name: '详情' }).first().click()
  await expect(page.getByText('投递详情').first()).toBeVisible()
  await expect(page.getByText('尝试时间线')).toBeVisible()
  await expect(page.getByRole('button', { name: '立即重试' })).toBeVisible()
  await page.locator('.ant-drawer-open .ant-drawer-close').last().click()
  await expect(page.locator('.ant-drawer-title').filter({ hasText: '投递详情' })).toBeHidden()

  // 对接指引
  await page.getByRole('button', { name: '对接指引' }).click()
  await expect(page.getByRole('heading', { name: '事件目录' })).toBeVisible()
  await page.getByRole('button', { name: '签名验证' }).click()
  await expect(page.getByText('timingSafeEqual', { exact: false })).toBeVisible()

  expect(pageErrors, `页面运行期异常：${pageErrors.join(' | ')}`).toEqual([])
})

test('外部回调整页返回键回到该智能体配置页', async ({ page }) => {
  const me = page.waitForResponse(r => r.url().endsWith('/auth/me'))
  await page.goto('/agents/agt-cb-smoke/callbacks')
  await me
  await expect(page.getByRole('heading', { name: '外部回调' })).toBeVisible()
  await page.getByTitle('返回智能体配置').click()
  // 不能再借道 config=1 的通知深链被弹回回调页；应停在配置视图并展示外部回调入口卡
  await expect(page.locator('.ap-edit-head')).toBeVisible()
  await expect(page.getByText('独立保存、即时生效', { exact: false })).toBeVisible()
  await expect(page).not.toHaveURL(/\/callbacks/)
})

test('智能体配置页：外部回调入口卡替代旧输入框', async ({ page }) => {
  const me = page.waitForResponse(r => r.url().endsWith('/auth/me'))
  await page.goto('/agents?tab=agents')
  await me
  await expect(page.locator('.ap-filter')).toBeVisible()
  await page.locator('.ap-card').first().getByRole('button', { name: '配置' }).click()
  await expect(page.locator('.ap-edit-head')).toBeVisible()
  await expect(page.getByText('外部回调', { exact: true }).first()).toBeVisible()
  await expect(page.getByText('已启用', { exact: false }).first()).toBeVisible()
  await expect(page.getByText('独立保存、即时生效', { exact: false })).toBeVisible()
  await expect(page.locator('input[placeholder*="每轮结束 POST 结果"]')).toHaveCount(0)
})
