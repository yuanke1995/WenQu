// @ts-check
// 成员管理页的数据字典域（从 MembersPage.vue 抽出）：部门 / 角色 / 认证源 / 租户四张清单。
//
// 抽出理由：四个 loader 是纯数据管道，与列表筛选、部门树、邀请无关；
// 三个页签都要用，但各自只需要其中几张（懒加载账仍在页面侧，因为它还管 users/invites）。

import { computed } from 'vue'
import { isSuperadminSync, tenantStateSync, profileSync } from '../../utils/auth'
import { listDepartments, listRoleOptions, listIdentityProviders, listTenants } from '../../api'

/**
 * @param {object} deps
 * @param {any} deps.departments 部门清单 ref
 * @param {any} deps.roles 角色清单 ref
 * @param {any} deps.providers 认证源清单 ref
 * @param {any} deps.tenants 租户清单 ref
 */
export function useMembersLookups({ departments, roles, providers, tenants }) {
  const isSuper = computed(() => isSuperadminSync())
  const enterprise = profileSync() !== 'standard'

  const tenantOptionsList = computed(() => tenants.value
    .filter(t => t.status !== 0)
    .map(t => ({ value: t.id, label: `${t.name}（${t.id}）` })))
  const inviteTenantName = computed(() => {
    const t = tenantStateSync()
    return t ? t.name : '当前租户'
  })
  const deptOptions = computed(() => departments.value.map(d => ({ label: d.name, value: d.id })))

  async function loadDepartments() {
    const r = await listDepartments()
    departments.value = (r && r.data) || []
  }
  async function loadRoles() {
    const r = await listRoleOptions()
    roles.value = (r && r.data) || []
  }
  async function loadProviders() {
    // 统一认证源表（OIDC/SAML/SCIM/LDAP 四类同一份数据）——「认证方式」列的 providerId 都在这里
    const r = await listIdentityProviders()
    providers.value = ((r && r.data) || []).map(p => ({ id: p.id, name: p.name }))
  }
  async function loadTenants() {
    // 标准档单租户：租户清单端点 404，这里直接按空清单收口，免得页签加载报「N 项数据加载失败」
    if (!enterprise) { tenants.value = []; return }
    const r = await listTenants()
    tenants.value = (r && r.data) || []
  }

  return {
    isSuper, enterprise, tenantOptionsList, inviteTenantName, deptOptions,
    loadDepartments, loadRoles, loadProviders, loadTenants
  }
}

/** 页签 → 该页签渲染真正要用的数据（users/invites 的 loader 在页面侧） */
export const TAB_DEPS = {
  users: ['users', 'departments', 'roles', 'providers', 'tenants'],
  departments: ['departments', 'users', 'roles'],
  invites: ['invites', 'roles', 'departments', 'tenants']
}
