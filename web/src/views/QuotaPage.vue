<template>
  <div class="app-page">
    <div class="app-page-head">
      <h1 class="app-page-title">配额与限流</h1>
      <span class="head-count">当前租户：<b>{{ tenantId || '—' }}</b></span>
      <div class="quota-head-actions">
        <a-input v-if="superadmin" v-model:value="tenantInput" size="small" allow-clear
                 placeholder="租户 ID（留空=本租户）" class="quota-tenant-input" @press-enter="reload" />
        <button class="app-btn ghost" type="button" :disabled="loading" @click="reload">
          {{ loading ? '加载中…' : '刷新' }}
        </button>
        <button class="app-btn" type="button" @click="openCreate"><plus-outlined /> 新建覆盖</button>
      </div>
    </div>

    <div class="app-page-body">
      <a-alert v-if="error" type="error" show-icon :message="error" style="margin-bottom:10px"
               closable @close="error = ''">
        <template #action><a-button size="small" @click="reload">重试</a-button></template>
      </a-alert>

      <div class="quota-kpis">
        <div class="quota-kpi"><span class="k">生效覆盖策略</span><b>{{ policies.length }}</b></div>
        <div class="quota-kpi">
          <span class="k">活跃顶层 Run</span>
          <b>{{ overview?.tenantConcurrencyUsed ?? 0 }} / {{ overview?.tenantConcurrencyLimit || '不限' }}</b>
        </div>
        <div class="quota-kpi">
          <span class="k">挂起中</span>
          <b>{{ overview?.tenantSuspendedUsed ?? 0 }} / {{ overview?.tenantSuspendedLimit || '不限' }}</b>
        </div>
        <div class="quota-kpi"><span class="k">近 7 天 429 拒绝</span><b>{{ overview?.denied7d ?? 0 }}</b></div>
      </div>

      <div class="quota-section-title">
        覆盖策略
        <span class="quota-dim">未列出的主体走平台默认；平台默认在「系统设置 → 配额与限流」调整（热更）</span>
      </div>
      <a-table :data-source="policies" :columns="policyColumns" row-key="id" size="small"
               :pagination="false" :loading="loading" :scroll="{ x: 820 }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'subject'">
            <b>{{ record.subjectId }}</b>
            <div class="quota-sub">{{ record.subjectType }} · {{ record.updatedBy || '—' }} · {{ fmt(record.updateTime) }}</div>
          </template>
          <template v-else-if="column.key === 'dimension'">
            <code class="quota-mono">{{ record.dimension }}</code>
          </template>
          <template v-else-if="column.key === 'value'">
            <b>{{ record.limitValue === 0 ? '不限' : record.limitValue }}</b>
            <span v-if="record.windowSeconds"> / {{ record.windowSeconds }}s</span>
          </template>
          <template v-else-if="column.key === 'actions'">
            <a-space>
              <a-button type="link" size="small" @click="openEdit(record)">编辑</a-button>
              <a-popconfirm title="删除后该主体回落继承值（租户覆盖 / 平台默认）" ok-text="删除" cancel-text="取消"
                            @confirm="removeOne(record)">
                <a-button type="link" size="small" danger>删除</a-button>
              </a-popconfirm>
            </a-space>
          </template>
        </template>
        <template #emptyText>
          <div class="quota-empty">暂无覆盖策略，全部主体当前都使用平台默认值。</div>
        </template>
      </a-table>

      <div class="quota-section-title" style="margin-top:18px">主体用量</div>
      <a-table :data-source="subjects" :columns="usageColumns" :pagination="false" size="small"
               :row-key="subjectKey" :loading="loading" :scroll="{ x: 720 }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'subject'">
            <b>{{ record.subjectId }}</b>
            <div class="quota-sub">{{ record.subjectType }}</div>
          </template>
          <template v-else-if="column.key === 'conc'">
            {{ record.concurrencyUsed }} / {{ record.concurrencyLimit || '不限' }}
            <span class="quota-dim">{{ record.concurrencySource }}</span>
          </template>
          <template v-else-if="column.key === 'susp'">
            {{ record.suspendedUsed }} / {{ record.suspendedLimit || '不限' }}
            <span class="quota-dim">{{ record.suspendedSource }}</span>
          </template>
        </template>
        <template #emptyText>
          <div class="quota-empty">当前没有活跃的并发或挂起 Run。</div>
        </template>
      </a-table>

      <div class="quota-section-title" style="margin-top:18px">
        429 拒绝详情（近 7 天）
        <span class="quota-dim">按日 / Key / 端点 / 原因聚合；来源 v1 调用台账（429 归因）</span>
      </div>
      <a-table :data-source="denials" :columns="denialColumns" :pagination="false" size="small"
               :loading="loading" :scroll="{ x: 760 }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'key'">
            <b>{{ record.apiKeyName }}</b>
            <div class="quota-sub">{{ record.apiKeyId || '非 Key 来源' }}</div>
          </template>
          <template v-else-if="column.key === 'endpoint'">
            <code class="quota-mono">{{ record.endpoint }}</code>
          </template>
          <template v-else-if="column.key === 'reason'">
            <code class="quota-mono">{{ record.reason }}</code>
          </template>
        </template>
        <template #emptyText>
          <div class="quota-empty">近 7 天没有 429 拒绝记录。</div>
        </template>
      </a-table>
    </div>

    <a-modal v-model:open="modalOpen" :title="editingId ? '编辑覆盖策略' : '新建覆盖策略'"
             :confirm-loading="saving" ok-text="保存策略" cancel-text="取消" :width="520"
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
            <a-select-option v-for="d in DIMENSIONS" :key="d" :value="d">{{ d }}</a-select-option>
          </a-select>
        </div>
        <div class="quota-row">
          <div class="quota-field">
            <label for="quota-limit">上限</label>
            <a-input-number id="quota-limit" v-model:value="form.limitValue" :min="0" :step="1"
                            style="width:100%" />
            <span class="quota-hint">0 = 不限。</span>
          </div>
          <div v-if="isRateDimension" class="quota-field">
            <label for="quota-window">窗口（秒）</label>
            <a-input-number id="quota-window" v-model:value="form.windowSeconds" :min="1" :step="1"
                            style="width:100%" placeholder="留空=平台默认" />
            <span class="quota-hint">仅速率维度可设置窗口。</span>
          </div>
        </div>
        <div class="quota-hint">保存后本节点立即生效，其它节点最多 30 秒收敛；已有活跃运行不被打断。</div>
      </div>
    </a-modal>
  </div>
