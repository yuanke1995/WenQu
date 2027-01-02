<template>
  <!-- 外部回调独立整页（订阅管理 / 投递记录 / 对接指引） -->
  <div class="app-page wh-page">
    <div class="app-page-head">
      <button class="app-icon-btn" title="返回智能体配置" @click="goBack"><arrow-left-outlined /></button>
      <div class="wh-head-main">
        <h1 class="app-page-title">{{ view === 'deliveries' ? '投递记录' : view === 'guide' ? '对接指引' : '外部回调' }}</h1>
        <div class="wh-head-sub">{{ agentName }} · {{ view === 'deliveries' ? '送达、重试中、失败与耗尽一次看全' : '宿主系统在本智能体触发事件时收到签名通知' }}</div>
      </div>
      <div class="wh-head-r">
        <button class="app-btn ghost small" @click="view = view === 'guide' ? 'subs' : 'guide'">
          <file-text-outlined style="margin-right:4px" />{{ view === 'guide' ? '返回外部回调' : '对接指引' }}
        </button>
        <button v-if="view === 'subs'" class="app-btn small" @click="openCreate"><plus-outlined style="margin-right:4px" />新建回调</button>
      </div>
    </div>

    <div class="app-page-body wh-body">
      <a-spin :spinning="loading">
        <!-- ================= 订阅总览 ================= -->
        <template v-if="view === 'subs'">
          <div class="wh-stats">
            <div class="wh-stat"><span class="wh-ic blue"><thunderbolt-outlined /></span>
              <div><div class="wh-k">启用订阅</div><div class="wh-v">{{ overview?.enabledSubscriptions ?? 0 }} <small>个（共 {{ subs.length }} 个）</small></div></div></div>
            <div class="wh-stat"><span class="wh-ic green"><check-circle-outlined /></span>
              <div><div class="wh-k">最近 24 小时送达</div><div class="wh-v">{{ overview?.success24h ?? 0 }} <small>次 · 成功率 {{ successRate }}%</small></div></div></div>
            <div class="wh-stat"><span class="wh-ic amber"><clock-circle-outlined /></span>
              <div><div class="wh-k">待重试</div><div class="wh-v">{{ overview?.pendingDeliveries ?? 0 }} <small>条</small></div></div></div>
            <div class="wh-stat"><span class="wh-ic red"><exclamation-circle-outlined /></span>
              <div><div class="wh-k">需要处理</div><div class="wh-v">{{ overview?.pausedSubscriptions ?? 0 }} <small>个订阅已暂停</small></div></div></div>
          </div>

          <div class="wh-card">
            <div class="wh-card-head"><b>回调订阅</b><span>一个订阅对应一个宿主接收地址</span>
              <em>按最近投递排序</em></div>
            <div v-if="!subs.length" class="wh-empty">
              <b>还没有配置外部回调</b>
              <p>添加一个宿主接收地址，就能在轮次结束或需要人工处理时主动把结果送出去。</p>
              <div><button class="app-btn small" @click="openCreate">新建回调</button>
                <button class="app-btn ghost small" @click="view = 'guide'">查看对接指引</button></div>
            </div>
            <a-table v-else :columns="subColumns" :data-source="subs" :pagination="false" size="small"
                     row-key="id" :scroll="{ x: 960 }">
              <template #bodyCell="{ column, record }">
                <template v-if="column.key === 'name'">
                  <div class="wh-cell-name">{{ record.name }}</div>
                  <div class="wh-cell-url" :title="record.url">{{ prettyUrl(record.url) }}</div>
                </template>
                <template v-else-if="column.key === 'events'">
                  <div class="wh-chips">
                    <span v-for="ev in record.events" :key="ev" class="wh-chip"
                          :class="{ blue: ev === 'agent.turn.finished' }">{{ eventLabel(ev) }}</span>
                  </div>
                </template>
                <template v-else-if="column.key === 'status'">
                  <span class="wh-badge" :class="toneOf(record.status)">{{ SUB_STATUS[record.status]?.label || record.status }}</span>
                  <div v-if="record.pausedReason" class="wh-subline">{{ record.pausedReason }}</div>
                </template>
                <template v-else-if="column.key === 'last'">
                  <div>{{ relTime(record.lastSuccessAt) }}</div>
                  <div v-if="record.lastFailureAt && (!record.lastSuccessAt || new Date(record.lastFailureAt) > new Date(record.lastSuccessAt))"
                       class="wh-subline">最近失败 {{ relTime(record.lastFailureAt) }}</div>
                </template>
                <template v-else-if="column.key === 'ops'">
                  <div class="wh-ops">
                    <button class="wh-link" @click="viewDeliveries(record.id)">记录</button>
                    <button class="wh-link" @click="openEdit(record)">编辑</button>
                    <button v-if="record.status === 'paused'" class="wh-link" @click="togglePause(record, false)">恢复</button>
                    <button v-else class="wh-link" @click="togglePause(record, true)">暂停</button>
                    <a-dropdown :trigger="['click']">
                      <button class="wh-icon"><more-outlined /></button>
                      <template #overlay>
                        <a-menu>
                          <a-menu-item @click="runTest(record.id)">发送测试</a-menu-item>
                          <a-menu-item @click="openRotate(record)">轮换密钥</a-menu-item>
                          <a-menu-item @click="confirmDelete(record)">删除</a-menu-item>
                        </a-menu>
                      </template>
                    </a-dropdown>
                  </div>
                </template>
              </template>
            </a-table>
          </div>

          <div class="wh-card wh-recent">
            <div class="wh-card-head"><b>最近投递</b><span>成功的、重试中的、耗尽的一次看全</span>
              <button class="wh-more" @click="viewDeliveries()">查看全部记录<right-outlined /></button></div>
            <a-table :columns="deliveryColumns" :data-source="deliveries.slice(0, 6)" :pagination="false" size="small"
                     row-key="id" :scroll="{ x: 900 }">
              <template #bodyCell="{ column, record }">
                <template v-if="column.key === 'time'">{{ fmtTime(record.createTime) }}</template>
                <template v-else-if="column.key === 'event'">
                  <b class="wh-evt-name">{{ eventLabel(record.event) }}</b> <code>{{ record.event }}</code>
                </template>
                <template v-else-if="column.key === 'subName'">{{ ctx.subNameOf(record.subscriptionId) }}</template>
                <template v-else-if="column.key === 'status'">
                  <span class="wh-tag" :class="toneOf(record.status)">{{ statusLabel(record.status) }}</span>
                  <div v-if="record.status === 'pending'" class="wh-subline">下次 {{ fmtTime(record.nextRetryAt) }}</div>
                </template>
                <template v-else-if="column.key === 'attempts'">{{ (record.attempts || 0) }} 次</template>
                <template v-else-if="column.key === 'durationMs'">{{ record.durationMs != null ? record.durationMs + ' ms' : '—' }}</template>
                <template v-else-if="column.key === 'ops'">
                  <button class="wh-link" @click="openDetail(record.id)">详情</button>
                </template>
              </template>
            </a-table>
          </div>
        </template>

        <!-- ================= 投递记录 ================= -->
        <template v-else-if="view === 'deliveries'">
          <div class="wh-card wh-full">
            <div class="wh-filters">
              <div class="wh-tabs" role="tablist">
                <button v-for="t in statusTabs" :key="t.key" type="button" :class="{ on: filterStatus === t.key }"
                        @click="filterStatus = t.key; loadDeliveries()">{{ t.label }}</button>
              </div>
              <a-select v-model:value="filterSub" size="small" style="width:150px" placeholder="订阅：全部"
                        :options="subOptions" allow-clear @change="loadDeliveries()" />
              <a-select v-model:value="filterEvent" size="small" style="width:165px" placeholder="事件：全部"
                        :options="eventOptions" allow-clear @change="loadDeliveries()" />
              <a-input v-model:value="filterKeyword" size="small" style="width:200px" allow-clear
                       placeholder="搜索轮次号 / 投递编号" @press-enter="loadDeliveries()" @change="loadDeliveries()" />
              <span class="wh-sp" />
              <button class="app-btn ghost small" @click="loadDeliveries()">刷新</button>
            </div>
            <a-table :columns="deliveryColumns" :data-source="deliveries" :pagination="false" size="small"
                     row-key="id" :scroll="{ x: 960 }">
              <template #bodyCell="{ column, record }">
                <template v-if="column.key === 'time'">{{ fmtTime(record.createTime) }}</template>
                <template v-else-if="column.key === 'event'">
                  <b class="wh-evt-name">{{ eventLabel(record.event) }}</b> <code>{{ record.event }}</code>
                </template>
                <template v-else-if="column.key === 'subName'">{{ ctx.subNameOf(record.subscriptionId) }}</template>
                <template v-else-if="column.key === 'status'">
                  <span class="wh-tag" :class="toneOf(record.status)">{{ statusLabel(record.status) }}</span>
                  <div v-if="record.status === 'pending' && record.nextRetryAt" class="wh-subline">下次 {{ fmtTime(record.nextRetryAt) }}</div>
                  <div v-else-if="record.lastError" class="wh-subline">{{ record.lastError }}</div>
                </template>
                <template v-else-if="column.key === 'attempts'">{{ (record.attempts || 0) }} 次</template>
                <template v-else-if="column.key === 'durationMs'">{{ record.durationMs != null ? record.durationMs + ' ms' : '—' }}</template>
                <template v-else-if="column.key === 'ops'">
                  <div class="wh-ops">
                    <button class="wh-link" @click="openDetail(record.id)">详情</button>
                    <button class="wh-link" @click="ctx.resend(record.id)">重发</button>
                  </div>
                </template>
              </template>
              <template #emptyText><div class="wh-empty-inline">暂无符合条件的投递记录</div></template>
            </a-table>
            <div class="wh-pager">共 {{ deliveries.length }} 条 · 成功保留 30 天，失败保留 90 天</div>
          </div>
        </template>

        <!-- ================= 对接指引 ================= -->
        <template v-else>
          <div class="wh-full"><WebhookGuideDrawer :overview="overview" /></div>
        </template>
      </a-spin>
    </div>

    <SubscriptionDrawer :open="subDrawer" :sub="editingSub" :busy="ctx.busy.value"
                        :test="ctx.testResult.value" :rotated="ctx.rotateResult.value"
                        :on-save="saveSub" :on-test="ctx.runTest" :on-rotate="ctx.rotate"
                        @close="closeSubDrawer" />

    <DeliveryDetailDrawer :detail="ctx.detail.value" :sub-name-of="ctx.subNameOf"
                          :on-resend="ctx.resend" @close="ctx.detail.value = null"
                          @resend="ctx.resend" />

    <a-modal :open="!!rotating" title="轮换签名密钥" ok-text="确认轮换" cancel-text="取消"
             :confirm-loading="ctx.busy.value" @ok="confirmRotate" @cancel="rotating = null">
      <div class="wh-modal-tip">轮换后新密钥立即生效，旧密钥在 24 小时内仍参与双签；新密钥只显示一次，请立即更新宿主系统的验签配置。</div>
      <a-input-password v-model:value="newSecret" placeholder="输入新签名密钥（建议 32 位以上随机字符串）" />
    </a-modal>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import {
  ArrowLeftOutlined, PlusOutlined, ThunderboltOutlined, CheckCircleOutlined, ClockCircleOutlined,
  ExclamationCircleOutlined, FileTextOutlined, MoreOutlined, RightOutlined
} from '@ant-design/icons-vue'
import { useAgentWebhook } from './webhook/useAgentWebhook.js'
import { listAgents } from '../../api'
import { EVENT_META, DELIVERY_STATUS, SUB_STATUS, fmtTime, relTime } from './webhook/webhookCopy.js'
import SubscriptionDrawer from './webhook/SubscriptionDrawer.vue'
import DeliveryDetailDrawer from './webhook/DeliveryDetailDrawer.vue'
import WebhookGuideDrawer from './webhook/WebhookGuideDrawer.vue'

