<template>
  <div class="wh-guide">
    <nav class="wh-guide-nav">
      <button v-for="s in sections" :key="s.key" type="button"
              :class="{ on: active === s.key }" @click="active = s.key">{{ s.label }}</button>
    </nav>
    <div class="wh-guide-main">
      <section v-if="active === 'events'" class="app-card wh-gcard">
        <h3>事件目录</h3>
        <p>订阅里勾选的事件发生时，向你的回调地址 POST 一条 JSON；按最右列的幂等键去重，同一条事件不会重复产生业务记录。</p>
        <table class="wh-gtbl">
          <colgroup><col style="width:90px"><col style="width:190px"><col><col style="width:150px"></colgroup>
          <thead><tr><th>事件</th><th>事件代码</th><th>触发时机</th><th>幂等键</th></tr></thead>
          <tbody>
            <tr v-for="ev in catalog" :key="ev">
              <td>{{ EVENT_META[ev]?.label || ev }}</td>
              <td class="wh-mono">{{ ev }}</td>
              <td class="wh-dim">{{ EVENT_META[ev]?.desc }}</td>
              <td class="wh-mono">{{ EVENT_META[ev]?.idempotent }}</td>
            </tr>
            <tr>
              <td>{{ EVENT_META['webhook.test'].label }}</td>
              <td class="wh-mono">webhook.test</td>
              <td class="wh-dim">{{ EVENT_META['webhook.test'].desc }}</td>
              <td class="wh-mono">deliveryId</td>
            </tr>
          </tbody>
        </table>
      </section>

      <section v-else-if="active === 'headers'" class="app-card wh-gcard">
        <h3>请求头</h3>
        <p>签名、事件与投递编号都在头里；每次重试的事件编号与原始请求体保持不变。</p>
        <table class="wh-gtbl">
          <colgroup><col style="width:190px"><col></colgroup>
          <tbody>
            <tr v-for="h in headerDocs" :key="h.name"><td class="wh-mono">{{ h.name }}</td><td class="wh-dim">{{ h.desc }}</td></tr>
          </tbody>
        </table>
        <div class="wh-callout">验签必须对<b>原始请求体字节</b>计算；先解析 JSON 再重新序列化会导致签名不一致。</div>
      </section>

      <section v-else-if="active === 'signature'" class="app-card wh-gcard">
        <h3>签名验证（Node.js 示例）</h3>
        <p>v2 签名：<code>t + "." + rawBody</code> 的 HMAC-SHA256；时间窗 ±300 秒。</p>
        <pre class="wh-code">{{ VERIFY_SNIPPET }}</pre>
        <div class="wh-callout wh-info">存量订阅用 v1 兼容签名（<code>sha256=HMAC(secret, rawBody)</code>），行为不变；新建订阅默认 v2。。</div>
      </section>

      <section v-else-if="active === 'retry'" class="app-card wh-gcard">
        <h3>重试与失败</h3>
        <p>2xx 即送达；网络错误、超时（10 秒）、408/409/425/429/5xx 按 1 分钟 → 5 分钟 → 30 分钟 → 2 小时 → 6 小时退避重试（共 6 次尝试，含 ±10% 抖动）；其余 4xx 立即失败不重试。429 带 Retry-After 时按它等（上限 24 小时）。同一订阅连续 10 次失败自动暂停并通知智能体主人。</p>
        <div class="wh-rate"><span>最近 24 小时</span>
          <span class="wh-ratio"><i :style="{ width: rate + '%' }"></i><i class="bad" :style="{ width: (100 - rate) + '%' }"></i></span>
          <span>{{ rate }}% 送达<em v-if="paused"> · {{ paused }} 个订阅已暂停</em></span>
        </div>
      </section>

      <section v-else class="app-card wh-gcard">
        <h3>常见问题：为什么没收到</h3>
        <table class="wh-gtbl">
          <colgroup><col style="width:200px"><col></colgroup>
          <tbody>
            <tr><td>订阅已暂停</td><td class="wh-dim">连续投递失败会自动暂停；修复接收方后到「回调订阅」点「恢复」。</td></tr>
            <tr><td>轮次来自定时任务 / 子轮 / 游客</td><td class="wh-dim">默认只发用户与 API 密钥发起的顶层轮；需要其它来源时在订阅里勾选「触发来源」。</td></tr>
            <tr><td>开放运行没有收到</td><td class="wh-dim">订阅事件里勾选「运行结束」（run.finished）；它与「轮次结束」互斥，不会双发。</td></tr>
            <tr><td>验签总是对不上</td><td class="wh-dim">确认对原始请求体字节签名，而不是重新序列化后的 JSON；轮换窗口内可能有两个 v1，任一匹配即可。</td></tr>
            <tr><td>回调地址保存失败</td><td class="wh-dim">地址须为公网可访问的 http/https 地址，内网与本机地址会被拒绝。</td></tr>
          </tbody>
        </table>
      </section>
    </div>
  </div>
