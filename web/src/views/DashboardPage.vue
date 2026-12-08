<template>
  <div class="app-page">
    <div class="app-page-head">
      <h3 class="app-page-title">数据看板</h3>
      <span class="head-stat">问答质量、执行记录与知识回流闭环</span>
      <div class="head-acts">
        <span class="data-ts" :title="fmtTime(summary.dataThrough)">数据截至 {{ fmtClockLocal(summary.dataThrough) }}</span>
        <template v-if="tab === 'overview'">
          <a-segmented v-model:value="range" size="small" :options="rangeOptions" @change="onRangeChange" />
          <a-checkbox v-model:checked="compare">对比上期</a-checkbox>
          <a-dropdown :trigger="['click']">
            <button class="app-btn ghost small">视图</button>
            <template #overlay>
              <div class="view-menu">
                <div class="vm-title">已保存视图</div>
                <div v-if="!savedViews.length" class="vm-empty">还没有保存的视图</div>
                <div v-for="v in savedViews" :key="v.id" class="vm-row" @click="applyView(v)">
                  <span class="vm-name">{{ v.name }}</span>
                  <span class="vm-del" title="删除视图" @click.stop="removeView(v.id)">×</span>
                </div>
                <div class="vm-sep"></div>
                <div class="vm-row vm-save" @click="openSaveView">＋ 保存当前视图</div>
              </div>
            </template>
          </a-dropdown>
          <button class="app-btn ghost small" @click="layoutEdit = !layoutEdit">{{ layoutEdit ? '完成布局' : '布局' }}</button>
        </template>
        <a-checkbox v-model:checked="autoRefresh">自动刷新</a-checkbox>
        <button class="app-btn ghost small" @click="copyLink">复制链接</button>
        <button class="app-btn ghost small" @click="exportCsv">导出</button>
        <button class="app-btn ghost small" :disabled="overviewLoading" @click="reloadAll">刷新</button>
      </div>
    </div>

    <div class="app-page-body">
      <!-- 阈值预警横幅（P2）：只在真的越界时出现，可忽略本次 -->
      <div v-if="alerts.triggered && !alertsClosed" class="app-card alert-banner">
        <span class="alert-dot" />
        <div class="alert-main">
          <b>近 7 天有 {{ alerts.items.length }} 项指标越界</b>
          <span v-for="it in alerts.items" :key="it.key" class="alert-item" :class="it.level">{{ it.title }}</span>
        </div>
        <button class="app-link-btn" @click="goAlert">去处理</button>
        <button class="app-link-btn" @click="alertsClosed = true">忽略本次</button>
      </div>

      <a-tabs v-model:activeKey="tab" @change="onTabChange">
        <!-- ============================================================ 总览 ============================================================ -->
        <a-tab-pane key="overview" tab="总览">
          <DashboardOverview />
        </a-tab-pane>

        <!-- ============================================================ 执行记录 ============================================================ -->
        <a-tab-pane key="trace" tab="执行记录">
          <DashboardTrace />
        </a-tab-pane>

        <!-- ============================================================ 采样标注 ============================================================ -->
        <a-tab-pane key="pool">
          <template #tab>
            <span class="tab-label">采样标注<em v-if="counts.pool" class="tab-badge">{{ counts.pool }}</em></span>
          </template>
          <DashboardPool />
        </a-tab-pane>

        <!-- ============================================================ 费用与配额 ============================================================ -->
        <a-tab-pane key="cost" tab="费用与配额">
          <DashboardCost />
        </a-tab-pane>
      </a-tabs>

      <!-- ==================== 配额编辑 ==================== -->
      <a-modal v-model:open="quotaModal" :title="quotaForm.id ? '编辑配额' : '新建配额'" @ok="submitQuota">
        <a-form layout="vertical">
          <a-form-item v-if="superadmin && enterprise" label="归属租户" extra="平台级管理员可给任一租户设限；租户管理员固定为本租户">
            <a-select v-model:value="quotaForm.tenantId" :options="tenantOptions" style="width:100%" :disabled="!!quotaForm.id" />
          </a-form-item>
          <a-form-item label="作用域">
            <a-segmented v-model:value="quotaForm.scope" :options="quotaScopeOptions" @change="onQuotaScopeChange" />
          </a-form-item>
          <a-form-item v-if="quotaForm.scope === 'department'" label="部门">
            <a-select v-model:value="quotaForm.scopeId" :options="deptOptions" placeholder="选部门" style="width:100%" />
          </a-form-item>
          <a-form-item v-if="quotaForm.scope === 'user'" label="成员">
            <a-select v-model:value="quotaForm.scopeId" :options="memberOptions" placeholder="选成员" style="width:100%"
                      show-search option-filter-prop="label" />
          </a-form-item>
          <a-form-item label="周期">
            <a-segmented v-model:value="quotaForm.period" :options="[{ value: 'day', label: '按日' }, { value: 'month', label: '按月' }]" />
          </a-form-item>
          <a-form-item label="token 上限（0＝不按 token 限）">
            <a-input-number v-model:value="quotaForm.tokenLimit" :min="0" :step="100000" style="width:100%"
                            :formatter="v => (v || 0).toLocaleString('zh-CN')" :parser="v => v.replace(/[^0-9]/g, '')" />
          </a-form-item>
          <a-form-item label="费用上限（元，留空＝不按金额限）">
            <a-input-number v-model:value="quotaForm.costLimit" :min="0" :step="1" style="width:100%" />
            <div class="metric-sub">未配单价的模型不计金额（token 照算）。</div>
          </a-form-item>
          <a-form-item label="到额处理">
            <a-switch v-model:checked="quotaForm.enforce" checked-children="熔断" un-checked-children="只告警" />
          </a-form-item>
          <a-form-item label="备注（为什么设这条）">
            <a-input v-model:value="quotaForm.remark" :maxlength="200" placeholder="如：外部合作账号只给 200 万/月" />
          </a-form-item>
        </a-form>
      </a-modal>

      <!-- ==================== Trace 详情 ==================== -->
      <a-drawer v-model:open="detailDrawer" :title="detailTitle" width="560" destroy-on-close>
        <a-spin :spinning="detailLoading">
          <template v-if="detail">
            <template v-if="detail.kind === 'chat'">
              <div class="dt-block"><div class="dt-label">问题</div><pre class="dt-pre">{{ detail.log?.question }}</pre></div>
              <div class="dt-block"><div class="dt-label">回答摘要</div><pre class="dt-pre">{{ detail.log?.answerSummary }}</pre></div>
              <template v-if="detail.message">
                <div class="dt-block"><div class="dt-label">回答全文</div><pre class="dt-pre">{{ detail.message.content }}</pre></div>
                <div class="dt-block">
                  <div class="dt-label">引用来源（{{ (detail.message.sources || []).length }}）</div>
                  <div v-for="(s, i) in detail.message.sources" :key="i" class="dt-source">
                    <span class="dt-source-name">{{ s.title || s.docTitle || s.docId }}</span>
                    <span class="dt-meta">{{ s.knowledgeId ? '块 ' + s.knowledgeId.slice(0, 8) : '' }}</span>
                  </div>
                  <div v-if="!(detail.message.sources || []).length" class="dt-meta">无引用</div>
                </div>
                <div class="dt-block">
                  <div class="dt-label">工具调用（{{ (detail.message.toolCalls || []).length }}）· Token（{{ detail.message.tokens?.total || 0 }}）</div>
                  <div v-for="(t, i) in detail.message.toolCalls" :key="i" class="dt-tool">
                    <div class="dt-tool-head" @click="t._open = !t._open">
                      <span class="dt-tool-name">{{ t.label || t.name }}</span>
                      <span v-if="t.label && t.label !== t.name" class="dt-meta">{{ t.name }}</span>
                      <a-tag :color="toolStatusColor(t.status)">{{ toolStatusLabel(t.status) }}</a-tag>
                      <span v-if="t.elapsedMs != null" class="dt-meta">{{ t.elapsedMs }} ms</span>
                      <span class="dt-meta dt-tool-toggle">{{ t._open ? '收起' : '展开' }}</span>
                    </div>
                    <div v-if="t._open" class="dt-tool-body">
                      <div v-if="t.hint" class="dt-tool-hint">{{ t.hint }}</div>
                      <template v-if="toolArgFields(t).length">
                        <div class="dt-io-label">入参</div>
                        <div v-for="f in toolArgFields(t)" :key="f.key" class="dt-arg">
                          <div class="dt-arg-key">{{ f.key }}</div>
                          <pre class="dt-pre dt-arg-val">{{ toolArgText(t, f) }}</pre>
                          <a v-if="f.truncated" class="dt-arg-more" @click.stop="toggleArg(t, f.key)">
                            {{ toolArgOpen(t, f.key) ? '收起' : `展开全部（${f.total} 字）` }}
                          </a>
                        </div>
                      </template>
                      <template v-if="t.result">
                        <div class="dt-io-label">输出</div>
                        <pre class="dt-pre">{{ t.result }}</pre>
                      </template>
                    </div>
                  </div>
                  <div v-if="!(detail.message.toolCalls || []).length" class="dt-meta">本轮没有工具调用</div>
                </div>
              </template>
              <div v-else class="dt-block"><div class="dt-label">全过程</div><div class="dt-meta">该记录较早，只有摘要视图。</div></div>
              <div v-if="detail.feedback" class="dt-block">
                <div class="dt-label">用户反馈</div>
                <pre class="dt-pre">{{ detail.feedback.rating === 1 ? '👍 好评' : '👎 差评' }}{{ detail.feedback.text ? '：' + detail.feedback.text : '' }}</pre>
              </div>
              <div v-if="detail.sample" class="dt-block">
                <div class="dt-label">采样状态</div>
                <a-tag :color="detail.sample.status === 'pending' ? 'orange' : detail.sample.status === 'labeled' ? 'green' : 'default'">
                  {{ { pending: '待标注', labeled: '已回流', dismissed: '已忽略' }[detail.sample.status] }}
                </a-tag>
              </div>
            </template>
            <template v-else>
              <div class="dt-block">
                <div class="dt-label">运行信息</div>
                <div class="dt-kv"><span>工作流</span><b>{{ detail.workflowName }}</b></div>
                <div class="dt-kv"><span>状态</span><a-tag :color="wfStatusColor(detail.run?.status)">{{ wfStatusLabel(detail.run?.status) }}</a-tag></div>
                <div class="dt-kv"><span>触发</span>{{ { manual: '手动调试', api: 'API 触发', agent: '智能体对话' }[detail.run?.triggerType] || detail.run?.triggerType }}</div>
                <div class="dt-kv"><span>版本</span>{{ detail.run?.version != null ? 'v' + detail.run.version : '草稿' }}</div>
                <div class="dt-kv"><span>耗时</span>{{ detail.run?.durationMs != null ? detail.run.durationMs + ' ms' : '—' }}</div>
              </div>
              <div v-if="detail.run?.error" class="dt-block"><div class="dt-label">错误</div><pre class="dt-pre">{{ detail.run.error }}</pre></div>
              <div class="dt-block"><div class="dt-label">入参</div><pre class="dt-pre">{{ prettyJson(detail.run?.inputs) }}</pre></div>
              <div class="dt-block"><div class="dt-label">出参</div><pre class="dt-pre">{{ prettyJson(detail.run?.outputs) }}</pre></div>
              <div class="dt-block">
                <div class="dt-label">节点记录（{{ wfTraces.length }}）</div>
                <div v-for="(t, i) in wfTraces" :key="i" class="wf-trace" @click="t._open = !t._open">
                  <div class="wf-trace-head">
                    <a-tag :color="{ success: 'green', failed: 'red', waiting: 'orange' }[t.status] || 'red'">{{ t.status }}</a-tag>
                    <span class="wf-trace-name">{{ t.nodeId }}<span class="dt-meta">（{{ t.type }}）</span></span>
                    <span class="dt-meta">{{ t.elapsedMs != null ? t.elapsedMs + ' ms' : '' }}</span>
                    <span class="dt-meta" style="margin-left:auto">{{ t._open ? '收起' : '展开' }}</span>
                  </div>
                  <div v-if="t.error" class="wf-run-err">{{ t.error }}</div>
                  <pre v-if="t._open && (t.input || t.output)" class="dt-pre">{{ JSON.stringify({ input: t.input, output: t.output }, null, 2) }}</pre>
                </div>
              </div>
            </template>
          </template>
        </a-spin>
      </a-drawer>

      <!-- ==================== 标注回流 ==================== -->
      <a-modal v-model:open="labelModal" title="标注并回流评测集" ok-text="回流" cancel-text="取消"
               :confirm-loading="labelLoading" @ok="submitLabel">
        <div class="dt-block">
          <div class="dt-label">问题</div>
          <pre class="dt-pre">{{ labelRow?.question }}</pre>
        </div>
        <div class="dt-block">
          <div class="dt-label">回答摘要</div>
          <pre class="dt-pre">{{ labelRow?.answerSummary }}</pre>
        </div>
        <div class="dt-block" style="margin-bottom:12px">
          <div class="dt-label">期望命中的知识块（该轮实际命中的已预填，可增删）</div>
          <a-select v-model:value="labelKnowledgeIds" mode="tags" style="width: 100%" :open="false"
                    placeholder="知识块 ID（已按该轮命中预填）" :token-separators="[',', ' ']" />
        </div>
        <a-input v-model:value="labelNote" placeholder="备注（可选，如差评原因）" />
      </a-modal>

      <!-- ==================== 补知识块 / 入库 ==================== -->
      <a-modal v-model:open="addVisible" title="补知识块" ok-text="创建" cancel-text="取消"
               :confirm-loading="addLoading" @ok="submitAdd">
        <a-form layout="vertical">
          <a-form-item label="标题（默认取问题）">
            <a-input v-model:value="addForm.title" :maxlength="200" />
          </a-form-item>
          <a-form-item label="回答 / 知识内容（必填）">
            <a-textarea v-model:value="addForm.content" :rows="6" placeholder="把标准答案沉淀为知识块，下次同类问题即可命中" />
          </a-form-item>
          <a-form-item label="归属文档 ID（可选）">
            <a-input v-model:value="addForm.docId" placeholder="留空则作为独立知识块" />
          </a-form-item>
        </a-form>
      </a-modal>

      <!-- ==================== 保存视图 ==================== -->
      <a-modal v-model:open="viewModal" title="保存当前视图" ok-text="保存" cancel-text="取消" @ok="saveView">
        <a-input v-model:value="viewName" :maxlength="24" placeholder="如：每周一质量巡检" @press-enter="saveView" />
        <div class="modal-hint">保存时间范围、页签、执行记录筛选与采样状态；下次可从页头「视图」一键恢复。</div>
      </a-modal>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount, watch, nextTick, h, provide } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { writeClipboard } from '../utils/clipboard'