</template>

<script setup>
// 配额与限流管理页：覆盖策略表 + 主体用量 + 新建/编辑/删除覆盖。
// 数据与校验以后端为准：本页只做展示与最小前端校验（上限非负、主体 ID 必填）。
import { computed, onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import { PlusOutlined } from '@ant-design/icons-vue'
import {
  deleteQuotaPolicy, getQuotaDenials, getQuotaOverview, listQuotaPolicies, saveQuotaPolicy
} from '../api/quota'
import { isSuperadminSync } from '../utils/auth'

const DIMENSIONS = [
  'rate.chat', 'rate.embedding', 'rate.retrieval', 'rate.kbWrite', 'rate.workflowRun',
  'rate.upload', 'rate.shareRead', 'concurrency.run', 'concurrency.child', 'suspended.run'
]

const superadmin = isSuperadminSync()
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const policies = ref([])
const overview = ref(null)
const denials = ref([])
const tenantInput = ref('')
const tenantId = ref('')
const modalOpen = ref(false)
const editingId = ref('')

const form = reactive({
  tenantId: '', subjectType: 'api_key', subjectId: '',
  dimension: 'rate.chat', limitValue: 60, windowSeconds: 60
})

const isRateDimension = computed(() => String(form.dimension || '').startsWith('rate.'))
const subjects = computed(() => (overview.value && overview.value.subjects) || [])

const policyColumns = [
  { title: '主体', key: 'subject', width: 240 },
  { title: '维度', key: 'dimension', width: 170 },
  { title: '覆盖值', key: 'value', width: 130 },
  { title: '操作', key: 'actions', width: 120 }
]
const usageColumns = [
  { title: '主体', key: 'subject', width: 220 },
  { title: '并发（已用 / 上限）', key: 'conc', width: 240 },
  { title: '挂起（已用 / 上限）', key: 'susp', width: 240 }
]
const denialColumns = [
  { title: '日期', key: 'day', width: 110 },
  { title: 'API Key', key: 'key', width: 200 },
  { title: '端点', key: 'endpoint', width: 230 },
  { title: '归因', key: 'reason', width: 180 },
  { title: '次数', key: 'calls', width: 80 }
]

const subjectKey = record => `${record.subjectType}:${record.subjectId}`
const fmt = value => (value ? String(value).replace('T', ' ').slice(0, 16) : '—')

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
  load()
}

function openCreate() {
  editingId.value = ''
  Object.assign(form, {
    tenantId: tenantId.value, subjectType: 'api_key', subjectId: '',
    dimension: 'rate.chat', limitValue: 60, windowSeconds: 60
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
.quota-kpis{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px;margin-bottom:16px}
.quota-kpi{border:1px solid var(--app-border);border-radius:10px;background:var(--app-panel);padding:12px 14px;display:flex;flex-direction:column;gap:4px}
.quota-kpi .k{font-size:12px;color:var(--app-text3)}
.quota-kpi b{font-size:20px;font-weight:650;color:var(--app-text)}
.quota-section-title{font-size:13px;font-weight:600;color:var(--app-text);margin-bottom:8px;display:flex;align-items:baseline;gap:10px;flex-wrap:wrap}
.quota-sub{font-size:11px;color:var(--app-text3)}
.quota-dim{font-size:11px;font-weight:400;color:var(--app-text3)}
.quota-mono{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:12px}
.quota-empty{padding:22px 0;text-align:center;color:var(--app-text3);font-size:12px}
.quota-form{display:flex;flex-direction:column;gap:12px}
.quota-field{display:flex;flex-direction:column;gap:4px}
.quota-field label{font-size:12px;font-weight:600;color:var(--app-text)}
.quota-row{display:grid;grid-template-columns:1fr 1fr;gap:12px}
.quota-hint{font-size:11px;color:var(--app-text3);line-height:1.6}
@media (max-width: 900px) {
  .quota-kpis{grid-template-columns:repeat(2,minmax(0,1fr))}
  .quota-row{grid-template-columns:1fr}
}
</style>
