<template>
<!-- ==================== 平台概览 ==================== -->
<div v-if="superadmin && overview" class="tx-kpis">
  <div class="tx-kpi">
    <div class="tx-kpi-n">{{ overview.total }}</div>
    <div class="tx-kpi-l">租户总数</div>
    <div class="tx-kpi-d">启用 {{ overview.active }} · 停用 {{ overview.suspended }} · 归档 {{ overview.archived }}</div>
  </div>
  <div class="tx-kpi warn" :class="{ clickable: overview.pendingRequests > 0 }" @click="goRequests">
    <div class="tx-kpi-n">{{ overview.pendingRequests }}</div>
    <div class="tx-kpi-l">待审申请</div>
    <div class="tx-kpi-d">{{ overview.pendingRequests ? '最久等待 ' + overview.oldestPendingHours + ' 小时' : '暂无待办' }}</div>
  </div>
  <div class="tx-kpi">
    <div class="tx-kpi-n">{{ overview.newThisMonth }}</div>
    <div class="tx-kpi-l">本月新开通</div>
    <div class="tx-kpi-d">按租户创建时间统计</div>
  </div>
  <div class="tx-kpi">
    <div class="tx-kpi-n">{{ totalMembers }}</div>
    <div class="tx-kpi-l">平台成员</div>
    <div class="tx-kpi-d">所有租户成员合计</div>
  </div>
</div>
</template>

<script setup>
import { inject } from 'vue'

// 平台概览条（从 TenantsPage.vue 抽出）：四个 KPI，待审申请那张可点直达审批队列。
const {
  superadmin, overview, totalMembers, goRequests
} = inject('txPageCtx')
</script>

<style scoped src="./TenantsPage.css"></style>
