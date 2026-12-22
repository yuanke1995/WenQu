// @ts-check
// RBAC 权限管理（菜单 / 接口 / 角色 / 服务账号 / 数据范围）
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request } from './http.js'

// ==================== RBAC 权限管理（菜单 / 接口 / 角色） ====================
export const listMenus = () => request('/menu/list')

export const createMenu = body => request('/menu', { method: 'POST', body: JSON.stringify(body) })

export const updateMenu = (id, body) => request(`/menu/${encodeURIComponent(id)}`, { method: 'PUT', body: JSON.stringify(body) })

export const deleteMenu = id => request(`/menu/${encodeURIComponent(id)}`, { method: 'DELETE' })

/** 我的侧栏布局：读 {customized, order, hidden} / 存 {order, hidden, reset}。纯个人偏好，不影响他人 */
export const getMyMenuLayout = () => request('/menu/my-layout')

export const saveMyMenuLayout = body => request('/menu/my-layout', { method: 'PUT', body: JSON.stringify(body) })

export const listApis = () => request('/api/list')

export const createApi = body => request('/api', { method: 'POST', body: JSON.stringify(body) })

export const updateApi = (id, body) => request(`/api/${encodeURIComponent(id)}`, { method: 'PUT', body: JSON.stringify(body) })

export const deleteApi = id => request(`/api/${encodeURIComponent(id)}`, { method: 'DELETE' })

export const listRoles = () => request('/role/list')

export const listRoleOptions = () => request('/role/options')

export const createRole = body => request('/role', { method: 'POST', body: JSON.stringify(body) })

export const updateRole = (code, body) => request(`/role/${encodeURIComponent(code)}`, { method: 'PUT', body: JSON.stringify(body) })

export const deleteRole = code => request(`/role/${encodeURIComponent(code)}`, { method: 'DELETE' })

export const getRolePermissions = code => request(`/role/${encodeURIComponent(code)}/permissions`)

/** 授权点目录：权限页按授权点粒度勾选；目录事实源在代码注解，扫描器启动登记 */
export const getPermissionCatalog = () => request('/role/permission-catalog')

/** 按授权点保存角色权限（menuIds + permissions + denies）
 *  denies=[{permissionCode, exempt}]：不传这个参数=本次不动 deny 行，传空表=清空 */
export const saveRolePermissionPoints = (code, menuIds, permissions, denies) =>
  request(`/role/${encodeURIComponent(code)}/permissions`, {
    method: 'PUT',
    body: JSON.stringify(denies === undefined ? { menuIds, permissions } : { menuIds, permissions, denies })
  })

/** 服务账号：清单 / 建号（响应含明文令牌，只此一次）/ 编辑 / 轮换 / 删除 / 角色回显 */
export const listServiceAccounts = () => request('/service-account/list')

export const createServiceAccount = body => request('/service-account', { method: 'POST', body: JSON.stringify(body) })

export const updateServiceAccount = (id, body) =>
  request(`/service-account/${encodeURIComponent(id)}`, { method: 'PUT', body: JSON.stringify(body) })

export const rotateServiceAccountToken = id =>
  request(`/service-account/${encodeURIComponent(id)}/rotate`, { method: 'POST' })

export const deleteServiceAccount = id => request(`/service-account/${encodeURIComponent(id)}`, { method: 'DELETE' })

export const getServiceAccountRoles = id => request(`/service-account/${encodeURIComponent(id)}/roles`)

/** 有效授权点视图（给定 uid 算实际可用授权点集；排查「为什么进不去/为什么进得来」用） */
export const getEffectivePermissions = uid => request(`/role/effective/${encodeURIComponent(uid)}`)

/** 各角色成员数（角色列表徽标） */
export const getRoleMemberCounts = () => request('/role/members-counts')

/** 角色成员清单 */
export const getRoleMembers = code => request(`/role/${encodeURIComponent(code)}/members`)

/** 授权点 → 已授权角色映射（接口页反查列） */
export const getPermissionRoles = () => request('/role/permission-roles')

/** 权限域概览（角色/菜单/接口/授权点规模与各角色统计；只读聚合） */
export const getRoleOverview = () => request('/role/overview')

/** 菜单 → 可见角色（菜单页反查列；只读） */
export const getMenuRoles = () => request('/role/menu-roles')

/** 即将到期的临时授权清单 */
export const getExpiringRoles = days => request(`/role/expiring?days=${days || 7}`)

/** 角色数据范围 */
export const getRoleDataScope = code => request(`/role/${encodeURIComponent(code)}/data-scope`)

/** 保存角色数据范围 */
export const saveRoleDataScope = (code, scopeType, departmentId) =>
  request(`/role/${encodeURIComponent(code)}/data-scope`, { method: 'PUT', body: JSON.stringify({ scopeType, departmentId }) })