// ECharts 统一走完整包（与聊天正文同一个模块实例，避免 dev 下多份内部模块重复注册）
import * as echarts from 'echarts'
import { themeState } from '../utils/theme'
import { isSuperadminSync, profileSync } from '../utils/auth'
import {
  getAnalytics, getDashboardActions, getDashboardAlerts, getTraceOverview,
  createKnowledge, addEvalCase, getEvalLastReport, runEvalAutoCheck,
  listTraces, getChatTrace, getWorkflowTrace, listTracePool, labelTraceSample, dismissTraceSample,
  runTraceSampling, getTraceStats,
  getUsageCost, listQuotas, saveQuota, deleteQuota, listDepartments, listUsers, listTenants
} from '../api'
import { fmtClock } from '../utils/format'
import { downloadBlob } from '../utils/download'
import {
  accentColor, fmtInt, deltaText, deltaClass, sparkOf, fmtAgo, fmtCost, fmtTokensCompact, clockLocal
} from './dashboard/dashboardFormat'
import { createChartRenderer } from './dashboard/dashboardCharts'
import { useTraceDomain } from './dashboard/useTraceDomain'
import { usePoolDomain } from './dashboard/usePoolDomain'
import { useCostDomain } from './dashboard/useCostDomain'
import { buildDashCtx } from './dashboard/dashCtx'
import { useOverviewDomain } from './dashboard/useOverviewDomain'
import DashboardOverview from './dashboard/DashboardOverview.vue'
import DashboardTrace from './dashboard/DashboardTrace.vue'
import DashboardPool from './dashboard/DashboardPool.vue'
import DashboardCost from './dashboard/DashboardCost.vue'

