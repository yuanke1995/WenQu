<template>
  <a-drawer :open="!!detail" :title="'投递详情'" width="680" :footer="null" @close="$emit('close')">
    <div v-if="detail" class="wh-d-body">
      <div class="wh-sum">
        <div><span>事件</span><b>{{ labelOf(delivery.event) }} <code>{{ delivery.event }}</code></b></div>
        <div><span>订阅</span><b>{{ subNameOf(delivery.subscriptionId) }}</b></div>
        <div><span>幂等键</span><b class="wh-mono">{{ delivery.eventId || delivery.turnId || delivery.runId || '—' }}</b></div>
        <div><span>下次重试</span><b>{{ fmtTime(delivery.nextRetryAt) }} <small v-if="delivery.status === 'pending'">第 {{ delivery.attempts + 1 }} 次 / 共 6 次</small></b></div>
        <div><span>最近耗时</span><b>{{ delivery.durationMs != null ? delivery.durationMs + ' ms' : '—' }}</b></div>
        <div><span>最近响应</span><b :class="{ bad: !isOk }">HTTP {{ delivery.lastStatus || '—' }}</b></div>
      </div>

      <div class="wh-dsec">
        <div class="wh-dsec-h">请求头 <small>POST {{ delivery.url }}</small></div>
        <pre class="wh-code">POST {{ pathOf(delivery.url) }} HTTP/1.1
Host: {{ hostOf(delivery.url) }}
Content-Type: application/json; charset=utf-8
User-Agent: WenQu-Webhook/2.0
X-Wenqu-Event: {{ delivery.event }}
X-Wenqu-Event-Id: {{ delivery.eventId || '' }}
X-Wenqu-Delivery-Id: {{ delivery.id }}
X-Wenqu-Attempt: {{ (delivery.attempts || 0) + 1 }}
X-Wenqu-Timestamp: {{ stamp }}
X-Wenqu-Signature: t={{ stamp }},v1=…（按当前密钥签名）
<span v-if="delivery.turnId">X-Wenqu-Turn-Id: {{ delivery.turnId }}</span><span v-if="delivery.runId">
X-Wenqu-Run-Id: {{ delivery.runId }}</span></pre>
      </div>

      <div class="wh-dsec">
        <div class="wh-dsec-h">载荷 <small>重试原样重发</small></div>
        <pre class="wh-code">{{ prettyPayload }}</pre>
      </div>

      <div class="wh-dsec">
        <div class="wh-dsec-h">响应 <small>来自宿主接收方</small></div>
        <div class="wh-resp"><b :class="{ bad: !isOk }">HTTP {{ delivery.lastStatus || '—' }}</b>
          <span class="wh-tag" :class="toneOf(delivery.status)">{{ statusLabel(delivery.status) }}</span>
          <small v-if="delivery.lastError">{{ delivery.lastError }}</small>
        </div>
        <pre v-if="delivery.responseBody" class="wh-code wh-resp-body">{{ delivery.responseBody }}</pre>
      </div>

      <div class="wh-dsec">
        <div class="wh-dsec-h">尝试时间线</div>
        <div class="wh-tl">
          <div v-for="a in detail.attempts" :key="a.attempt" class="wh-tl-row">
            <span class="wh-n">第 {{ a.attempt }} 次</span>
            <span class="wh-st">{{ a.status ? 'HTTP ' + a.status : a.error || '待发' }}</span>
            <span class="wh-msg">{{ a.durationMs != null ? a.durationMs + ' ms' : '' }} {{ a.error || '' }}</span>
          </div>
          <div v-if="!detail.attempts?.length" class="wh-tl-row">尚未尝试投递</div>
        </div>
      </div>
    </div>
    <template #footer>
      <div class="wh-d-foot">
        <a-button size="small" @click="copy(delivery?.payload)">复制载荷</a-button>
        <span class="wh-sp" />
        <a-button size="small" type="primary" @click="$emit('resend', delivery.id)">立即重试</a-button>
      </div>
    </template>
  </a-drawer>
</template>

<script setup>
import { computed } from 'vue'
import { message } from 'ant-design-vue'
import { DELIVERY_STATUS, EVENT_META, fmtTime } from './webhookCopy.js'

