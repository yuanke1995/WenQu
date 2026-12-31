<template>
  <div class="app-page">
    <div class="app-page-head">
      <h1 class="app-page-title">{{ view === 'denials' ? '429 拒绝详情' : '配额与限流' }}</h1>
      <span class="head-count">当前租户：<b>{{ tenantId || '—' }}</b></span>
      <span v-if="!superadmin" class="app-pill info">租户管理员视角</span>
      <div class="quota-head-actions">
        <button v-if="view === 'denials'" class="app-btn ghost" type="button" @click="view = 'overview'">
          ← 返回总览
        </button>
        <a-input v-if="superadmin" v-model:value="tenantInput" size="small" allow-clear
                 placeholder="租户 ID（留空=本租户）" class="quota-tenant-input" @press-enter="reload" />
        <button class="app-btn ghost" type="button" :disabled="loading" @click="reload">
          {{ loading ? '加载中…' : '刷新' }}
        </button>
        <button class="app-btn" type="button" :disabled="loading && !overview" @click="openCreate">
          <plus-outlined /> 新建覆盖
        </button>
      </div>
    </div>

    <div class="app-page-body">
      <!-- ==================== 429 拒绝详情页（效果稿 ⑤） ==================== -->
      <template v-if="view === 'denials'">
        <div v-if="denyError && !denyOverview" class="quota-error" role="alert">
          <div class="quota-error-title">429 拒绝详情加载失败</div>
          <div class="quota-error-msg">{{ denyError }}</div>
          <button class="app-btn" type="button" @click="loadDenyDetail">重试</button>
        </div>
        <div v-else-if="denyLoading && !denyOverview" class="quota-skeleton" aria-busy="true">
          <a-skeleton active :paragraph="{ rows: 4 }" />
        </div>
        <template v-else>
          <div class="quota-kpis quota-kpis--3">
            <div class="quota-kpi">
              <span class="k">近 7 天拒绝</span>
              <b>{{ denyOverview?.total ?? 0 }}</b>
            </div>
            <div class="quota-kpi">
              <span class="k">今日拒绝</span>
              <b>{{ denyOverview?.today ?? 0 }}</b>
              <span class="quota-sub">
                <template v-if="denyOverview?.todayTopDimension">其中 {{ dimLabel(denyOverview.todayTopDimension) }}</template>
                <template v-else>今日暂无拒绝</template>
              </span>
            </div>
            <div class="quota-kpi">
              <span class="k">受影响主体</span>
              <b>{{ denyOverview?.affectedSubjects ?? 0 }}</b>
              <span class="quota-sub">
                <template v-if="denyOverview?.topSubjectName">最多：{{ denyOverview.topSubjectName }} {{ denyOverview.topSubjectCalls }}</template>
                <template v-else>暂无 Key 来源拒绝</template>
              </span>
            </div>
          </div>

          <div class="quota-role-banner" role="note">
            拒绝记录来自 v1 调用台账（429 按维度归因）；内部端点 429 以结构化日志为准。点「调整额度」可带主体与维度直达覆盖弹窗。
          </div>

          <div class="quota-toolbar">
            <div class="quota-chips" role="tablist" aria-label="按维度筛选 429 拒绝">
              <button type="button" role="tab" :aria-selected="denyDimFilter === 'all'"
                      :class="['quota-chip', { on: denyDimFilter === 'all' }]" @click="denyDimFilter = 'all'">全部</button>
              <button v-for="d in denyDims" :key="d" type="button" role="tab"
                      :aria-selected="denyDimFilter === d"
                      :class="['quota-chip', { on: denyDimFilter === d }]" @click="denyDimFilter = d">
                {{ dimLabel(d) }}
              </button>
            </div>
            <a-input v-model:value="denyKeyword" size="small" allow-clear
                     placeholder="搜索主体 / 端点" class="quota-search" />
          </div>

          <a-table :data-source="filteredDenials" :columns="denyDetailColumns" :pagination="false" size="small"
                   :loading="denyLoading" row-key="rowKey" :scroll="{ x: 900 }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'day'">{{ record.day }}</template>
              <template v-else-if="column.key === 'key'">
                <b>{{ record.apiKeyName }}</b>
                <div class="quota-sub">{{ record.apiKeyId || '非 Key 来源' }}</div>
              </template>
              <template v-else-if="column.key === 'dim'">
                <b>{{ dimLabel(reasonDim(record.reason)) }}</b>
                <div class="quota-sub"><code class="quota-mono">{{ reasonDim(record.reason) }}</code></div>
              </template>
              <template v-else-if="column.key === 'endpoint'">
                <code class="quota-mono">{{ record.endpoint }}</code>
              </template>
              <template v-else-if="column.key === 'reason'">
                <code class="quota-mono">{{ record.reason }}</code>
              </template>
              <template v-else-if="column.key === 'calls'">{{ record.calls }}</template>
              <template v-else-if="column.key === 'act'">
                <a-button v-if="record.apiKeyId" type="link" size="small" @click="openAdjust(record)">调整额度</a-button>
                <span v-else class="quota-dim">—</span>
              </template>
            </template>
            <template #emptyText>
              <div class="quota-empty">近 7 天没有符合筛选条件的 429 拒绝记录。</div>
            </template>
          </a-table>

          <div class="quota-card" style="margin-top:14px">
            <div class="quota-card-head"><h3>近 7 天按日拒绝</h3></div>
            <div class="quota-card-cap">
              合计 {{ denyOverview?.total ?? 0 }}
              <template v-if="dailyPeak"> · 峰值 {{ dailyPeak.day }}（{{ dailyPeak.count }} 次）</template>
            </div>
            <div class="quota-daybars" role="img" aria-label="近 7 天按日 429 拒绝柱状图">
              <div v-for="d in dailySeries" :key="d.day" class="quota-daybar" :title="d.day + '：' + d.count + ' 次'">
                <span class="vt">{{ d.count }}</span>
                <i class="bar" :style="{ height: dayBarHeight(d.count) }"></i>
                <span class="lb">{{ d.day.slice(5) }}</span>
              </div>
            </div>
          </div>
        </template>
      </template>

      <!-- ==================== 总览页 ==================== -->
      <template v-else>
      <!-- 失败整块错误态：没有数据时不显示全 0 卡片 -->
      <div v-if="error && !overview" class="quota-error" role="alert">
        <div class="quota-error-title">配额数据加载失败</div>
        <div class="quota-error-msg">{{ error }}</div>
        <button class="app-btn" type="button" @click="reload">重试</button>
      </div>

      <a-alert v-else-if="error" type="error" show-icon :message="error" style="margin-bottom:10px"
               closable @close="error = ''">
        <template #action><a-button size="small" @click="reload">重试</a-button></template>
      </a-alert>

      <div v-if="!error || overview" class="quota-role-banner" role="note">
        <template v-if="superadmin">
          平台管理员视角：可调整平台默认值（「系统设置 → 配额与限流」）与任意租户的主体覆盖策略。
        </template>
        <template v-else>
          租户管理员视角：只能查看与调整本租户及下属主体的覆盖策略；平台默认值只读，由平台管理员在「系统设置 → 配额与限流」调整。
        </template>
      </div>

      <template v-if="!overview && loading">
        <div class="quota-skeleton" aria-busy="true" aria-label="配额数据加载中">
          <a-skeleton v-for="n in 4" :key="n" active :paragraph="{ rows: n === 1 ? 2 : 3 }" />
        </div>
      </template>

      <template v-else-if="overview">
        <div class="quota-kpis">
          <div class="quota-kpi">
            <span class="k">生效覆盖策略</span>
            <b>{{ policies.length }}</b>
            <span class="quota-sub">平台默认 {{ platformDefaults.length }} 项</span>
          </div>
          <div class="quota-kpi">
            <span class="k">活跃顶层 Run</span>
            <b>{{ overview.tenantConcurrencyUsed ?? 0 }} / {{ overview.tenantConcurrencyLimit || '不限' }}</b>
            <div class="quota-meter"><i :style="{ width: meterPct(overview.tenantConcurrencyUsed, overview.tenantConcurrencyLimit) }"></i></div>
          </div>
          <div class="quota-kpi">
            <span class="k">挂起中</span>
            <b>{{ overview.tenantSuspendedUsed ?? 0 }} / {{ overview.tenantSuspendedLimit || '不限' }}</b>
            <div class="quota-meter"><i :style="{ width: meterPct(overview.tenantSuspendedUsed, overview.tenantSuspendedLimit) }"></i></div>
          </div>
          <div class="quota-kpi">
            <span class="k">近 7 天 429 拒绝</span>
            <b>{{ overview.denied7d ?? 0 }}</b>
            <span v-if="!overview.denied7d" class="quota-sub">近 7 天无拒绝</span>
          </div>
        </div>

        <!-- 覆盖策略 -->
        <div class="quota-section-title">
          覆盖策略
          <span class="quota-dim">未列出的主体走平台默认；主体级覆盖只收紧/放宽自身额度，租户聚合闸始终生效</span>
        </div>
        <div class="quota-toolbar">
          <div class="quota-chips" role="tablist" aria-label="按主体类型筛选覆盖策略">
            <button v-for="c in POLICY_CHIPS" :key="c.value" type="button" role="tab"
                    :aria-selected="policyFilter === c.value"
                    :class="['quota-chip', { on: policyFilter === c.value }]" @click="policyFilter = c.value">
              {{ c.label }}
            </button>
          </div>
          <a-input v-model:value="policyKeyword" size="small" allow-clear
                   placeholder="搜索主体名称 / ID" class="quota-search" />
        </div>
        <a-table :data-source="filteredPolicies" :columns="policyColumns" row-key="id" size="small"
                 :pagination="false" :loading="loading" :scroll="{ x: 880 }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'subject'">
              <b>{{ record.subjectName || record.subjectId }}</b>
              <div class="quota-sub">
                {{ typeLabel(record.subjectType) }} · <code class="quota-mono">{{ record.subjectPrefix || record.subjectId }}</code>
                · {{ record.updatedBy || '—' }} · {{ fmt(record.updateTime) }}
              </div>
            </template>
            <template v-else-if="column.key === 'type'">
              <span class="quota-type">{{ typeLabel(record.subjectType) }}</span>
            </template>
            <template v-else-if="column.key === 'dimension'">
              <b>{{ dimLabel(record.dimension) }}</b>
              <div class="quota-sub"><code class="quota-mono">{{ record.dimension }}</code></div>
            </template>
            <template v-else-if="column.key === 'value'">
              <b>{{ record.limitValue === 0 ? '不限' : record.limitValue }}</b>
              <span v-if="record.windowSeconds"> / {{ record.windowSeconds }}s</span>
              <div class="quota-sub">平台默认 {{ defaultText(record.dimension, record.subjectType) }}</div>
            </template>
            <template v-else-if="column.key === 'source'">
              <span class="quota-src">覆盖</span>
            </template>
            <template v-else-if="column.key === 'actions'">
              <a-space>
                <a-button type="link" size="small" @click="openEdit(record)">编辑</a-button>
                <a-popconfirm :title="deleteConfirmTitle(record)" ok-text="删除" cancel-text="取消"
                              @confirm="removeOne(record)">
                  <a-button type="link" size="small" danger>删除</a-button>
                </a-popconfirm>
              </a-space>
            </template>
          </template>
          <template #emptyText>
            <div class="quota-empty">
              暂无覆盖策略，全部主体当前都使用平台默认值。
              <button class="app-link-btn" type="button" @click="openCreate">新建覆盖</button>
            </div>
          </template>
        </a-table>

        <div class="quota-two-col">
          <!-- 平台默认（热更） -->
          <div class="quota-card">
            <div class="quota-card-head">
              <h3>平台默认（热更）</h3>
              <router-link v-if="superadmin" class="quota-link" to="/settings?panel=ratelimit">在设置页调整 →</router-link>
              <span v-else class="quota-dim">只读 · 平台管理员在设置页调整</span>
            </div>
            <div class="quota-card-cap">对全部租户与主体生效；覆盖优先于这里。0 = 不限。</div>
            <div class="quota-defgrid">
              <div v-for="row in platformDefaults" :key="row.dimension + '|' + (row.subjectType || '')" class="quota-defrow">
                <span class="k">
                  {{ dimLabel(row.dimension) }}
                  <em v-if="row.subjectType">{{ subjectLabel(row.subjectType) }}</em>
                  <small class="quota-defraw">{{ row.dimension }}<template v-if="row.subjectType"> · {{ row.subjectType }}</template></small>
                </span>
                <span class="v">{{ formatDefaultRow(row) }}</span>
              </div>
              <div v-if="!platformDefaults.length" class="quota-empty">暂无平台默认数据。</div>
            </div>
          </div>

          <!-- 429 按维度归因 -->
          <div class="quota-card">
            <div class="quota-card-head">
              <h3>近 7 天 429 拒绝</h3>
              <button class="app-link-btn quota-link" type="button" @click="openDenyView">详情 →</button>
            </div>
            <div class="quota-card-cap">按维度归因（总量 {{ overview.denied7d ?? 0 }}）</div>
            <div v-if="deniedByDimension.length" class="quota-deny-list">
              <div v-for="d in deniedByDimension" :key="d.dimension" class="quota-denyrow">
                <span class="k" :title="d.dimension">{{ dimLabel(d.dimension) }}</span>
                <span class="quota-denybar"><i :style="{ width: denyBarPct(d.count) }"></i></span>
                <span class="v">{{ d.count }}</span>
              </div>
            </div>
            <div v-else class="quota-empty">近 7 天无拒绝。</div>
          </div>
        </div>

        <!-- 主体用量 -->
        <div class="quota-section-title" style="margin-top:18px">
          主体用量
          <span class="quota-dim">并发 / 挂起来自计数行；rate.chat 为当前令牌桶快照；近 30 天用量取开放 API 调用台账</span>
        </div>
        <div class="quota-toolbar">
          <div class="quota-chips" role="tablist" aria-label="按主体类型筛选主体用量">
            <button v-for="c in SUBJECT_CHIPS" :key="c.value" type="button" role="tab"
                    :aria-selected="subjectFilter === c.value"
                    :class="['quota-chip', { on: subjectFilter === c.value }]" @click="subjectFilter = c.value">
              {{ c.label }}
            </button>
          </div>
          <a-input v-model:value="subjectKeyword" size="small" allow-clear
                   placeholder="搜索主体 ID" class="quota-search" />
        </div>
        <a-table :data-source="filteredSubjects" :columns="usageColumns" :pagination="false" size="small"
                 :row-key="subjectKey" :loading="loading" :scroll="{ x: 920 }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'subject'">
              <b>{{ record.subjectName || record.subjectId }}</b>
              <div class="quota-sub">
                {{ typeLabel(record.subjectType) }}
                <template v-if="record.subjectName">· <code class="quota-mono">{{ record.subjectPrefix || record.subjectId }}</code></template>
              </div>
            </template>
            <template v-else-if="column.key === 'conc'">
              {{ record.concurrencyUsed }} / {{ record.concurrencyLimit || '不限' }}
              <span class="quota-dim">{{ sourceLabel(record.concurrencySource) }}</span>
            </template>
            <template v-else-if="column.key === 'susp'">
              {{ record.suspendedUsed }} / {{ record.suspendedLimit || '不限' }}
              <span class="quota-dim">{{ sourceLabel(record.suspendedSource) }}</span>
            </template>
            <template v-else-if="column.key === 'rate'">
              {{ record.rateChatLimit ? `${record.rateChatUsed} / ${record.rateChatLimit}` : '不限' }}
              <span v-if="record.rateChatWindowSeconds" class="quota-dim">/ {{ record.rateChatWindowSeconds }}s</span>
              <span class="quota-dim">{{ sourceLabel(record.rateChatSource) }}</span>
            </template>
            <template v-else-if="column.key === 'usage30d'">
              {{ record.usage30dCalls ? record.usage30dCalls + ' 次' : '—' }}
            </template>
          </template>
          <template #emptyText>
            <div class="quota-empty">当前没有主体用量（活跃并发、挂起或已登记的策略主体）。</div>
          </template>
        </a-table>

        <!-- 挂起中的 Run（长期挂起） -->
        <div class="quota-section-title" style="margin-top:18px">
          挂起中的 Run
          <span class="quota-dim">等待人工处理的 Run 占挂起配额、不占并发；超过 24 小时标记为长期挂起</span>
        </div>
        <a-table :data-source="waitingRuns" :columns="waitingColumns" row-key="runId" :pagination="false"
                 size="small" :loading="loading" :scroll="{ x: 760 }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'subject'">
              <b>{{ record.subjectName || record.subjectId }}</b>
              <div class="quota-sub">
                {{ typeLabel(record.subjectType) }}
                <template v-if="record.subjectName">· <code class="quota-mono">{{ record.subjectPrefix || record.subjectId }}</code></template>
              </div>
            </template>
            <template v-else-if="column.key === 'run'">
              <code class="quota-mono">{{ record.runId }}</code>
            </template>
            <template v-else-if="column.key === 'kind'">{{ waitingKindLabel(record.waitingKind) }}</template>
            <template v-else-if="column.key === 'since'">{{ fmt(record.waitingSince) }}</template>
            <template v-else-if="column.key === 'waited'">
              <span :class="{ 'quota-long': record.waitingMinutes >= 1440 }">{{ fmtMinutes(record.waitingMinutes) }}</span>
            </template>
          </template>
          <template #emptyText>
            <div class="quota-empty">当前没有挂起中的 Run。</div>
          </template>
        </a-table>

      </template>
      </template>
    </div>

    <a-modal v-model:open="modalOpen" :title="editingId ? '编辑覆盖策略' : '新建覆盖策略'"
             :confirm-loading="saving" ok-text="保存策略" cancel-text="取消" :width="540"
             @ok="savePolicy" @cancel="modalOpen = false">
      <div class="quota-form">
        <div class="quota-field">
          <label for="quota-tenant">租户</label>
          <a-input id="quota-tenant" v-model:value="form.tenantId" :disabled="!superadmin"
                   placeholder="租户 ID（平台管理员填写）" />
        </div>
        <div class="quota-field">
          <label for="quota-subject-type">主体类型</label>
          <a-select id="quota-subject-type" v-model:value="form.subjectType" style="width:100%"
                    @change="onSubjectTypeChange">
            <a-select-option value="api_key">API Key</a-select-option>
            <a-select-option value="user">用户</a-select-option>
            <a-select-option value="tenant">租户</a-select-option>
            <a-select-option value="share">分享</a-select-option>
          </a-select>
        </div>
        <div class="quota-field">
          <label for="quota-subject-id">主体 ID</label>
          <a-input id="quota-subject-id" v-model:value="form.subjectId"
                   :disabled="form.subjectType === 'tenant'" placeholder="Key ID / 用户 uid / 分享 ID" />
          <span class="quota-hint">租户级策略的主体 ID 等于租户 ID。</span>
        </div>
        <div class="quota-field">
          <label for="quota-dimension">维度</label>
          <a-select id="quota-dimension" v-model:value="form.dimension" style="width:100%">
            <a-select-option v-for="d in DIMENSIONS" :key="d" :value="d">{{ dimLabel(d) }}（{{ d }}）</a-select-option>
          </a-select>
        </div>
        <div class="quota-row">
          <div class="quota-field">
            <label for="quota-limit">覆盖额度</label>
            <a-input-number id="quota-limit" v-model:value="form.limitValue" :min="0" :step="1"
                            style="width:100%" />
            <span class="quota-hint">0 = 不限；留空 = 继承平台默认。</span>
          </div>
          <div v-if="isRateDimension" class="quota-field">
            <label for="quota-window">窗口（秒）</label>
            <a-input-number id="quota-window" v-model:value="form.windowSeconds" :min="1" :step="1"
                            style="width:100%" :placeholder="'跟随平台默认（' + defaultWindow + ' 秒）'" />
            <span class="quota-hint">仅速率维度可改窗口。</span>
          </div>
        </div>
        <div class="quota-preview" aria-live="polite">
          <div class="quota-preview-title">生效预览</div>
          <div>平台默认 <b>{{ defaultText(form.dimension, form.subjectType) }}</b>
            <span class="quota-arrow">→</span> 覆盖 <b class="to">{{ previewText }}</b></div>
          <div class="quota-preview-note">
            该主体仍受租户聚合闸约束：本租户当前 {{ overview?.tenantConcurrencyUsed ?? 0 }} /
            {{ overview?.tenantConcurrencyLimit || '不限' }} 并发。
          </div>
        </div>
        <div class="quota-hint">保存后本节点立即生效，其它节点最多 30 秒收敛；已有活跃运行不被打断。</div>
      </div>
    </a-modal>
  </div>