const route = useRoute()
const router = useRouter()
const agentId = ref(String(route.params.id || ''))
const agentName = ref('该智能体')
const view = ref(String(route.path).endsWith('/deliveries') ? 'deliveries' : 'subs')
const subDrawer = ref(false)
const editingSub = ref(null)
const rotating = ref(null)
const newSecret = ref('')
const ctx = useAgentWebhook(agentId)

const subColumns = [
  { title: '订阅 / 回调地址', key: 'name', width: 290 },
  { title: '订阅事件', key: 'events', width: 240 },
  { title: '状态', key: 'status', width: 140 },
  { title: '最近送达', key: 'last', width: 190 },
  { title: '操作', key: 'ops' }
]
const deliveryColumns = [
  { title: '时间', key: 'time', dataIndex: 'createTime', width: 130 },
  { title: '事件', key: 'event', width: 260 },
  { title: '订阅', key: 'subName', width: 150 },
  { title: '状态', key: 'status', width: 190 },
  { title: '尝试', key: 'attempts', dataIndex: 'attempts', width: 80 },
  { title: '耗时', key: 'durationMs', dataIndex: 'durationMs', width: 90 },
  { title: '操作', key: 'ops', width: 120 }
]
const { loading, subs, overview, deliveries, successRate, loadDeliveries, runTest, togglePause } = ctx
const filterStatus = ctx.filterStatus
const filterSub = ctx.filterSub
const filterEvent = ctx.filterEvent
const filterKeyword = ctx.filterKeyword
const statusTabs = [
  { key: '', label: '全部' }, { key: 'success', label: '已送达' },
  { key: 'pending', label: '重试中' }, { key: 'failed', label: '失败' },
  { key: 'exhausted', label: '已耗尽' }
]
const subOptions = computed(() => ctx.subs.value.map(s => ({ label: s.name, value: s.id })))
const eventOptions = computed(() => ctx.events.value.map(e => ({ label: EVENT_META[e]?.label || e, value: e })))