// ==================================================================================================
// 全局：时间范围 / 页签 / 自动刷新 / 视图
// ==================================================================================================
const DASH_TABS = ['overview', 'trace', 'pool', 'cost']
const route = useRoute()
const router = useRouter()
const tab = ref(DASH_TABS.includes(route.query.tab) ? route.query.tab : 'overview')
const range = ref(30)
const compare = ref(true)
const autoRefresh = ref(true)
const alertsClosed = ref(false)
const rangeOptions = [
  { value: 7, label: '近 7 天' }, { value: 30, label: '近 30 天' },
  { value: 90, label: '近 90 天' }, { value: 0, label: '全部' }
]
const rangeLabel = computed(() => rangeOptions.find(o => o.value === range.value)?.label || `近 ${range.value} 天`)

// ---------- 总览卡片顺序（P2：随「保存视图」一并保存） ----------
const LAYOUT_KEY = 'wenqu.dashboard.layout.v1'
const DEFAULT_ORDER = ['kpi', 'charts', 'tops', 'checkup', 'actions']
const layoutEdit = ref(false)
const blockOrder = ref(loadLayout())
function normalizeOrder(v) {
  if (!Array.isArray(v)) return [...DEFAULT_ORDER]
  const out = v.filter(k => DEFAULT_ORDER.includes(k))
  DEFAULT_ORDER.forEach(k => { if (!out.includes(k)) out.push(k) })
  return out
}
function loadLayout() {
  try { return normalizeOrder(JSON.parse(localStorage.getItem(LAYOUT_KEY) || '[]')) } catch (e) { return [...DEFAULT_ORDER] }
}
function persistLayout() {
  try { localStorage.setItem(LAYOUT_KEY, JSON.stringify(blockOrder.value)) } catch (e) { /* 隐私模式忽略 */ }
}
const orderOf = key => blockOrder.value.indexOf(key)
function moveBlock(key, dir) {
  const i = blockOrder.value.indexOf(key)
  const j = i + dir
  if (i < 0 || j < 0 || j >= blockOrder.value.length) return
  const arr = [...blockOrder.value]
  ;[arr[i], arr[j]] = [arr[j], arr[i]]
  blockOrder.value = arr
  persistLayout()
  nextTick(renderCharts)
}
function resetLayout() {
  blockOrder.value = [...DEFAULT_ORDER]
  persistLayout()
  nextTick(renderCharts)
}