</template>

<script setup>
// 配额与限流管理页：覆盖策略表 + 平台默认（热更） + 429 按维度归因 + 主体用量 + 挂起中的 Run + 429 明细。
// 数据与校验以后端为准：本页只做展示与最小前端校验（上限非负、主体 ID 必填）。
// 平台默认值、来源与 /v1/me 的 quotas[] 同口径（后端 QuotaOverviewService 统一组装）。
import { computed, onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import { PlusOutlined } from '@ant-design/icons-vue'
import {
  deleteQuotaPolicy, getQuotaDenials, getQuotaDenialOverview, getQuotaOverview, listQuotaPolicies,
  saveQuotaPolicy
} from '../api/quota'
import { isSuperadminSync } from '../utils/auth'

const DIMENSIONS = [
  'rate.chat', 'rate.embedding', 'rate.retrieval', 'rate.kbWrite', 'rate.workflowRun',
  'rate.upload', 'rate.shareRead', 'concurrency.run', 'concurrency.child', 'concurrency.workflow',
  'suspended.run', 'allowance.share.turns', 'allowance.share.tokens'
]
const POLICY_CHIPS = [
  { value: 'all', label: '全部' }, { value: 'tenant', label: '租户' },
  { value: 'api_key', label: 'API Key' }, { value: 'user', label: '用户' }, { value: 'share', label: '分享' }
]
const SUBJECT_CHIPS = [
  { value: 'all', label: '全部' }, { value: 'api_key', label: 'API Key' },
  { value: 'user', label: '用户' }, { value: 'share', label: '分享' }, { value: 'system', label: '系统任务' }
]

const superadmin = isSuperadminSync()
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const policies = ref([])
const overview = ref(null)
const denials = ref([])
const view = ref('overview')
const denyOverview = ref(null)
const denyLoading = ref(false)
const denyError = ref('')
const denyDimFilter = ref('all')
const denyKeyword = ref('')
const tenantInput = ref('')
const tenantId = ref('')
const modalOpen = ref(false)
const editingId = ref('')
const policyFilter = ref('all')
const policyKeyword = ref('')
const subjectFilter = ref('all')
const subjectKeyword = ref('')

const form = reactive({
  tenantId: '', subjectType: 'api_key', subjectId: '',
  dimension: 'rate.chat', limitValue: 60, windowSeconds: 60
})

const isRateDimension = computed(() => String(form.dimension || '').startsWith('rate.'))
const platformDefaults = computed(() => (overview.value && overview.value.platformDefaults) || [])
const deniedByDimension = computed(() => (overview.value && overview.value.deniedByDimension) || [])
const waitingRuns = computed(() => (overview.value && overview.value.waitingRuns) || [])
const subjects = computed(() => (overview.value && overview.value.subjects) || [])
const defaultWindow = computed(() => {
  const row = platformDefaults.value.find(r => r.windowSeconds)
  return (row && row.windowSeconds) || 60
})

const filteredPolicies = computed(() => filterRows(policies.value, policyFilter.value, policyKeyword.value))
const filteredSubjects = computed(() => filterRows(subjects.value, subjectFilter.value, subjectKeyword.value))

function filterRows(rows, type, kw) {
  const q = String(kw || '').trim().toLowerCase()
  return rows.filter(r => {
    if (type !== 'all' && r.subjectType !== type) return false
    if (!q) return true
    return String(r.subjectId || '').toLowerCase().includes(q)
  })
}

const policyColumns = [
  { title: '主体', key: 'subject', width: 220 },
  { title: '类型', key: 'type', width: 86 },
  { title: '维度', key: 'dimension', width: 170 },
  { title: '覆盖值', key: 'value', width: 170 },
  { title: '来源', key: 'source', width: 70 },
  { title: '操作', key: 'actions', width: 120 }
]
const usageColumns = [
  { title: '主体', key: 'subject', width: 200 },
  { title: '并发（已用 / 上限）', key: 'conc', width: 180 },
  { title: '挂起（已用 / 上限）', key: 'susp', width: 180 },
  { title: '对话速率（rate.chat）', key: 'rate', width: 180 },
  { title: '近 30 天调用', key: 'usage30d', width: 110 }
]
const waitingColumns = [
  { title: '主体', key: 'subject', width: 180 },
  { title: 'Run', key: 'run', width: 190 },
  { title: '等待类型', key: 'kind', width: 120 },
  { title: '进入挂起', key: 'since', width: 140 },
  { title: '已等待', key: 'waited', width: 110 }
]
const denyDetailColumns = [
  { title: '日期', key: 'day', width: 100 },
  { title: '主体', key: 'key', width: 200 },
  { title: '维度', key: 'dim', width: 150 },
  { title: '端点', key: 'endpoint', width: 220 },
  { title: '归因', key: 'reason', width: 190 },
  { title: '次数', key: 'calls', width: 70 },
  { title: '操作', key: 'act', width: 90 }
]
const denyRows = computed(() => denials.value.map((r, i) => ({ ...r, rowKey: `${r.day}|${r.apiKeyId}|${r.endpoint}|${r.reason}|${i}` })))
const denyDims = computed(() => [...new Set(denials.value.map(r => reasonDim(r.reason)))])
const filteredDenials = computed(() => {
  const q = String(denyKeyword.value || '').trim().toLowerCase()
  return denyRows.value.filter(r => {
    if (denyDimFilter.value !== 'all' && reasonDim(r.reason) !== denyDimFilter.value) return false
    if (!q) return true
    return String(r.apiKeyName || '').toLowerCase().includes(q) ||
      String(r.apiKeyId || '').toLowerCase().includes(q) ||
      String(r.endpoint || '').toLowerCase().includes(q)
  })
})
const dailySeries = computed(() => (denyOverview.value && denyOverview.value.daily) || [])
const dailyPeak = computed(() => {
  let best = null
  for (const d of dailySeries.value) {
    if (d.count > 0 && (!best || d.count > best.count)) best = d
  }
  return best
})
function dayBarHeight(count) {
  const max = Math.max(...dailySeries.value.map(d => d.count), 1)
  if (!count) return '2px'
  return Math.max(4, Math.round((count / max) * 60)) + 'px'
}
function reasonDim(reason) {
  const s = String(reason || '')
  return s.startsWith('rate_limited:') && s.length > 'rate_limited:'.length
    ? s.slice('rate_limited:'.length) : 'other'
}

const subjectKey = record => `${record.subjectType}:${record.subjectId}`
const fmt = value => (value ? String(value).replace('T', ' ').slice(0, 16) : '—')

const TYPE_LABELS = { tenant: '租户', api_key: 'API Key', user: '用户', share: '分享', system: '系统任务', parent_run: '单父轮', visitor: '访客' }
const typeLabel = t => TYPE_LABELS[t] || t || '—'
const DIM_LABELS = {
  'rate.chat': '对话请求', 'rate.embedding': '向量化请求', 'rate.retrieval': '知识检索请求',
  'rate.kbWrite': '知识库写入请求', 'rate.workflowRun': '工作流触发请求', 'rate.upload': '上传请求',
  'rate.shareRead': '分享读取请求', 'concurrency.run': '并发运行', 'concurrency.child': '单父轮子轮',
  'concurrency.workflow': '工作流并发', 'suspended.run': '挂起运行',
  'allowance.share.turns': '分享游客每日轮次', 'allowance.share.tokens': '分享游客每日 token'
}
const dimLabel = d => DIM_LABELS[d] || d || '—'
const subjectLabel = t => (t === 'parent_run' ? '子轮' : typeLabel(t))
const SOURCE_LABELS = { platform: '平台默认', tenant: '租户覆盖', subject: '主体覆盖', unavailable: '暂不可查' }
const sourceLabel = s => (s ? SOURCE_LABELS[s] || s : '')
const WAITING_LABELS = { tool: '工具审批', ask_user: '向用户提问', workflow: '工作流审批', approval: '审批', child: '子轮挂起' }
const waitingKindLabel = k => (k ? WAITING_LABELS[k] || k : '—')

function defaultRowOf(dimension, subjectType) {
  const rows = platformDefaults.value
  if (String(dimension || '').startsWith('rate.')) return rows.find(r => r.dimension === dimension)
  return rows.find(r => r.dimension === dimension && r.subjectType === subjectType) ||
    rows.find(r => r.dimension === dimension && r.subjectType == null)
}
function formatDefaultRow(row) {
  if (!row) return '—'
  if (row.limit <= 0) return '不限'
  return row.windowSeconds ? `${row.limit} 次 / ${row.windowSeconds} 秒` : String(row.limit)
}
function defaultText(dimension, subjectType) {
  return formatDefaultRow(defaultRowOf(dimension, subjectType))
}
const previewText = computed(() => {
  if (form.limitValue == null) return '—'
  if (form.limitValue === 0) return '不限'
  if (isRateDimension.value) {
    const w = form.windowSeconds || defaultRowOf(form.dimension, form.subjectType)?.windowSeconds || defaultWindow.value
    return `${form.limitValue} 次 / ${w} 秒`
  }
  return String(form.limitValue)
})
function deleteConfirmTitle(record) {
  return `删除后该主体回落继承值（${defaultText(record.dimension, record.subjectType)}）。确认删除？`
}
const meterPct = (used, limit) => (limit > 0 ? Math.min(100, Math.round((used / limit) * 100)) + '%' : '0%')
function denyBarPct(count) {
  const max = Math.max(...deniedByDimension.value.map(d => d.count), 1)
  return Math.min(100, Math.round((count / max) * 100)) + '%'
}
function fmtMinutes(m) {
  if (!m || m < 1) return '刚刚'
  if (m < 60) return `${m} 分钟`
  if (m < 1440) return `${Math.floor(m / 60)} 小时 ${m % 60} 分钟`
  return `${Math.floor(m / 1440)} 天 ${Math.floor((m % 1440) / 60)} 小时`
}

function showError(e, fallback) {
  message.error((e && e.message) || fallback)
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const tid = superadmin ? (tenantInput.value || '').trim() : ''
    const [ov, ps, dn] = await Promise.all([
      getQuotaOverview(tid), listQuotaPolicies(tid), getQuotaDenials(tid, 7)
    ])
    if (ov && ov.success) overview.value = ov.data || null
    if (ps && ps.success) policies.value = ps.data || []
    denials.value = dn && dn.success ? (dn.data || []) : []
    tenantId.value = (overview.value && overview.value.tenantId) || tid || ''
    if (!form.tenantId) form.tenantId = tenantId.value
  } catch (e) {
    error.value = (e && e.message) || '配额数据加载失败'
  } finally {
    loading.value = false
  }
}

