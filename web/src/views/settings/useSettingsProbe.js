// @ts-check
// 系统设置页「连接探测与邮件验证」域（从 SettingsPage.vue 抽出）：
// 关键词引擎/联网搜索的连通性探测，以及通知外发（邮件）的测试发送与投递记录。
//
// 抽出理由：约 120 行，都是「点了按钮看通不通」的旁路动作，与配置表单本身无关。
//
// 刻意**没有**「切到 meilisearch 就探测、不通就静默改回 mysql」的联动：
// 服务地址/Key 只有选中后才可见，此刻表单里往往还是默认值，探测必然失败；
// 一旦据此回改引擎，字段又立刻消失，用户永远配不成（死锁），失败原因还会被静默吞掉。
// 可达性由保存时的后端校验 + 这里的「测试连接」共同负责。

import { ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { probeConnectivity, sendMailTest, getMailDeliveries } from '../../api'

/**
 * @param {object} deps
 * @param {any} deps.form 配置表单 ref
 */
export function useSettingsProbe({ form }) {
  const probeStates = ref(/** @type {any} */ ({
    keyword: { loading: false, result: null },
    webSearch: { loading: false, result: null }
  }))
  const probeLabels = { keyword: '关键词引擎', webSearch: '联网搜索' }
  const PROBE_BY_KEY = {
    'keyword.baseUrl': 'keyword',
    // 联网搜索：按服务商分派真实协议（SearXNG 走 /search?format=json，Tavily/Bocha 走 POST）
    'webSearch.baseUrl': 'webSearch'
  }
  const probeKey = f => PROBE_BY_KEY[f.group + '.' + f.key] || ''

  const doProbe = async group => {
    const s = probeStates.value[group]
    if (!s || s.loading) return
    const f = form.value
    const payload = { group }
    if (group === 'keyword') {
      Object.assign(payload, { baseUrl: f.keyword.baseUrl, apiKey: f.keyword.apiKey })
    } else if (group === 'webSearch') {
      Object.assign(payload, { baseUrl: f.webSearch?.baseUrl, apiKey: f.webSearch?.apiKey })
    }
    s.loading = true
    s.result = null
    try {
      const r = await probeConnectivity(payload)
      const d = r?.data || {}
      s.result = { available: !!d.available, latencyMs: d.latencyMs ?? 0, detail: d.detail || (r?.msg || '（无详情）') }
      if (!s.result.available) message.error(`${probeLabels[group]}不可达：${s.result.detail}`)
    } catch (e) {
      s.result = { available: false, latencyMs: 0, detail: e.message || '请求失败' }
      message.error(`${probeLabels[group]}探测失败：${s.result.detail}`)
    } finally { s.loading = false }
  }

  // 被探测项改动后清空旧探测结果（联网搜索还要看服务商：换服务商等于换协议，旧结论不再成立）
  watch(
    () => [form.value.keyword?.baseUrl, form.value.keyword?.apiKey,
           form.value.webSearch?.baseUrl, form.value.webSearch?.apiKey, form.value.webSearch?.provider],
    () => {
      for (const k of Object.keys(probeStates.value)) probeStates.value[k].result = null
    }
  )

  /* ==================== 邮件验证 ==================== */
  const mailTestBusy = ref(false)
  const mailTestResult = ref(/** @type {any} */ (null))
  const mailLogOpen = ref(false)
  const mailLogLoading = ref(false)
  const mailLogs = ref([])

  async function sendMailTestClick() {
    mailTestBusy.value = true
    mailTestResult.value = null
    try {
      const r = await sendMailTest()
      mailTestResult.value = { ok: true, text: `测试邮件已发送至 ${(r && r.data && r.data.to) || '你的邮箱'}` }
    } catch (e) {
      mailTestResult.value = { ok: false, text: e.message || '发送失败' }
    } finally { mailTestBusy.value = false }
  }
  async function openMailLog() {
    mailLogOpen.value = true
    mailLogLoading.value = true
    try {
      const r = await getMailDeliveries()
      mailLogs.value = (r && r.data) || []
    } catch (e) {
      message.error('投递记录加载失败：' + (e.message || '请重试'))
    } finally { mailLogLoading.value = false }
  }

  return {
    probeStates, probeKey, doProbe,
    mailTestBusy, mailTestResult, mailLogOpen, mailLogLoading, mailLogs, sendMailTestClick, openMailLog
  }
}