</template>

<script setup>
import { ref, computed } from 'vue'
import { EVENT_META, EVENT_ORDER, VERIFY_SNIPPET } from './webhookCopy.js'

const props = defineProps({
  overview: { type: Object, default: null }
})
const active = ref('events')
const catalog = EVENT_ORDER
const sections = [
  { key: 'events', label: '事件目录' },
  { key: 'headers', label: '请求头' },
  { key: 'signature', label: '签名验证' },
  { key: 'retry', label: '重试与失败' },
  { key: 'faq', label: '常见问题' }
]
const headerDocs = [
  { name: 'X-Wenqu-Event', desc: '事件名，与载荷 event 同值' },
  { name: 'X-Wenqu-Event-Id', desc: '事件编号（跨重试不变，推荐用它幂等）' },
  { name: 'X-Wenqu-Delivery-Id', desc: '本次投递编号' },
  { name: 'X-Wenqu-Attempt', desc: '第几次尝试，从 1 起' },
  { name: 'X-Wenqu-Timestamp', desc: '签名时间戳（unix 秒），v2 签名' },
  { name: 'X-Wenqu-Signature', desc: 'v2：t=…,v1=…；v1：sha256=…' },
  { name: 'X-Wenqu-Turn-Id / Run-Id', desc: '按事件携带的业务幂等头' }
]
const rate = computed(() => {
  const o = props.overview
  return o && o.total24h ? Math.round(o.success24h * 100 / o.total24h) : 100
})
const paused = computed(() => props.overview?.pausedSubscriptions || 0)
</script>

<style scoped>
.wh-guide { display: flex; gap: 14px; height: 100%; min-height: 0; }
.wh-guide-nav { width: 168px; flex: none; background: var(--app-panel); border: 1px solid var(--app-border);
  border-radius: 10px; padding: 8px; height: fit-content; box-shadow: var(--app-shadow-sm); }
.wh-guide-nav button { display: flex; align-items: center; width: 100%; height: 30px; padding: 0 9px;
  border: 0; border-radius: 7px; background: transparent; font: inherit; font-size: 12px;
  color: var(--app-text2); cursor: pointer; text-align: left; }
.wh-guide-nav button.on { background: var(--app-accent-weak); color: var(--app-text); font-weight: 500; }
.wh-guide-main { flex: 1; min-width: 0; overflow: auto; }
.wh-gcard { padding: 14px 16px; }
.wh-gcard h3 { margin: 0 0 4px; font-size: 13px; font-weight: 600; color: var(--app-text); }
.wh-gcard p { margin: 0; font-size: 11.5px; color: var(--app-text3); line-height: 1.7; }
.wh-gtbl { width: 100%; border-collapse: collapse; table-layout: fixed; margin-top: 9px; }
.wh-gtbl th { height: 28px; padding: 0 9px; font-size: 10.5px; font-weight: 500; color: var(--app-text3);
  text-align: left; background: var(--app-panel-2); border-top: 1px solid var(--app-border);
  border-bottom: 1px solid var(--app-border); }
.wh-gtbl td { height: 33px; padding: 0 9px; font-size: 11px; color: var(--app-text2); border-bottom: 1px solid #f1f3f5; }
.wh-gtbl tr:last-child td { border-bottom: none; }
.wh-mono { font-family: var(--mono, ui-monospace, monospace); font-size: 10.5px; color: var(--app-text); }
.wh-dim { font-size: 10.5px; color: var(--app-text3); }
.wh-code { margin: 10px 0 0; padding: 10px 12px; background: var(--app-code-bg, #f6f8fa);
  border: 1px solid var(--app-border); border-radius: 8px; font-family: var(--mono, ui-monospace, monospace);
  font-size: 10.5px; line-height: 1.6; color: #334155; white-space: pre-wrap; word-break: break-all; }
.wh-callout { display: flex; gap: 7px; margin-top: 9px; padding: 8px 10px; border-radius: 8px;
  background: var(--app-warn-weak); border: 1px solid var(--app-warn-border);
  font-size: 10.5px; line-height: 1.6; color: var(--app-warn-text); }
.wh-callout.wh-info { background: var(--app-info-weak); border-color: var(--app-info-border); color: #35578f; }
.wh-rate { display: flex; align-items: center; gap: 8px; margin-top: 10px; font-size: 10.5px; color: var(--app-text3); }
.wh-rate em { font-style: normal; }
.wh-ratio { display: inline-flex; height: 5px; border-radius: 999px; overflow: hidden; background: #e9edf2; flex: 1; }
.wh-ratio i { display: block; background: var(--app-ok); }
.wh-ratio i.bad { background: var(--app-danger); }
</style>