function reload() {
  if (view.value === 'denials') {
    load()
    loadDenyDetail()
    return
  }
  load()
}

async function loadDenyDetail() {
  denyLoading.value = true
  denyError.value = ''
  try {
    const tid = superadmin ? (tenantInput.value || '').trim() : ''
    const r = await getQuotaDenialOverview(tid, 7)
    if (r && r.success) denyOverview.value = r.data || null
    else denyError.value = (r && r.msg) || '429 拒绝详情加载失败'
  } catch (e) {
    denyError.value = (e && e.message) || '429 拒绝详情加载失败'
  } finally {
    denyLoading.value = false
  }
}

function openDenyView() {
  view.value = 'denials'
  denyDimFilter.value = 'all'
  denyKeyword.value = ''
  loadDenyDetail()
}

function openAdjust(record) {
  const dim = reasonDim(record.reason)
  editingId.value = ''
  Object.assign(form, {
    tenantId: tenantId.value,
    subjectType: 'api_key',
    subjectId: record.apiKeyId || '',
    dimension: DIMENSIONS.includes(dim) ? dim : 'rate.chat',
    limitValue: 60,
    windowSeconds: defaultWindow.value
  })
  modalOpen.value = true
}

function openCreate() {
  editingId.value = ''
  Object.assign(form, {
    tenantId: tenantId.value, subjectType: 'api_key', subjectId: '',
    dimension: 'rate.chat', limitValue: 60, windowSeconds: defaultWindow.value
  })
  modalOpen.value = true
}