const summary = ref({})
const actionsData = ref({ counts: {}, rows: [] })
const alerts = ref({ triggered: false, items: [] })
const overviewLoading = ref(false)
const fb = computed(() => summary.value.feedback || {})
const counts = computed(() => actionsData.value.counts || {})
const { health, healthDelta, metrics } = useOverviewDomain({ summary, compare, fb })

/** 健康度档位色（深色主题各一档） */
const healthColor = computed(() => {
  const dark = themeState.value === 'dark'
  return health.value.status === 'good' ? (dark ? '#67b978' : '#3b8f4e')
    : health.value.status === 'warn' ? (dark ? '#d9a03f' : '#c77c14')
    : health.value.status === 'bad' ? (dark ? '#e07a5a' : '#d4552e')
    : (dark ? '#5f6570' : '#c9ced6')
})
const healthPill = computed(() => ({ good: 'ok', warn: 'warn', bad: 'err', empty: 'muted' }[health.value.status] || 'muted'))
const healthText = computed(() => ({ good: '良好', warn: '需关注', bad: '风险', empty: '暂无数据' }[health.value.status] || '—'))

// 命中构成 / 满意度
const noHitCount = computed(() => Math.round(Number(summary.value.total || 0) * Number(summary.value.noHitRate || 0) / 100))
const citedCount = computed(() => Math.max(0, Number(summary.value.total || 0) - noHitCount.value))
const citationPct = computed(() => Number(summary.value.citationRate || 0).toFixed(1))
const topMax = computed(() => Math.max(1, ...(summary.value.topQuestions || []).map(q => Number(q.count) || 0)))
const noHitMax = computed(() => Math.max(1, ...(summary.value.noHitQuestions || []).map(q => Number(q.count) || 0)))
const barWidth = (v, max) => Math.max(3, Math.round((Number(v) || 0) / max * 100)) + '%'

// 待办队列
const aqFilter = ref('all')
const aqChips = computed(() => [
  { key: 'all', label: '全部', count: counts.value.total || 0 },
  { key: 'bad', label: '差评', count: counts.value.bad || 0 },
  { key: 'gap', label: '知识缺口', count: counts.value.gap || 0 },
  { key: 'pool', label: '待标注', count: counts.value.pool || 0 }
])
const filteredActions = computed(() => {
  const rows = actionsData.value.rows || []
  return aqFilter.value === 'all' ? rows : rows.filter(r => r.type === aqFilter.value)
})
const closedPct = computed(() => {
  const closed = Number(counts.value.closedThisWeek || 0)
  const total = closed + Number(counts.value.total || 0)
  return total ? Math.round(closed / total * 100) : 0
})
const srcLabel = t => ({ bad: '差评', gap: '缺口', pool: '待标注' }[t] || t)
const srcClass = s => ({ bad: 'bad', nohit: 'gap', random: 'pool' }[s] || 'pool')
const srcText = s => ({ bad: '差评', nohit: '无引用', random: '随机' }[s] || s)

