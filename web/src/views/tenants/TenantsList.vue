<template>
<a-spin :spinning="loading">
  <a-table v-if="tenants.length" :data-source="tenants" :columns="tenantCols" row-key="id"
           :pagination="false" size="middle" table-layout="fixed" :scroll="{ x: 960 }">
    <template #bodyCell="{ column, record }">
      <template v-if="column.key === 'id'">
        <div class="tx-tenant-name">{{ record.name }}</div>
        <code class="tx-tenant-id">{{ record.id }}</code>
      </template>
      <template v-else-if="column.key === 'status'">
        <template v-if="superadmin">
          <a-tag v-if="record.status === 2" color="orange">已归档</a-tag>
          <template v-else>
            <a-switch :checked="record.status === 1" size="small"
                      :disabled="record.id === 'default'"
                      @change="v => onToggleTenant(record, v)" />
            <span v-if="record.id === 'default'" class="hint-inline">默认租户不可停用</span>
          </template>
        </template>
        <a-tag v-else :color="record.status === 1 ? 'green' : (record.status === 2 ? 'orange' : 'red')">
          {{ statusText(record.status) }}
        </a-tag>
      </template>
      <template v-else-if="column.key === 'plan'">
        <span class="tx-plan" :class="record.plan || 'standard'">{{ planLabel(record.plan) }}</span>
      </template>
      <template v-else-if="column.key === 'members'">{{ record.members }} 人</template>
      <template v-else-if="column.key === 'tokens'">{{ record.tokensThisMonth != null ? fmtTokens(record.tokensThisMonth) : '—' }}</template>
      <template v-else-if="column.key === 'contact'">{{ record.contact || '—' }}</template>
      <template v-else-if="column.key === 'note'">
        <span class="tenant-note">{{ record.note || '—' }}</span>
      </template>
      <template v-else-if="column.key === 'action'">
        <a-space>
          <a-button type="link" size="small" @click="openDetail(record)">详情</a-button>
          <a-button type="link" size="small" @click="openBrand(record)">品牌</a-button>
          <a-popconfirm v-if="superadmin && record.status === 2" title="恢复后该租户成员即可重新登录" ok-text="恢复"
                        cancel-text="取消" @confirm="doRestore(record)">
            <a-button type="link" size="small">恢复</a-button>
          </a-popconfirm>
        </a-space>
      </template>
    </template>
  </a-table>
  <a-empty v-else description="还没有租户（单租户部署只有 default 一个）" />
  <div class="form-tip" style="margin-top:8px">
    停用只挡该租户成员登录，数据一律保留；归档为只读、可恢复，彻底清除走运维脚本。
  </div>
</a-spin>
</template>

<script setup>
import { inject } from 'vue'

// 租户清单（从 TenantsPage.vue 抽出）：表格 + 启停开关 + 详情/品牌/恢复入口。
// 只做渲染；取数与写操作在 useTenantsList。
const {
  loading, tenants, tenantCols, superadmin, onToggleTenant,
  planLabel, statusText, fmtTokens, openDetail, openBrand,
  doRestore
} = inject('txPageCtx')
</script>

<style scoped src="./TenantsPage.css"></style>