function openEdit(record) {
  editingId.value = record.id || ''
  Object.assign(form, {
    tenantId: record.tenantId || tenantId.value,
    subjectType: record.subjectType || 'api_key',
    subjectId: record.subjectId || '',
    dimension: record.dimension || 'rate.chat',
    limitValue: record.limitValue == null ? 0 : record.limitValue,
    windowSeconds: record.windowSeconds || null
  })
  modalOpen.value = true
}

function onSubjectTypeChange(value) {
  if (value === 'tenant') form.subjectId = form.tenantId || tenantId.value
}

async function savePolicy() {
  if (!form.tenantId) {
    message.warning('请填写租户 ID')
    return
  }
  if (form.subjectType !== 'tenant' && !String(form.subjectId || '').trim()) {
    message.warning('请填写主体 ID')
    return
  }
  if (form.limitValue == null || form.limitValue < 0) {
    message.warning('上限必须为非负整数（0 = 不限）')
    return
  }
  saving.value = true
  try {
    const body = {
      tenantId: form.tenantId,
      subjectType: form.subjectType,
      subjectId: form.subjectType === 'tenant' ? (form.subjectId || form.tenantId) : String(form.subjectId).trim(),
      dimension: form.dimension,
      limitValue: form.limitValue,
      windowSeconds: isRateDimension.value && form.windowSeconds ? form.windowSeconds : null
    }
    const r = await saveQuotaPolicy(body)
    if (!r || !r.success) {
      message.error((r && r.msg) || '保存失败')
      return
    }
    message.success('已保存，其它节点最多 30 秒收敛')
    modalOpen.value = false
    await load()
  } catch (e) {
    showError(e, '保存失败')
  } finally {
    saving.value = false
  }
}