// 体检
const checkup = ref(null)
const checkupOpen = ref(false)
const checkLoading = ref(false)
const checkupLabel = computed(() => ({
  ok: '正常', decline: '下滑', empty: '待评估集', error: '执行异常'
}[checkup.value?.status] || '未体检'))
const checkupDot = computed(() => ({
  ok: 'ok', decline: 'err', empty: 'warn', error: 'err'
}[checkup.value?.status] || 'muted'))
const checkMetrics = computed(() => {
  const m = checkup.value?.metrics
  const d = checkup.value?.deltaPct || {}
  if (!m || typeof m !== 'object') return []
  return Object.entries(m).map(([name, v]) => {
    const num = Number(v)
    const isMrr = name === 'MRR'
    return {
      name: isMrr ? name : name + (name.startsWith('recall') ? `（前${name.replace('recall@', '')}名命中率）` : '（命中率）'),
      short: isMrr ? 'MRR' : name.startsWith('recall') ? `recall@${name.replace('recall@', '')}` : name,
      // MRR 是 0~1 的排序质量分，不是比率：乘 100 会读成 71%，与本意不符
      value: isMrr ? num.toFixed(2) : (num * 100).toFixed(1) + '%',
      delta: d[name] === undefined ? null : Number(d[name])
    }
  })
})
const checkCols = [
  { title: '指标', dataIndex: 'name', key: 'name', width: 220 },
  { title: '本期', dataIndex: 'value', key: 'value', width: 100 },
  { title: '较上期', key: 'delta', width: 110, customRender: ({ record }) => {
    if (record.delta === null || record.delta === undefined) return '—'
    const v = Number(record.delta)
    const color = v < -0.01 ? 'var(--app-danger)' : (v > 0.01 ? 'var(--app-ok)' : 'var(--app-text3)')
    return h('span', { style: { color } }, (v > 0 ? '▲ +' : v < 0 ? '▼ ' : '') + v.toFixed(1) + '%')
  } },
  { title: '评价', key: 'note', width: 90, customRender: ({ record }) => {
    if (record.delta === null || record.delta === undefined) return '—'
    const v = Number(record.delta)
    return h('span', { style: { color: v < 0 ? 'var(--app-danger)' : 'var(--app-ok)', fontSize: 12 } }, v < 0 ? '下滑' : (v > 0 ? '提升' : '持平'))
  } }
]
const paramsDriftText = computed(() => {
  const d = checkup.value?.paramsDrift
  if (!d || !d.length) return '线上检索参数已改动，本期数字与新参数不可比；点「立即体检」按当前参数重测一次'
  return '已改动：' + d.join('；') + '。点「立即体检」按当前参数重测一次'
})
const doAutoCheck = async () => {
  checkLoading.value = true
  try {
    const r = await runEvalAutoCheck()
    if (r.success) {
      checkup.value = r.data || null
      if (checkup.value?.status === 'decline') message.warning('体检完成：检测到检索质量下滑')
      else message.success('体检完成')
      loadOverview()
    } else message.error(r.msg || '体检失败')
  } catch (e) { message.error(e.message || '体检失败') }
  finally { checkLoading.value = false }
}

// ==================================================================================================
// 数据加载：总览
// ==================================================================================================
const loadOverview = async (silent = false) => {
  if (!silent) overviewLoading.value = true
  try {
    const [a, b, c] = await Promise.all([
      getAnalytics(range.value),
      getDashboardActions(range.value),
      getDashboardAlerts()
    ])
    if (a && a.success) summary.value = a.data || {}
    else if (a) message.error(a.msg || '看板加载失败')
    if (b && b.success) actionsData.value = b.data || { counts: {}, rows: [] }
    // 告警每次都随总览刷新：看板可能长时间开着，阈值越界不能等到下次整页刷新才出现
    if (c && c.success) alerts.value = c.data || { triggered: false, items: [] }
    await nextTick()
    renderCharts()
  } catch (e) {
    message.error('看板加载失败: ' + (e.message || ''))
  } finally {
    if (!silent) overviewLoading.value = false
  }
}

const onRangeChange = () => {
  loadOverview()
}

const goAlert = () => {
  tab.value = 'overview'
  aqFilter.value = 'all'
  nextTick(() => document.querySelector('.aq-chips')?.scrollIntoView({ behavior: 'smooth', block: 'center' }))
}

// ==================================================================================================
// 执行记录（域实现见 ./dashboard/useTraceDomain.js）
// ==================================================================================================
const {
  traceKind, traceDays, traceHasCitation, traceRating, traceKeyword, drillKeyword,
  traceRows, traceLoading, traceTotal, traceOverview,
  traceDaysLabel, traceCards, traceCols, tracePagination, durWidth,
  loadTraces, loadTraceOverview, onTraceTableChange, onTraceDaysChange,
  drill: drillTrace, clearDrill, showBadTraces: showBadTracesRaw,
  detailDrawer, detailLoading, detail, detailTitle, wfTraces, openTraceDetail,
  wfStatusLabel, wfStatusColor, prettyJson,
  toolStatusLabel, toolStatusColor, toolArgFields, toolArgOpen, toggleArg, toolArgText
} = useTraceDomain({ api: { listTraces, getTraceOverview, getChatTrace, getWorkflowTrace }, router, route, message, renderCharts })

const drill = q => drillTrace(q, range.value, k => { tab.value = k })
const showBadTraces = () => showBadTracesRaw(range.value, k => { tab.value = k })

// ==================================================================================================
// 采样标注（域实现见 ./dashboard/usePoolDomain.js）
// ==================================================================================================
const {
  poolStats, poolStatus, poolRows, poolLoading, poolPage, poolTotal, POOL_SIZE, sampling, funnel,
  loadPoolStats, loadPool, doSample,
  labelModal, labelLoading, labelRow, labelKnowledgeIds, labelNote, openLabel, submitLabel, doDismiss
} = usePoolDomain({
  api: { getTraceStats, listTracePool, runTraceSampling, getChatTrace, labelTraceSample, dismissTraceSample },
  message,
  refreshOverview: () => loadOverview()
})