const eventLabel = ev => EVENT_META[ev]?.label || ev
const statusLabel = st => DELIVERY_STATUS[st]?.label || st
const toneOf = st => DELIVERY_STATUS[st]?.tone || SUB_STATUS[st]?.tone || 'gray'
const prettyUrl = u => (u || '').replace(/^https?:\/\//, '')
const goBack = () => router.push({ path: '/agents', query: { tab: 'agents', agentId: agentId.value, edit: 1 } })
const viewDeliveries = subId => {
  if (subId) filterSub.value = subId
  view.value = 'deliveries'
}
const openCreate = () => { editingSub.value = null; ctx.testResult.value = null; ctx.rotateResult.value = null; subDrawer.value = true }
const openEdit = sub => { editingSub.value = sub; ctx.testResult.value = null; ctx.rotateResult.value = null; subDrawer.value = true }
const closeSubDrawer = () => { subDrawer.value = false; editingSub.value = null }
const saveSub = (form, id) => ctx.saveSub(form, id)
const openDetail = id => ctx.openDetail(id)
const openRotate = sub => { rotating.value = sub; newSecret.value = '' }
const confirmRotate = async () => {
  if (!newSecret.value.trim()) { message.warning('请填写新密钥'); return }
  const r = await ctx.rotate(rotating.value.id, newSecret.value.trim())
  if (r) { rotating.value = null; newSecret.value = '' }
}
const confirmDelete = sub => {
  Modal.confirm({
    title: '删除这个回调订阅？',
    content: `「${sub.name}」删除后不再发送新事件，已投递记录仍保留可查。`,
    okText: '删除', cancelText: '取消',
    onOk: () => ctx.removeSub(sub)
  })
}

watch(() => route.params.id, id => { agentId.value = String(id || ''); ctx.load() })
onMounted(async () => {
  try {
    const r = await listAgents()
    if (r?.success) {
      const a = (r.data || []).find(x => x.id === agentId.value)
      if (a) agentName.value = a.name
    }
  } catch { /* 名称拿不到不阻塞主流程 */ }
  await ctx.load()
})
</script>

<style scoped>
.wh-page { min-height: 100%; }
.wh-head-main { min-width: 0; }
.wh-head-sub { margin-top: 4px; font-size: 11.5px; color: var(--app-text3); }
.wh-head-r { margin-left: auto; display: flex; align-items: center; gap: 8px; flex: none; }
/* a-spin 会包一层 .ant-spin-container，父级 flex gap 落不到实际内容块上，间距改挂在子块之间 */
.wh-body :deep(.ant-spin-container) > * + * { margin-top: 12px; }
.wh-stats { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px; flex: none; }
.wh-stat { display: flex; align-items: center; gap: 10px; background: var(--app-panel);
  border: 1px solid var(--app-border); border-radius: 10px; padding: 11px 13px; box-shadow: var(--app-shadow-sm); }
.wh-ic { width: 30px; height: 30px; border-radius: 8px; display: inline-flex; align-items: center;
  justify-content: center; flex: none; font-size: 15px; }
.wh-ic.blue { background: var(--app-accent-weak); color: var(--app-accent); }
.wh-ic.green { background: var(--app-ok-weak); color: var(--app-ok); }
.wh-ic.amber { background: var(--app-warn-weak); color: var(--app-warn); }
.wh-ic.red { background: var(--app-danger-weak); color: var(--app-danger); }
.wh-k { font-size: 11px; color: var(--app-text3); }
.wh-v { margin-top: 1px; font-size: 15px; font-weight: 600; color: var(--app-text); line-height: 1.3; }
.wh-v small { font-size: 11px; font-weight: 400; color: var(--app-text3); margin-left: 4px; }
.wh-card { background: var(--app-panel); border: 1px solid var(--app-border); border-radius: 12px;
  box-shadow: var(--app-shadow-sm); overflow: hidden; }
.wh-card-head { display: flex; align-items: center; gap: 8px; padding: 11px 14px; font-size: 12.5px; }
.wh-card-head b { color: var(--app-text); }
.wh-card-head span { font-size: 11px; color: var(--app-text3); }
.wh-card-head em { margin-left: auto; font-style: normal; font-size: 11px; color: var(--app-text3); }
.wh-full { flex: 1; min-height: 0; display: flex; flex-direction: column; }
.wh-recent { flex: 1; min-height: 260px; }
.wh-cell-name { font-size: 12.5px; color: var(--app-text); font-weight: 500; }
.wh-cell-url { max-width: 250px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
  font-family: var(--mono, ui-monospace, monospace); font-size: 10.5px; color: var(--app-text3); }
.wh-chips { display: flex; flex-wrap: wrap; gap: 4px; }
.wh-chip { display: inline-flex; align-items: center; height: 20px; padding: 0 7px; border-radius: 5px;
  background: var(--app-panel-2); border: 1px solid var(--app-border); font-size: 10.5px; color: var(--app-text2); white-space: nowrap; }
.wh-chip.blue { background: var(--app-accent-weak); border-color: var(--app-accent-border); color: var(--app-accent); }
.wh-badge { display: inline-flex; align-items: center; gap: 5px; height: 20px; padding: 0 7px; border-radius: 999px; font-size: 10.5px; white-space: nowrap; }
.wh-badge::before { content: ''; width: 5px; height: 5px; border-radius: 50%; background: currentColor; }
.wh-badge.ok { background: var(--app-ok-weak); color: var(--app-ok-text); }
.wh-badge.warn { background: var(--app-warn-weak); color: var(--app-warn-text); }
.wh-badge.bad { background: var(--app-danger-weak); color: var(--app-danger-text); }
.wh-tag { display: inline-flex; align-items: center; gap: 5px; height: 20px; padding: 0 7px; border-radius: 5px; font-size: 10.5px; white-space: nowrap; }
.wh-tag::before { content: ''; width: 5px; height: 5px; border-radius: 50%; background: currentColor; }
.wh-tag.ok { background: var(--app-ok-weak); color: var(--app-ok-text); }
.wh-tag.warn { background: var(--app-warn-weak); color: var(--app-warn-text); }
.wh-tag.bad { background: var(--app-danger-weak); color: var(--app-danger-text); }
.wh-tag.info { background: var(--app-info-weak); color: var(--app-accent); }
.wh-subline { display: block; margin-top: 2px; font-size: 10.5px; color: var(--app-text3); }
.wh-evt-name { font-size: 12px; color: var(--app-text); font-weight: 500; }
.wh-evt-name + code { margin-left: 6px; font-size: 10.5px; color: var(--app-text3); }
.wh-ops { display: flex; align-items: center; gap: 4px; white-space: nowrap; }
.wh-link { border: 0; background: transparent; color: var(--app-accent); font: inherit; font-size: 11.5px;
  cursor: pointer; padding: 0 4px; height: 24px; }
.wh-link:hover { text-decoration: underline; }
.wh-icon { width: 26px; height: 26px; border: 0; background: transparent; color: var(--app-text3);
  cursor: pointer; display: inline-flex; align-items: center; justify-content: center; }
.wh-more { margin-left: auto; border: 0; background: transparent; color: var(--app-accent); font: inherit;
  font-size: 11.5px; cursor: pointer; display: inline-flex; align-items: center; gap: 3px; }
.wh-empty { padding: 42px 20px; text-align: center; }
.wh-empty b { font-size: 13px; color: var(--app-text); }
.wh-empty p { margin: 6px auto 14px; font-size: 12px; color: var(--app-text3); }
.wh-empty > div { display: flex; justify-content: center; gap: 8px; }
.wh-empty-inline { padding: 30px; text-align: center; font-size: 12px; color: var(--app-text3); }
.wh-filters { display: flex; align-items: center; gap: 8px; padding: 10px 14px; border-bottom: 1px solid var(--app-border); flex-wrap: wrap; }
.wh-tabs { display: flex; border: 1px solid var(--app-border-strong); border-radius: 7px; overflow: hidden; background: var(--app-panel); }
.wh-tabs button { height: 28px; padding: 0 11px; border: 0; border-left: 1px solid var(--app-border);
  background: transparent; font: inherit; font-size: 11.5px; color: var(--app-text2); cursor: pointer; white-space: nowrap; }
.wh-tabs button:first-child { border-left: 0; }
.wh-tabs button.on { background: var(--app-accent); color: #fff; font-weight: 500; }
.wh-sp { flex: 1; }
.wh-pager { padding: 10px 14px; border-top: 1px solid var(--app-border); font-size: 11px; color: var(--app-text3); }
.wh-modal-tip { margin-bottom: 12px; font-size: 12px; line-height: 1.7; color: var(--app-text2); }
@media (max-width: 1100px) { .wh-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 768px) {
  .wh-page :deep(.ant-page-header), .wh-head-sub { display: none; }
  .wh-stats { grid-template-columns: 1fr; }
}
</style>
