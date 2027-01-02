// @ts-check
import { ref, computed } from 'vue'
import { message } from 'ant-design-vue'
import {
  listWebhookSubscriptions, getWebhookOverview, getWebhookEvents,
  createWebhookSubscription, updateWebhookSubscription, deleteWebhookSubscription,
  testWebhookSubscription, rotateWebhookSecret, pauseWebhookSubscription,
  resumeWebhookSubscription, listWebhookDeliveries, getWebhookDeliveryDetail,
  resendWebhookDelivery
} from '../../../api'
import { EVENT_ORDER } from './webhookCopy.js'
/** 外部回调整页的数据与动作（订阅 / 投递记录 / 测试 / 轮换 / 暂停恢复） */
export function useAgentWebhook (agentId) {
  const loading = ref(false)
  const subs = ref([])
  const overview = ref(null)
  const events = ref([])
  const deliveries = ref([])
  const deliveryTotal = ref(0)
  const filterStatus = ref('')
  const filterSub = ref('')
  const filterEvent = ref('')
  const filterKeyword = ref('')
  const detail = ref(null)
  const activeSub = ref(null)
  const rotateResult = ref(null)
  const testResult = ref(null)
  const busy = ref(false)
  const subNameOf = id => subs.value.find(s => s.id === id)?.name || '已删除的回调'
  const successRate = computed(() => {
    const o = overview.value
    return o && o.total24h ? Math.round(o.success24h * 100 / o.total24h) : 100
  })
  async function load (silent = false) {
    if (!agentId.value) return
    if (!silent) loading.value = true
    try {
      const [a, b, c] = await Promise.all([listWebhookSubscriptions(agentId.value),
        getWebhookOverview(agentId.value), getWebhookEvents(agentId.value)])
      if (a?.success) subs.value = a.data || []
      if (b?.success) overview.value = b.data || null
      if (c?.success) events.value = c.data?.events || EVENT_ORDER
      await loadDeliveries({ limit: 20 })
    } catch (e) { if (!silent) message.error(e?.message || '加载外部回调失败') }
    finally { loading.value = false }
  }
  async function loadDeliveries (extra = {}) {
    if (!agentId.value) return
    const params = {
      subId: filterSub.value || undefined,
      status: filterStatus.value || undefined,
      event: filterEvent.value || undefined,
      keyword: filterKeyword.value || undefined,
      limit: extra.limit ?? 100
    }
    try {
      const r = await listWebhookDeliveries(agentId.value, params)
      if (r?.success) {
        deliveries.value = r.data || []
        deliveryTotal.value = deliveries.value.length
      }
    } catch (e) {
      message.error(e?.message || '加载投递记录失败')
    }
  }
  async function saveSub (form, subId) {
    busy.value = true
    try {
      const body = {
        name: form.name,
        url: form.url,
        secret: form.secret || null,
        enabled: form.enabled,
        events: form.events,
        sources: form.sources,
        customHeaders: form.customHeaders
      }
      const r = subId
        ? await updateWebhookSubscription(agentId.value, subId, body)
        : await createWebhookSubscription(agentId.value, body)
      if (!r?.success) { message.error(r?.msg || '保存失败'); return false }
      message.success(subId ? '已保存回调' : '已新建回调')
      await load(true)
      return true
    } catch (e) {
      message.error(e?.message || '保存失败')
      return false
    } finally {
      busy.value = false
    }
  }
  async function removeSub (sub) {
    try {
      const r = await deleteWebhookSubscription(agentId.value, sub.id)
      if (!r?.success) { message.error(r?.msg || '删除失败'); return }
      message.success('已删除回调')
      await load(true)
    } catch (e) { message.error(e?.message || '删除失败') }
  }
  async function runTest (subId) {
    busy.value = true
    try {
      const r = await testWebhookSubscription(agentId.value, subId)
      testResult.value = r?.success ? r.data : { ok: false, error: r?.msg || '测试失败', status: 0, durationMs: 0 }
      return testResult.value
    } catch (e) {
      testResult.value = { ok: false, error: e?.message || '测试失败', status: 0, durationMs: 0 }
      return testResult.value
    } finally { busy.value = false }
  }
  async function rotate (subId, secret) {
    busy.value = true
    try {
      const r = await rotateWebhookSecret(agentId.value, subId, secret)
      if (!r?.success) { message.error(r?.msg || '轮换失败'); return null }
      rotateResult.value = r.data
      message.success('签名密钥已轮换，旧密钥 24 小时内仍有效')
      await load(true)
      return r.data
    } catch (e) {
      message.error(e?.message || '轮换失败')
      return null
    } finally { busy.value = false }
  }
  async function togglePause (sub, pause) {
    try {
      const r = pause
        ? await pauseWebhookSubscription(agentId.value, sub.id, '手动暂停')
        : await resumeWebhookSubscription(agentId.value, sub.id)
      if (!r?.success) { message.error(r?.msg || '操作失败'); return }
      message.success(pause ? '已暂停回调' : '已恢复回调')
      await load(true)
    } catch (e) { message.error(e?.message || '操作失败') }
  }
  async function openDetail (deliveryId) {
    try {
      const r = await getWebhookDeliveryDetail(agentId.value, deliveryId)
      if (r?.success) detail.value = r.data
      else message.error(r?.msg || '加载详情失败')
    } catch (e) { message.error(e?.message || '加载详情失败') }
  }
  async function resend (deliveryId) {
    try {
      const r = await resendWebhookDelivery(agentId.value, deliveryId)
      if (!r?.success) { message.error(r?.msg || '重发失败'); return }
      message.success('已加入重发队列')
      await load(true)
      if (detail.value?.delivery?.id === deliveryId) await openDetail(deliveryId)
    } catch (e) { message.error(e?.message || '重发失败') }
  }
  return {
    loading, busy, subs, overview, events, deliveries, deliveryTotal,
    filterStatus, filterSub, filterEvent, filterKeyword, detail,
    activeSub, rotateResult, testResult, subNameOf, successRate,
    load, loadDeliveries, saveSub, removeSub, runTest, rotate,
    togglePause, openDetail, resend
  }
}