// ==================================================================================================
// 费用与配额（域实现见 ./dashboard/useCostDomain.js）
// ==================================================================================================
const {
  costRange, costLoading, cost, quotas, quotaLoading, quotaModal, quotaForm, quotaScopeOptions,
  deptOptions, memberOptions, tenantOptions, superadmin, enterprise, costRangeLabel, costPager,
  costUserCols, costDeptCols, costTenantCols, costModelCols,
  modelRows, modelTotalCost, modelTotalTokens, modelUsesCost, modelPct, userBarWidth,
  budgetRows, unpricedAll, UNPRICED_SHOWN, unpricedList, shownUnpriced, quotaCols,
  loadCost, loadQuotas, openQuota, onQuotaScopeChange, submitQuota, removeQuota
} = useCostDomain({
  api: { getUsageCost, listQuotas, saveQuota, deleteQuota, listDepartments, listUsers, listTenants },
  message,
  renderCharts
})

/** 按模型的调色板（深色主题各一档，序号取模） */
const modelColor = i => {
  const dark = themeState.value === 'dark'
  const pal = dark
    ? ['#6b9df0', '#67b978', '#e09a5f', '#a98ef0', '#5fc4bb']
    : ['#2e6be6', '#3b8f4e', '#e0a44a', '#8e6fe0', '#2aa198']
  return pal[i % pal.length]
}

// ==================================================================================================
// 待办动作：加入评估集 / 补知识块 / 入库
// ==================================================================================================
const evalAdding = ref('')
const addToEval = async record => {
  evalAdding.value = record.messageId
  try {
    const r = await addEvalCase(record.question, record.knowledgeIds || [])
    if (r.success) {
      if (r.data?.added) message.success('已加入评估集')
      else message.info(r.data?.reason || '评估集已存在相同问题')
      loadOverview()
    } else message.error(r.msg || '加入失败')
  } catch (e) { message.error(e.message || '加入失败') }
  finally { evalAdding.value = '' }
}

const addVisible = ref(false)
const addLoading = ref(false)
const addForm = ref({ title: '', content: '', docId: '' })
const openAdd = record => {
  addForm.value = {
    title: record.question || '',
    content: record.answer || '',
    docId: record.docId || ''
  }
  addVisible.value = true
}
const submitAdd = async () => {
  const f = addForm.value
  if (!f.content.trim()) { message.warning('请填写回答内容'); return }
  addLoading.value = true
  try {
    const r = await createKnowledge(f.title, f.content.trim(), f.docId.trim() || null)
    if (r.success) {
      message.success('知识块已创建')
      addVisible.value = false
      loadOverview()
    } else message.error(r.msg || '创建失败')
  } catch (e) { message.error(e.message || '创建失败') }
  finally { addLoading.value = false }
}

// ==================================================================================================
// P2：保存视图（localStorage，按浏览器保存）
// ==================================================================================================
const VIEW_KEY = 'wenqu.dashboard.views.v1'
const savedViews = ref(loadViews())
const viewModal = ref(false)
const viewName = ref('')
function loadViews() {
  try { return JSON.parse(localStorage.getItem(VIEW_KEY) || '[]') } catch (e) { return [] }
}
function persistViews() {
  try { localStorage.setItem(VIEW_KEY, JSON.stringify(savedViews.value)) } catch (e) { /* 隐私模式忽略 */ }
}
function openSaveView() {
  viewName.value = ''
  viewModal.value = true
}
function saveView() {
  const name = viewName.value.trim()
  if (!name) { message.warning('给视图起个名字'); return }
  savedViews.value.push({
    id: Date.now() + '',
    name,
    state: {
      range: range.value, tab: tab.value, layout: [...blockOrder.value],
      traceKind: traceKind.value, traceDays: traceDays.value,
      traceHasCitation: traceHasCitation.value, traceRating: traceRating.value,
      traceKeyword: traceKeyword.value, poolStatus: poolStatus.value
    }
  })
  persistViews()
  viewModal.value = false
  message.success('视图已保存')
}
function applyView(v) {
  const s = v.state || {}
  if (s.layout) {
    blockOrder.value = normalizeOrder(s.layout)
    persistLayout()
    nextTick(renderCharts)
  }
  if (s.range !== undefined) range.value = s.range
  if (s.tab) tab.value = s.tab
  if (s.traceKind) traceKind.value = s.traceKind
  if (s.traceDays !== undefined) traceDays.value = s.traceDays
  traceHasCitation.value = s.traceHasCitation ?? null
  traceRating.value = s.traceRating ?? null
  traceKeyword.value = s.traceKeyword || ''
  if (s.poolStatus) poolStatus.value = s.poolStatus
  loadOverview()
  if (tab.value === 'trace') { loadTraceOverview(); loadTraces() }
  if (tab.value === 'pool') { loadPoolStats(); loadPool() }
  if (tab.value === 'cost') { loadCost(); loadQuotas() }
  message.success('已切换到视图「' + v.name + '」')
}
function removeView(id) {
  savedViews.value = savedViews.value.filter(v => v.id !== id)
  persistViews()
}

