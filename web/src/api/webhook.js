// @ts-check
import { request } from './http.js'
import { withQuery } from '../utils/query.js'

/** 外部回调 API（订阅 / 轮换 / 测试 / 投递记录） */
export const listWebhookSubscriptions = id => request(`/agent/${encodeURIComponent(id)}/webhook-subscriptions`)
export const getWebhookOverview = id => request(`/agent/${encodeURIComponent(id)}/webhook-overview`)
export const getWebhookEvents = id => request(`/agent/${encodeURIComponent(id)}/webhook-events`)
export const createWebhookSubscription = (id, body) => request(`/agent/${encodeURIComponent(id)}/webhook-subscriptions`, {
  method: 'POST', body: JSON.stringify(body)
})
export const updateWebhookSubscription = (id, subId, body) =>
  request(`/agent/${encodeURIComponent(id)}/webhook-subscriptions/${encodeURIComponent(subId)}`, {
    method: 'PUT', body: JSON.stringify(body)
  })
export const deleteWebhookSubscription = (id, subId) =>
  request(`/agent/${encodeURIComponent(id)}/webhook-subscriptions/${encodeURIComponent(subId)}`, { method: 'DELETE' })
export const testWebhookSubscription = (id, subId) =>
  request(`/agent/${encodeURIComponent(id)}/webhook-subscriptions/${encodeURIComponent(subId)}/test`, { method: 'POST' })
export const rotateWebhookSecret = (id, subId, secret) =>
  request(`/agent/${encodeURIComponent(id)}/webhook-subscriptions/${encodeURIComponent(subId)}/rotate-secret`, {
    method: 'POST', body: JSON.stringify({ secret })
  })
export const pauseWebhookSubscription = (id, subId, reason = '') =>
  request(`/agent/${encodeURIComponent(id)}/webhook-subscriptions/${encodeURIComponent(subId)}/pause`, {
    method: 'POST', body: JSON.stringify({ reason })
  })
export const resumeWebhookSubscription = (id, subId) =>
  request(`/agent/${encodeURIComponent(id)}/webhook-subscriptions/${encodeURIComponent(subId)}/resume`, { method: 'POST' })
export const listWebhookDeliveries = (id, params) =>
  request(withQuery(`/agent/${encodeURIComponent(id)}/webhook-deliveries`, params || {}))
export const getWebhookDeliveryDetail = (id, deliveryId) =>
  request(`/agent/${encodeURIComponent(id)}/webhook-deliveries/${encodeURIComponent(deliveryId)}`)
export const resendWebhookDelivery = (id, deliveryId) =>
  request(`/agent/${encodeURIComponent(id)}/webhook-deliveries/${encodeURIComponent(deliveryId)}/resend`, { method: 'POST' })