const props = defineProps({
  detail: { type: Object, default: null },
  subNameOf: { type: Function, required: true },
  onResend: { type: Function, required: true }
})
defineEmits(['close', 'resend'])

const delivery = computed(() => props.detail?.delivery || null)
const isOk = computed(() => delivery.value?.status === 'success')
const stamp = computed(() => Math.floor(new Date(delivery.value?.createTime || Date.now()).getTime() / 1000))
const prettyPayload = computed(() => {
  if (!delivery.value?.payload) return ''
  try { return JSON.stringify(JSON.parse(delivery.value.payload), null, 2) } catch { return delivery.value.payload }
})
const labelOf = ev => EVENT_META[ev]?.label || ev
const statusLabel = st => DELIVERY_STATUS[st]?.label || st
const toneOf = st => DELIVERY_STATUS[st]?.tone || 'gray'
function hostOf (url) { try { return new URL(url).host } catch { return '' } }
function pathOf (url) { try { return new URL(url).pathname || '/' } catch { return '/' } }
function copy (text) {
  if (!text) return
  navigator.clipboard?.writeText(text).then(() => message.success('已复制')).catch(() => message.warning('复制失败'))
}
</script>

<style scoped>
.wh-d-body { padding: 4px 2px 10px; }
.wh-sum { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 7px; margin-bottom: 10px; }
.wh-sum > div { border: 1px solid var(--app-border); border-radius: 8px; background: var(--app-panel-2); padding: 7px 9px; min-width: 0; }
.wh-sum span { display: block; font-size: 10px; color: var(--app-text3); }
.wh-sum b { display: block; margin-top: 2px; font-size: 11.5px; color: var(--app-text); font-weight: 500;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.wh-sum b.bad { color: var(--app-danger-text); }
.wh-sum small { font-size: 10px; color: var(--app-text3); margin-left: 3px; }
.wh-mono { font-family: var(--mono, ui-monospace, monospace); font-size: 10.5px !important; }
.wh-dsec { margin-top: 11px; }
.wh-dsec-h { display: flex; align-items: center; gap: 7px; margin-bottom: 6px; font-size: 11.5px; font-weight: 600; color: var(--app-text); }
.wh-dsec-h small { margin-left: auto; font-size: 10.5px; font-weight: 400; color: var(--app-text3); }
.wh-code { margin: 0; padding: 8px 10px; background: var(--app-code-bg, #f6f8fa); border: 1px solid var(--app-border);
  border-radius: 8px; font-family: var(--mono, ui-monospace, monospace); font-size: 10.5px; line-height: 1.5;
  color: #334155; white-space: pre-wrap; word-break: break-all; max-height: 220px; overflow: auto; }
.wh-resp { display: flex; align-items: center; gap: 8px; margin-bottom: 6px; font-size: 11px; }
.wh-resp b.bad { color: var(--app-danger-text); font-family: var(--mono, ui-monospace, monospace); }
.wh-resp small { color: var(--app-text3); }
.wh-resp-body { max-height: 70px; }
.wh-tag { display: inline-flex; align-items: center; height: 19px; padding: 0 7px; border-radius: 5px; font-size: 10.5px; }
.wh-tag.ok { background: var(--app-ok-weak); color: var(--app-ok-text); }
.wh-tag.warn { background: var(--app-warn-weak); color: var(--app-warn-text); }
.wh-tag.bad { background: var(--app-danger-weak); color: var(--app-danger-text); }
.wh-tag.info { background: var(--app-info-weak); color: var(--app-accent); }
.wh-tag.gray { background: #f2f3f5; color: var(--app-text3); }
.wh-tl { border: 1px solid var(--app-border); border-radius: 8px; overflow: hidden; }
.wh-tl-row { display: flex; gap: 10px; padding: 6px 10px; border-bottom: 1px solid #f1f3f5; font-size: 11px; color: var(--app-text2); }
.wh-tl-row:last-child { border-bottom: 0; }
.wh-n { width: 46px; color: var(--app-text3); flex: none; }
.wh-st { width: 80px; flex: none; font-family: var(--mono, ui-monospace, monospace); }
.wh-msg { flex: 1; color: var(--app-text3); }
.wh-d-foot { display: flex; align-items: center; gap: 8px; }
.wh-sp { flex: 1; }
</style>