// ==================================================================================================
// 链接分享：把当前页签 / 时间范围 / 筛选态带进 query，打开链接即恢复同一视图
// ==================================================================================================
const copyLink = async () => {
  const q = new URLSearchParams()
  // 同 onTabChange：分享出去的链接必须自带 view=dashboard，否则打开落在「质量」首 Tab
  q.set('view', 'dashboard')
  q.set('tab', tab.value)
  q.set('range', String(range.value))
  if (drillKeyword.value) q.set('q', drillKeyword.value)
  if (tab.value === 'trace') {
    q.set('traceKind', traceKind.value)
    q.set('traceDays', String(traceDays.value))
    if (traceHasCitation.value != null) q.set('traceHasCitation', String(traceHasCitation.value))
    if (traceRating.value != null) q.set('traceRating', String(traceRating.value))
    if (traceKeyword.value) q.set('traceKeyword', traceKeyword.value)
  }
  if (tab.value === 'pool') q.set('poolStatus', poolStatus.value)
  if (tab.value === 'cost') q.set('costRange', String(costRange.value))
  const url = `${location.origin}${location.pathname}?${q.toString()}`
  if (await writeClipboard(url)) message.success('链接已复制（含当前筛选）')
  else message.info(url)
}

function applyQueryState() {
  const q = route.query
  const r = Number(q.range)
  if ([0, 7, 30, 90].includes(r)) range.value = r
  if (q.traceKind === 'workflow' || q.traceKind === 'chat') traceKind.value = q.traceKind
  const td = Number(q.traceDays)
  if ([0, 1, 7, 30, 90].includes(td)) traceDays.value = td
  if (q.traceHasCitation !== undefined && q.traceHasCitation !== '') traceHasCitation.value = Number(q.traceHasCitation)
  if (q.traceRating !== undefined && q.traceRating !== '') traceRating.value = Number(q.traceRating)
  if (q.traceKeyword) traceKeyword.value = String(q.traceKeyword)
  if (q.poolStatus) poolStatus.value = String(q.poolStatus)
  const cr = Number(q.costRange)
  if (cr === 7 || cr === 30) costRange.value = cr
  if (q.q) drillKeyword.value = String(q.q)
}

// ==================================================================================================
// 导出 CSV（当前页签、当前筛选态）
// ==================================================================================================
const exportCsv = () => {
  let rows = []
  let filename = 'dashboard'
  if (tab.value === 'overview') {
    filename = '看板总览'
    rows = metrics.value.map(m => ({ 指标: m.label, 数值: m.value + m.unit, 较上期: compare.value ? m.deltaText : '', 说明: m.hint }))
    ;(summary.value.topQuestions || []).forEach((q, i) => rows.push({ 指标: `热门问题 TOP${i + 1}`, 数值: q.count, 较上期: '', 说明: q.question }))
    ;(summary.value.noHitQuestions || []).forEach((q, i) => rows.push({ 指标: `无命中 TOP${i + 1}`, 数值: q.count, 较上期: '', 说明: q.question }))
    ;(actionsData.value.rows || []).forEach(r => rows.push({ 指标: srcLabel(r.type) + '待办', 数值: '', 较上期: '', 说明: r.question }))
  } else if (tab.value === 'trace') {
    filename = '执行记录'
    rows = traceRows.value.map(r => ({
      时间: fmtTime(r.time), 类型: r.kind === 'workflow' ? '工作流' : '对话',
      智能体: r.agentName || '全局', 标题: r.title || r.question || '', 状态: r.kind === 'workflow' ? wfStatusLabel(r.status) : (r.hasCitation ? '有引用' : '无引用'),
      命中: r.hitDocCount ?? '', 耗时ms: r.elapsedMs ?? '', 评分: r.rating === 1 ? '好评' : r.rating === 0 ? '差评' : ''
    }))
  } else if (tab.value === 'pool') {
    filename = '采样标注'
    rows = poolRows.value.map(r => ({
      入池时间: fmtTime(r.createdAt), 来源: srcText(r.source), 状态: r.status,
      问题: r.question || '', 回答摘要: r.answerSummary || '', 备注: r.note || ''
    }))
  } else {
    filename = '费用与配额'
    rows = (cost.value.byUser || []).map(r => ({
      用户: r.name, 输入tokens: r.promptTokens, 输出tokens: r.completionTokens, 费用: r.cost ?? '未计价'
    }))
  }
  if (!rows.length) { message.info('当前没有可导出的数据'); return }
  const headers = Object.keys(rows[0])
  const escape = v => `"${String(v == null ? '' : v).replace(/"/g, '""')}"`
  const csv = '\ufeff' + headers.join(',') + '\n' + rows.map(r => headers.map(k => escape(r[k])).join(',')).join('\n')
  downloadBlob(csv, `${filename}-${new Date().toISOString().slice(0, 10)}.csv`, 'text/csv;charset=utf-8')
  message.success('已导出当前视图')
}

// ==================================================================================================
// 图表（渲染细节见 ./dashboard/dashboardCharts.js）
// ==================================================================================================
const trendEl = ref(null)
const donutEl = ref(null)
const traceEl = ref(null)
const costEl = ref(null)
const modelEl = ref(null)
const charts = new Map()
const chartRenderer = createChartRenderer({ charts, isDark: () => themeState.value === 'dark' })

function renderCharts() {
  chartRenderer.renderTrend(trendEl.value, summary.value.trend || [])
  chartRenderer.renderDonut(donutEl.value, {
    total: summary.value.total, noHit: noHitCount.value, rangeLabel: rangeLabel.value, fmtInt
  })
  chartRenderer.renderTrace(traceEl.value, traceOverview.value.trend || [])
  chartRenderer.renderCost(costEl.value, cost.value.trend || [])
  chartRenderer.renderModelDonut(modelEl.value, {
    rows: modelRows.value, usesCost: modelUsesCost.value, totalCost: cost.value.total,
    totalTokens: modelTotalTokens.value, rangeLabel: costRangeLabel.value, fmtCost, fmtTokensCompact,
    colorOf: modelColor
  })
}
const onResize = () => chartRenderer.resizeAll()
watch(themeState, () => { nextTick(renderCharts) })

