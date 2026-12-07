<template>
  <div class="app-page">
    <div class="app-page-head">
      <div class="head-title">
        <h1 class="app-page-title">权限管理</h1>
      </div>
      <div class="pg-head-acts">
        <button class="app-btn ghost" type="button" @click="openEffective('')">
          <eye-outlined /> 有效权限查询
        </button>
        <button v-if="view === 'roles'" class="app-btn" type="button" @click="openRoleCreate">
          <plus-outlined /> 新建角色
        </button>
      </div>
    </div>

    <div class="app-page-body pg-body">
      <overview-strip :summary="summary" :active="view" @pick="onPick" />

      <nav class="pg-nav" role="tablist" aria-label="权限管理分区">
        <button v-for="v in navItems" :key="v.key" type="button" class="pg-nav-item"
                :class="{ on: view === v.key }" role="tab" :aria-selected="view === v.key"
                @click="setView(v.key)">
          {{ v.label }}
          <span v-if="v.count !== null" class="pg-nav-count">{{ v.count }}</span>
        </button>
        <span class="pg-nav-sep"></span>
        <span class="pg-nav-group">接入与治理</span>
        <button v-for="t in accessTabs" :key="t.key" type="button" class="pg-nav-item"
                :class="{ on: view === 'access' && accessTab === t.key }"
                role="tab" :aria-selected="view === 'access' && accessTab === t.key"
                @click="openAccess(t.key)">
          {{ t.name }}
        </button>
      </nav>

      <PermissionsRoles v-if="view === 'roles'" />
      <PermissionsMenus v-else-if="view === 'menus'" />
      <PermissionsApis v-else-if="view === 'apis'" />
      <div v-else-if="activeAccess" class="pg-access">
        <component :is="activeAccess" />
      </div>
    </div>

    <PermissionsModals />
  </div>
</template>

<script setup>
// 权限管理页（2026-12 拆分）：1127 → 装配层 + 四个子视图 + 三个域模块 + 一份元数据。
// 子视图只做渲染；导航/概览、角色、菜单、接口四块各自成域；图标白名单在 permissionsMeta。
import { ref, computed, watch, provide } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { EyeOutlined, PlusOutlined } from '@ant-design/icons-vue'
import OverviewStrip from '../components/permissions/OverviewStrip.vue'
import PermissionsRoles from './permissions/PermissionsRoles.vue'
import PermissionsMenus from './permissions/PermissionsMenus.vue'
import PermissionsApis from './permissions/PermissionsApis.vue'
import PermissionsModals from './permissions/PermissionsModals.vue'
import IdentityProvidersPage from './IdentityProvidersPage.vue'
import ServiceAccountsPage from './ServiceAccountsPage.vue'
import { usePermissionsNav } from './permissions/usePermissionsNav'
import { usePermissionsRoles } from './permissions/usePermissionsRoles'
import { usePermissionsMenus } from './permissions/usePermissionsMenus'
import { usePermissionsApis } from './permissions/usePermissionsApis'

const route = useRoute()
const router = useRouter()

/* ==================== 导航 / 概览 ==================== */
// 接入与治理的 Tab 组件在页面侧注册（usePermissionsNav 是纯 JS 模块，不 import .vue）
const nav = usePermissionsNav({
  route, router,
  accessComponents: { identity: IdentityProvidersPage, service: ServiceAccountsPage }
})
const { view, accessTabs, activeAccess, activeAccessKey, setView, openAccess, onPick, summary, roleStats, navItems, loadOverview } = nav

/* ==================== 数据清单（三域共用） ==================== */
const menus = ref([])
const roles = ref([])

const menuDomain = usePermissionsMenus({ menus, loadOverview })
const { loadMenus, loadMenuRoles } = menuDomain

const roleDomain = usePermissionsRoles({ roles, route, router, loadOverview })
const { loadRoles } = roleDomain

const apiDomain = usePermissionsApis({ menus, loadMenus, loadOverview })
const { loadApis, catalog } = apiDomain

/* ==================== 页签切换 → 按需加载 ==================== */
watch(view, v => {
  if (v === 'roles') {
    loadRoles(); loadMenus(); apiDomain.loadCatalog(); loadOverview()
  } else if (v === 'menus') {
    loadMenus(); loadMenuRoles(); loadOverview()
  } else if (v === 'apis') {
    loadApis(); loadOverview()
  }
}, { immediate: true })

// ==================== 子视图上下文 ====================
// provide 不会回灌给提供者自己：本文件模板用到的名字（view/summary/navItems/openEffective 等）
// 必须在本地可见，因此下面显式解构，而不是只塞进 pageCtx。
const { openEffective, openRoleCreate } = roleDomain
const accessTab = computed(() => activeAccessKey.value)

const pageCtx = {
  route, view, summary, roleStats, navItems, accessTabs, activeAccess,
  menus, roles, catalog,
  ...nav,
  ...roleDomain,
  ...menuDomain,
  ...apiDomain,
  accessTab
}
provide('permPageCtx', pageCtx)
</script>

<style scoped src="./permissions/PermissionsPage.css"></style>