async function removeOne(record) {
  try {
    const r = await deleteQuotaPolicy(record.id)
    if (!r || !r.success) {
      message.error((r && r.msg) || '删除失败')
      return
    }
    message.success('已删除，该主体回落继承值')
    await load()
  } catch (e) {
    showError(e, '删除失败')
  }
}

onMounted(load)
</script>

<style scoped>
.quota-head-actions{display:flex;align-items:center;gap:8px;margin-left:auto}
.quota-tenant-input{width:200px}
.quota-role-banner{font-size:12px;color:var(--app-text2);background:var(--app-panel);border:1px solid var(--app-border);border-radius:8px;padding:8px 12px;margin-bottom:12px;line-height:1.6}
.quota-error{border:1px solid var(--app-border);border-radius:10px;background:var(--app-panel);padding:28px 20px;text-align:center;display:flex;flex-direction:column;align-items:center;gap:10px}
.quota-error-title{font-size:14px;font-weight:600;color:var(--app-text)}
.quota-error-msg{font-size:12px;color:var(--app-text3);max-width:520px}
.quota-skeleton{display:flex;flex-direction:column;gap:14px}
.quota-kpis{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px;margin-bottom:14px}
.quota-kpis--3{grid-template-columns:repeat(3,minmax(0,1fr))}
.quota-daybars{display:flex;align-items:flex-end;gap:14px;height:104px;padding:4px 2px 0}
.quota-daybar{flex:1;display:flex;flex-direction:column;align-items:center;justify-content:flex-end;gap:4px;height:100%}
.quota-daybar .vt{font-size:11px;color:var(--app-text2)}
.quota-daybar .bar{display:block;width:60%;max-width:36px;border-radius:4px 4px 0 0;background:var(--app-danger, #ff4d4f);opacity:.85}
.quota-daybar .lb{font-size:11px;color:var(--app-text3)}
.quota-kpi{border:1px solid var(--app-border);border-radius:10px;background:var(--app-panel);padding:12px 14px;display:flex;flex-direction:column;gap:4px}
.quota-kpi .k{font-size:12px;color:var(--app-text3)}
.quota-kpi b{font-size:20px;font-weight:650;color:var(--app-text)}
.quota-meter{height:4px;border-radius:2px;background:var(--app-border);overflow:hidden;margin-top:4px}
.quota-meter i{display:block;height:100%;background:var(--app-accent)}
.quota-toolbar{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin-bottom:8px}
.quota-chips{display:flex;gap:6px;flex-wrap:wrap}
.quota-chip{font-size:12px;border:1px solid var(--app-border);background:var(--app-panel);color:var(--app-text2);border-radius:14px;padding:3px 10px;cursor:pointer}
.quota-chip.on{border-color:var(--app-accent);color:var(--app-accent);font-weight:600}
.quota-search{width:200px;margin-left:auto}
.quota-section-title{font-size:13px;font-weight:600;color:var(--app-text);margin-bottom:8px;display:flex;align-items:baseline;gap:10px;flex-wrap:wrap}
.quota-sub{font-size:11px;color:var(--app-text3)}
.quota-dim{font-size:11px;font-weight:400;color:var(--app-text3);margin-left:6px}
.quota-mono{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:12px}
.quota-type{font-size:11.5px;color:var(--app-text2);border:1px solid var(--app-border);border-radius:4px;padding:1px 6px}
.quota-src{font-size:11.5px;color:var(--app-accent);background:var(--app-panel);border:1px solid var(--app-border);border-radius:4px;padding:1px 6px}
.quota-two-col{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px;margin-top:14px}
.quota-card{border:1px solid var(--app-border);border-radius:10px;background:var(--app-panel);padding:12px 14px}
.quota-card-head{display:flex;align-items:center;justify-content:space-between;gap:8px}
.quota-card-head h3{margin:0;font-size:13px;font-weight:600;color:var(--app-text)}
.quota-link{font-size:12px;color:var(--app-accent);cursor:pointer}
.quota-card-cap{font-size:11px;color:var(--app-text3);margin:4px 0 10px}
.quota-defgrid{display:flex;flex-direction:column;gap:4px}
.quota-defrow{display:flex;align-items:center;justify-content:space-between;gap:10px;font-size:12px;padding:3px 0;border-bottom:1px dashed var(--app-border)}
.quota-defrow:last-child{border-bottom:none}
.quota-defrow .k em{font-style:normal;font-size:11px;color:var(--app-text2);margin-left:6px;border:1px solid var(--app-border);border-radius:4px;padding:0 4px}
.quota-defrow .quota-defraw{font-size:10.5px;color:var(--app-text3);margin-left:6px;font-family:ui-monospace,SFMono-Regular,Menlo,monospace}
.quota-defrow .v{font-weight:600;color:var(--app-text)}
.quota-deny-list{display:flex;flex-direction:column;gap:6px}
.quota-denyrow{display:grid;grid-template-columns:150px 1fr 48px;align-items:center;gap:8px;font-size:12px}
.quota-denyrow .k{color:var(--app-text2)}
.quota-denybar{height:6px;border-radius:3px;background:var(--app-border);overflow:hidden}
.quota-denybar i{display:block;height:100%;background:var(--app-danger, #ff4d4f)}
.quota-denyrow .v{text-align:right;font-weight:600}
.quota-long{color:var(--app-danger, #ff4d4f);font-weight:600}
.quota-empty{padding:22px 0;text-align:center;color:var(--app-text3);font-size:12px}
.quota-form{display:flex;flex-direction:column;gap:12px}
.quota-field{display:flex;flex-direction:column;gap:4px}
.quota-field label{font-size:12px;font-weight:600;color:var(--app-text)}
.quota-row{display:grid;grid-template-columns:1fr 1fr;gap:12px}
.quota-preview{border:1px solid var(--app-border);border-radius:8px;background:var(--app-panel);padding:10px 12px;font-size:12px;color:var(--app-text2);line-height:1.7}
.quota-preview-title{font-weight:600;color:var(--app-text);margin-bottom:2px}
.quota-preview .to{color:var(--app-accent)}
.quota-arrow{color:var(--app-text3);margin:0 4px}
.quota-preview-note{font-size:11px;color:var(--app-text3)}
.quota-hint{font-size:11px;color:var(--app-text3);line-height:1.6}
@media (max-width: 900px) {
  .quota-kpis,.quota-kpis--3{grid-template-columns:repeat(2,minmax(0,1fr))}
  .quota-daybars{gap:6px}
  .quota-two-col{grid-template-columns:1fr}
  .quota-row{grid-template-columns:1fr}
  .quota-search{width:100%;margin-left:0}
  .quota-head-actions{width:100%;margin-left:0;flex-wrap:wrap}
  .quota-tenant-input{width:100%}
}
</style>
