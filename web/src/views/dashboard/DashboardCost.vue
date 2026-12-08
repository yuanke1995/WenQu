<template>
  <div class="app-card">
    <div class="app-card-title">预算水位 <span class="card-sub">按台账现算 · 阈值 80%</span>
      <a-segmented v-model:value="costRange" size="small" style="margin-left:auto"
                   :options="[{ value: 7, label: '近 7 日' }, { value: 30, label: '近 30 日' }]" @change="loadCost" />
      <button class="app-link-btn" @click="openQuota()">新建配额</button>
    </div>
    <div v-if="budgetRows.length">
      <div v-for="b in budgetRows" :key="b.id" class="budget-row">
        <div class="budget-name">
          <div class="b-name">{{ b.name }}</div>
          <div class="b-sub">{{ b.sub }}</div>
        </div>
        <div class="budget-track">
          <div class="budget-fill" :class="b.tone" :style="{ width: Math.min(100, b.pct) + '%' }" />
          <span class="budget-threshold" />
        </div>
        <div class="budget-meta">
          <b>{{ b.used }}</b> / {{ b.limit }}
          <span v-if="b.state" class="b-state" :class="b.tone">{{ b.state }}</span>
        </div>
      </div>
    </div>
    <a-empty v-else :image="false" description="还没设任何上限 —— 当前不限额" />
  </div>

  <div class="cost-grid">
    <div class="app-card">
      <div class="app-card-title">每日费用 <span class="card-sub">{{ costRangeLabel }}</span>
        <span class="card-sub" style="margin-left:auto">未计价 tokens {{ fmtTokensCompact(cost.unpricedTokens) }}</span>
      </div>
      <div ref="costEl" class="echart cost-chart" />
    </div>
    <div class="app-card">
      <div class="app-card-title">按模型 <span class="card-sub">费用占比</span></div>
      <div class="donut-wrap">
        <div ref="modelEl" class="echart model-donut" />
        <div class="donut-legend">
          <div v-for="(m, i) in modelRows.slice(0, 4)" :key="m.model" class="dl-row">
            <i class="dl-dot" :style="{ background: modelColor(i) }" />
            <div><div class="dl-t">{{ m.label || m.model }}</div><div class="dl-s">{{ m.cost != null ? fmtCost(m.cost) : '未计价' }}</div></div>
            <b>{{ modelPct(m) }}%</b>
          </div>
        </div>
      </div>
    </div>
  </div>

  <div class="cost-grid2">
    <div class="app-card">
      <div class="app-card-title">按用户 <span class="card-sub">费用</span></div>
      <div v-for="u in (cost.byUser || []).slice(0, 6)" :key="u.uid" class="user-bar">
        <span class="ub-name" :title="u.name">{{ u.name }}</span>
        <div class="ub-track"><i :style="{ width: userBarWidth(u) }" /></div>
        <span class="ub-val">{{ u.cost != null ? fmtCost(u.cost) : '未计价' }}</span>
      </div>
      <a-empty v-if="!(cost.byUser || []).length" :image="false" description="该时间范围内没有用量" />
    </div>
    <div class="app-card">
      <div class="app-card-title">配额明细 <span class="card-sub">按台账现算</span>
        <button class="app-link-btn" style="margin-left:auto" @click="openQuota()">新建</button>
      </div>
      <a-table :data-source="quotas" :columns="quotaCols" size="small" row-key="id"
               :loading="quotaLoading" :pagination="false"
               :locale="{ emptyText: '还没设任何上限——当前不限额' }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'tokenLimit'">
            {{ Number(record.tokenLimit) > 0 ? fmtTokensCompact(record.tokenLimit) : '—' }}
          </template>
          <template v-else-if="column.key === 'costLimit'">
            {{ record.costLimit != null ? fmtCost(record.costLimit) : '—' }}
          </template>
          <template v-else-if="column.key === 'used'">
            <div>{{ fmtTokensCompact(record.usedTokens) }}<template v-if="record.costLimit != null"> · {{ fmtCost(record.usedCost) }}</template></div>
            <div class="metric-sub">
              {{ record.tokenPercent != null ? record.tokenPercent + '%' : '' }}<template v-if="record.tokenPercent != null && record.costPercent != null"> / </template>{{ record.costPercent != null ? record.costPercent + '%' : '' }}
            </div>
          </template>
          <template v-else-if="column.key === 'state'">
            <a-tag v-if="record.breach" :color="Number(record.enforce) === 1 ? 'red' : 'orange'">
              {{ record.breach === 'token' ? 'token 到顶' : '费用到顶' }}·{{ Number(record.enforce) === 1 ? '已拦下' : '只告警' }}
            </a-tag>
            <a-tag v-else-if="Number(record.tokenPercent || 0) >= 80 || Number(record.costPercent || 0) >= 80" color="gold">接近上限</a-tag>
            <span v-else class="metric-sub">正常</span>
          </template>
          <template v-else-if="column.key === 'op'">
            <button class="app-link-btn" @click="openQuota(record)">编辑</button>
            <button class="app-link-btn" style="margin-left:8px" @click="removeQuota(record)">删除</button>
          </template>
        </template>
      </a-table>
      <div class="table-hint">到顶后拦的是用户主动发起的调用（对话 / 子智能体 / 工作流）；历史压缩、记忆提炼这类辅助调用不拦。</div>
    </div>
  </div>

  <!-- 明细表降为第二层：需要精确值时展开 -->
  <div class="app-card" style="margin-top:10px">
    <a-collapse ghost>
      <a-collapse-panel key="detail" header="费用明细（按用户 / 按模型 / 按部门 / 租户）">
        <div v-if="unpricedList.length || Number(cost.unregisteredTokens) > 0" class="unpriced-box">
          <div class="unpriced-title">未计价模型
            <span class="card-sub">{{ unpricedList.length
              ? '在「智能体 → 模型供应商 → 管理模型 → 编辑」里登记单价后即可计入费用'
              : '这些 token 对应的模型记录已不在册，无处登记单价' }}</span>
          </div>
          <div class="unpriced-tags">
            <a-tag v-for="m in shownUnpriced" :key="m.label" color="orange">
              {{ m.label }} · {{ fmtTokensCompact(m.tokens) }}<template v-if="Number(m.refs) > 1">（{{ m.refs }} 个供应商）</template>
            </a-tag>
            <button v-if="unpricedList.length > UNPRICED_SHOWN" class="app-link-btn" @click="unpricedAll = !unpricedAll">
              {{ unpricedAll ? '收起' : `展开全部 ${unpricedList.length} 类` }}
            </button>
          </div>
        </div>
        <div v-if="cost.crossTenant && (cost.byTenant || []).length > 1" class="detail-block">
          <div class="detail-title">按租户结算</div>
          <a-table :data-source="cost.byTenant || []" :columns="costTenantCols" size="small" row-key="tenantId"
                   :pagination="costPager" :locale="{ emptyText: '该时间范围内没有用量' }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'cost'">{{ record.cost != null ? fmtCost(record.cost) : '未计价' }}</template>
            </template>
          </a-table>
        </div>
        <div class="detail-block">
          <div class="detail-title">按用户</div>
          <a-table :data-source="cost.byUser || []" :columns="costUserCols" size="small" row-key="uid"
                   :pagination="costPager" :locale="{ emptyText: '该时间范围内没有用量' }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'cost'">{{ record.cost != null ? fmtCost(record.cost) : '—' }}</template>
            </template>
          </a-table>
        </div>
        <div class="detail-block">
          <div class="detail-title">按模型</div>
          <a-table :data-source="cost.byModel || []" :columns="costModelCols" size="small" row-key="model"
                   :pagination="costPager" :locale="{ emptyText: '该时间范围内没有用量' }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'cost'">{{ record.cost != null ? fmtCost(record.cost) : '未计价' }}</template>
            </template>
          </a-table>
        </div>
        <div class="detail-block">
          <div class="detail-title">按部门</div>
          <a-table :data-source="cost.byDepartment || []" :columns="costDeptCols" size="small"
                   :row-key="r => r.departmentId || 'none'" :pagination="costPager"
                   :locale="{ emptyText: '该时间范围内没有用量' }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'cost'">{{ record.cost != null ? fmtCost(record.cost) : '未计价' }}</template>
            </template>
          </a-table>
        </div>
      </a-collapse-panel>
    </a-collapse>
  </div>
</template>

<script setup>
// 页签子组件：上下文由父页 provide('dashCtx') 交出（键清单见 ./dashCtx.js）。
// 解构出的仍是 ref（父页传的是普通对象），模板顶层自动解包，读写与写在父页时一致。
import { inject } from 'vue'

const dashCtx = inject('dashCtx')
const { costRange, loadCost, costRangeLabel, cost, budgetRows, openQuota, fmtTokensCompact, costEl, modelEl, modelRows, modelColor, modelPct, fmtCost, userBarWidth, quotas, quotaCols, quotaLoading, removeQuota, unpricedList, UNPRICED_SHOWN, shownUnpriced, unpricedAll, costTenantCols, costUserCols, costModelCols, costDeptCols, costPager } = dashCtx
</script>
<style scoped src="./DashboardPage.css"></style>