// ==================================================================================================
// 页签 / 自动刷新 / 生命周期
// ==================================================================================================
const onTabChange = key => {
  // 合并进「质量」页后本页由 ?view=dashboard 定位：只写 ?tab= 会把 view 冲掉，
  // QualityPage 的 syncFromRoute 立刻回落到第一个可见 Tab（检索评估），看板整页消失
  router.replace({ query: { ...route.query, tab: key } })
  if (key === 'trace') { loadTraceOverview(); loadTraces() }
  if (key === 'pool') { loadPoolStats(); loadPool() }
  if (key === 'cost') { loadCost(); loadQuotas() }
  nextTick(renderCharts)
}

let autoTimer = null
function applyAutoRefresh() {
  if (autoTimer) { clearInterval(autoTimer); autoTimer = null }
  if (!autoRefresh.value) return
  autoTimer = setInterval(() => {
    // 自动刷新不铺整页 loading（方案要求「刷新不闪整页」）；手动刷新仍显示 loading
    loadOverview(true)
    if (tab.value === 'trace') { loadTraceOverview(); loadTraces() }
    if (tab.value === 'pool') { loadPoolStats(); loadPool() }
    if (tab.value === 'cost') { loadCost(); loadQuotas() }
  }, 5 * 60 * 1000)
}
watch(autoRefresh, applyAutoRefresh)

watch(() => route.query.tab, v => {
  if (DASH_TABS.includes(v) && v !== tab.value) {
    tab.value = v
    onTabChange(v)
  }
})

const reloadAll = () => {
  loadOverview()
  loadTraceOverview()
  loadTraces()
  loadPoolStats()
  loadPool()
  loadCost()
  loadQuotas()
  getEvalLastReport().then(r => { if (r && r.success) checkup.value = r.data || null }).catch(() => {})
}

onMounted(async () => {
  window.addEventListener('resize', onResize)
  applyQueryState()
  getEvalLastReport().then(r => { if (r && r.success) checkup.value = r.data || null }).catch(() => {})
  await loadOverview()
  loadTraceOverview()
  loadTraces()
  loadPoolStats()
  loadPool()
  loadCost()
  loadQuotas()
  applyAutoRefresh()
  if (route.query.q) {
    drill(String(route.query.q))
  } else if (tab.value === 'trace') {
    loadTraceOverview()
    loadTraces()
  } else if (tab.value === 'pool') {
    loadPoolStats()
    loadPool()
  } else if (tab.value === 'cost') {
    loadCost()
    loadQuotas()
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  if (autoTimer) clearInterval(autoTimer)
  chartRenderer.disposeAll()
})

// ==================================================================================================
// 格式化（共享实现见 ./dashboard/dashboardFormat.js）
// ==================================================================================================
// 看板时间口径：当天只显示时分（表头「数据截至 14:32」更紧凑），跨天给完整日期。
// 两者都基于 utils 的 fmtClock（原始串截断，不做时区换算），今天分支另走 slice。
const fmtClockLocal = t => clockLocal(t, fmtClock)
const fmtTime = t => fmtClockLocal(t)

// ==================================================================================================
// 页签子组件上下文（装配表见 ./dashboard/dashCtx.js）
// ==================================================================================================
provide('dashCtx', buildDashCtx({
  // 总览
  alerts, alertsClosed, layoutEdit, blockOrder, orderOf, moveBlock, resetLayout,
  rangeLabel, compare, summary, health, healthColor, healthPill, healthText, healthDelta,
  checkupLabel, metrics, fb, citedCount, noHitCount, citationPct, topMax, noHitMax, barWidth,
  fmtInt, // fmtTime / fmtAgo 在采样标注段统一交付（两页签共用，对象字面量键不可重复）
  counts, aqChips, aqFilter, filteredActions, closedPct, srcLabel, checkup, checkupOpen,
  checkLoading, checkupDot, checkMetrics, checkCols, paramsDriftText, doAutoCheck,
  overviewLoading, goAlert, drill, showBadTraces, openAdd, openLabel, doDismiss, addToEval,
  // 总览的两个图表容器：模板 ref 在 Overview 子组件里，只有把 ref 本身交下去才落得到这里
  trendEl, donutEl,
  // 执行记录
  traceCards, traceKind, traceDays, traceDaysLabel, traceHasCitation, traceRating,
  traceKeyword, drillKeyword, clearDrill, traceRows, traceCols, traceLoading,
  tracePagination, onTraceTableChange, onTraceDaysChange, loadTraces, durWidth,
  openTraceDetail, wfStatusLabel, wfStatusColor, traceEl,
  // 采样标注
  sampling, doSample, funnel, poolStats, fmtTime, poolStatus, loadPool,
  poolRows, srcClass, srcText, fmtAgo, poolPage, poolTotal, POOL_SIZE,
  // 费用与配额
  costRange, loadCost, costRangeLabel, cost, budgetRows, openQuota, fmtTokensCompact,
  costEl, modelEl, modelRows, modelColor, modelPct, fmtCost, userBarWidth, quotas,
  quotaCols, quotaLoading, removeQuota, unpricedList, UNPRICED_SHOWN, shownUnpriced,
  unpricedAll, costTenantCols, costUserCols, costModelCols, costDeptCols, costPager
}))

</script>

<style scoped src="./dashboard/DashboardPage.css"></style>
