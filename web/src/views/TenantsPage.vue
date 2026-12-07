<template>
  <div class="app-page">
    <div class="app-page-head">
      <h1 class="app-page-title">租户与开通</h1>
      <span class="head-count" v-if="superadmin">共 <b>{{ tenants.length }}</b> 个租户</span>
      <button v-if="superadmin" class="app-btn" style="margin-left:auto" @click="openCreate">
        <plus-outlined /> 新租户
      </button>
    </div>

    <div class="app-page-body">
      <TenantsOverview />

      <a-tabs v-model:active-key="tab" @change="onTabChange">
        <a-tab-pane key="tenants" tab="租户">
          <TenantsList />
        </a-tab-pane>

        <a-tab-pane key="requests">
          <template #tab>开通申请<span v-if="pendingCount" class="tab-badge">{{ pendingCount }}</span></template>
          <TenantsRequests />
        </a-tab-pane>

        <a-tab-pane key="invites" tab="开通邀请">
          <TenantsInvites />
        </a-tab-pane>

        <a-tab-pane key="settings" tab="开通设置">
          <TenantsSettings />
        </a-tab-pane>
      </a-tabs>
    </div>

    <TenantsModals />
  </div>
</template>

<script setup>
// 租户与开通页（2026-12 拆分）：1076 → 装配层 + 六个子视图 + 三个域模块 + 一份口径表。
// 子视图只做渲染；租户清单/申请审批/邀请设置三块各自成域。
import { ref, watch, provide } from 'vue'
import { useRoute } from 'vue-router'
import { PlusOutlined } from '@ant-design/icons-vue'
import { isSuperadminSync } from '../utils/auth'
import { fmtClock } from '../utils/format'
import TenantsOverview from './tenants/TenantsOverview.vue'
import TenantsList from './tenants/TenantsList.vue'
import TenantsRequests from './tenants/TenantsRequests.vue'
import TenantsInvites from './tenants/TenantsInvites.vue'
import TenantsSettings from './tenants/TenantsSettings.vue'
import TenantsModals from './tenants/TenantsModals.vue'
import { useTenantsList } from './tenants/useTenantsList'
import { useTenantRequests } from './tenants/useTenantRequests'
import { useTenantInvites } from './tenants/useTenantInvites'
import {
  planOptions, planLabel, statusText, fmtTokens, fmtDate, fmtBytes,
  reqStatusLabel, reqStatusColor, materialsOf,
  inviteStatusLabel, inviteStatusColor, tenantCols, inviteCols
} from './tenants/tenantsFormat'

const superadmin = isSuperadminSync()
const route = useRoute()

/* ==================== 页签：状态落 URL ==================== */
const TAB_KEYS = ['requests', 'invites', 'settings']
const tab = ref(TAB_KEYS.includes(String(route.query.tab)) ? String(route.query.tab) : 'tenants')
watch(() => route.query.tab, v => { if (TAB_KEYS.includes(String(v))) tab.value = String(v) })

/* ==================== 三个域模块 ==================== */
const list = useTenantsList({ superadmin })
const reqs = useTenantRequests({ superadmin, saving: list.saving, load: list.load })
const invites = useTenantInvites({ superadmin })
const { loadRequests, filteredRequests } = reqs

// 切筛选后若当前选中申请不在新列表里，自动落到第一条（原来由 watch 做）
watch(filteredRequests, () => reqs.syncActive())

const fmtTime = s => fmtClock(s, 16, '')
function goRequests() { tab.value = 'requests' }
function onTabChange(k) {
  if (k === 'requests') loadRequests()
  if (k === 'invites') invites.loadInvites()
  if (k === 'settings') invites.loadAuto()
}

// 首次进入：清单与申请总是拉；另外两个页签按需
list.load()
loadRequests()
if (tab.value === 'invites') invites.loadInvites()
if (tab.value === 'settings') invites.loadAuto()

// ==================== 子视图上下文 ====================
// provide 不会回灌给提供者自己：本文件模板用到的名字（tenants/pendingCount/openCreate 等）
// 必须在本地可见，因此下面显式解构，而不是只塞进 pageCtx。
const { tenants, openCreate } = list
const { pendingCount } = reqs

const pageCtx = {
  superadmin, tab, fmtTime, goRequests, onTabChange,
  planOptions, planLabel, statusText, fmtTokens, fmtDate, fmtBytes,
  reqStatusLabel, reqStatusColor, materialsOf, inviteStatusLabel, inviteStatusColor,
  tenantCols, inviteCols,
  ...list, ...reqs, ...invites
}
provide('txPageCtx', pageCtx)
</script>

<style scoped src="./tenants/TenantsPage.css"></style>
