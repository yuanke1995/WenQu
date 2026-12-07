<template>
  <div class="app-page">
    <div class="app-page-head">
      <div class="head-title">
        <h3 class="app-page-title">成员管理</h3>
      </div>
      <div class="head-acts">
        <button class="app-btn ghost" @click="goTab('invites')"><MailOutlined /> 邀请成员</button>
        <button class="app-btn" @click="openUserCreate"><PlusOutlined /> 新建用户</button>
        <!-- 租户相关动作已收口到「租户与开通」：这里只保留跳转，不在成员页复制第二套 -->
        <router-link v-if="isSuper && enterprise" to="/tenants" class="app-btn ghost">租户与开通 →</router-link>
      </div>
    </div>

    <MembersOverview />

    <!-- 页签式 Tab：与「智能体工作台」同一形态。状态落 URL(?tab=)，刷新/回退/分享可还原 -->
    <a-tabs v-model:active-key="tab" class="pg-tabs">
      <a-tab-pane key="users">
        <template #tab><span class="pg-tab">用户<i v-if="overview.total" class="pg-badge">{{ overview.total }}</i></span></template>
      </a-tab-pane>
      <a-tab-pane key="departments">
        <template #tab><span class="pg-tab">部门<i v-if="departments.length" class="pg-badge">{{ departments.length }}</i></span></template>
      </a-tab-pane>
      <a-tab-pane key="invites">
        <template #tab><span class="pg-tab">邀请与在途<i v-if="overview.pendingInvites" class="pg-badge warn">{{ overview.pendingInvites }}</i></span></template>
      </a-tab-pane>
    </a-tabs>

    <div class="app-page-body mem-body">
      <MembersUsers v-if="tab === 'users'" />
      <MembersDepts v-else-if="tab === 'departments'" />
      <MembersInvites v-else />
    </div>

    <MembersModals />
  </div>
</template>

<script setup>
// 成员管理页（2026-12 拆分）：1185 → 装配层 + 五个子视图 + 四个域模块。
// 子视图只做渲染，取数与写操作全在 members/ 下的 use* 里；本文件只负责
// 「把域模块接起来 → provide 给子视图 → 提供跨域动作」。
import { ref, reactive, computed, watch, onMounted, provide } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { MailOutlined, PlusOutlined } from '@ant-design/icons-vue'
import { getUserOverview } from '../api'
import MembersOverview from './members/MembersOverview.vue'
import MembersUsers from './members/MembersUsers.vue'
import MembersDepts from './members/MembersDepts.vue'
import MembersInvites from './members/MembersInvites.vue'
import MembersModals from './members/MembersModals.vue'
import { createMembersFormat } from './members/membersFormat'
import { useMembersLookups, TAB_DEPS } from './members/useMembersLookups'
import { useMembersUsers, statusOptions, roleSourceOptions } from './members/useMembersUsers'
import { useMembersDepts } from './members/useMembersDepts'
import { useMembersInvites } from './members/useMembersInvites'
import { useMembersEdit } from './members/useMembersEdit'

/* ==================== 页签：状态落 URL ==================== */
const route = useRoute()
const router = useRouter()
const TABS = ['users', 'departments', 'invites']
const tab = computed({
  get: () => (TABS.includes(route.query.tab) ? route.query.tab : 'users'),
  set: v => router.replace({ path: '/members', query: v === 'users' ? {} : { tab: v } })
})
const goTab = t => { tab.value = t }

/* ==================== 概览条 ==================== */
const overview = ref({})
const loadOverview = async () => {
  try {
    const r = await getUserOverview()
    // 失败时保持空对象：界面显示「—」，不把整页打成错误态
    overview.value = (r && r.data) || {}
  } catch (e) {
    overview.value = {}
  }
}

/* ==================== 四张数据字典 ==================== */
const departments = ref([])
const tenants = ref([])
const roles = ref([])
const providers = ref([])
const lookups = useMembersLookups({ departments, roles, providers, tenants })
const { isSuper, enterprise, tenantOptionsList, inviteTenantName, deptOptions } = lookups

/* ==================== 四个域模块 ==================== */
// 编辑域与用户列表互相需要（列表的临期提醒用 expiringSoon，编辑保存后要重拉列表）：
// 用可变转发器打破循环——先给个空函数，两个域都建好后再回填。
let reloadUsersNow = () => {}
const edit = useMembersEdit({
  roles, enterprise, isSuper,
  loadTenants: lookups.loadTenants,
  reloadUsers: () => reloadUsersNow(),
  loadOverview
})

const users = useMembersUsers({ tab, expiringSoon: edit.expiringSoon, providers, departments })
const { loading } = users
reloadUsersNow = users.reloadUsers

const depts = useMembersDepts({
  departments, roles, overview,
  gotoUsersByDept: users.gotoUsersByDept,
  loadOverview, loadDepartments: lookups.loadDepartments
})

const invites = useMembersInvites({ roles, departments, loadOverview })

const fmt = createMembersFormat({ roles, departments, providers })

/* ==================== 懒加载账：页签 → 需要的清单 ==================== */
const loaded = reactive({ users: false, departments: false, roles: false, providers: false, tenants: false, invites: false })
const LOADERS = {
  users: users.reloadUsers,
  departments: lookups.loadDepartments,
  roles: lookups.loadRoles,
  providers: lookups.loadProviders,
  tenants: lookups.loadTenants,
  invites: invites.loadInvites
}
async function loadData(names, { force = false } = {}) {
  const todo = force ? names : names.filter(n => !loaded[n])
  if (!todo.length) return
  loading.value = true
  try {
    const res = await Promise.allSettled(todo.map(n => LOADERS[n]()))
    const failed = []
    res.forEach((r, i) => {
      if (r.status === 'fulfilled') loaded[todo[i]] = true
      else failed.push(todo[i])
    })
    if (failed.length) message.error(`${failed.length} 项数据加载失败，切换页签可重试`)
  } finally { loading.value = false }
}

watch(tab, t => {
  loadData(TAB_DEPS[t])
  if (t === 'invites') invites.loadInvites()
}, { immediate: true })
onMounted(() => { loadOverview(); edit.loadExpiring() })

// ==================== 子视图上下文 ====================
// 子视图不直接改注入的 ref：所有切换都走这里的方法（page 侧单一写入口）。
// provide 不会回灌给提供者自己——本文件模板用到的名字（tab/overview/openUserCreate 等）必须本地可见。
const { openUserCreate } = edit
const pageCtx = {
  // 页签 / 概览
  tab, overview, numOrDash: fmt.numOrDash, preset: users.preset,
  // 数据字典
  departments, tenants, roles, providers, isSuper, enterprise, tenantOptionsList, deptOptions,
  // 展示口径
  fmt: fmt.fmt, deptName: fmt.deptName, roleLabel: fmt.roleLabel, roleCodes: fmt.roleCodes,
  providerName: fmt.providerName, hasIdpRole: fmt.hasIdpRole, statusPill: fmt.statusPill, statusText: fmt.statusText,
  inviteRoleText: fmt.inviteRoleText, inviteStatusText: fmt.inviteStatusText, inviteStatusPill: fmt.inviteStatusPill,
  // 用户列表 / 部门 / 邀请 / 编辑
  ...users, statusOptions, roleSourceOptions,
  ...depts,
  ...invites, inviteTenantName,
  ...edit
}
provide('memPageCtx', pageCtx)
</script>

<style scoped src="./members/MembersPage.css"></style>
