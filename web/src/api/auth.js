// @ts-check
// 登录鉴权、单点登录、统一认证源与身份同步
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { request } from './http.js'

// （参数组「灰度应用」接口已随检索全局默认值层退役：/eval/apply、/eval/apply/status、/eval/apply/rollback）

/** 身份与权限：返回 { user, admin }——admin=true 时前端展示文档/看板/评估/设置等管理入口 */
export const getAuthMe = () => request('/auth/me')

// ---- 登录鉴权（本地登录） ----
export const getFirstRun = () => request('/auth/first-run')

export const loginApi = (identifier, password) =>
  request('/auth/login', { method: 'POST', body: JSON.stringify({ identifier, password }) })

export const initializeAdmin = (uid, username, password) =>
  request('/auth/initialize', { method: 'POST', body: JSON.stringify({ uid, username, password }) })

export const logoutApi = () => request('/auth/logout', { method: 'POST' })

// ---- 单点登录（OIDC）：登录页探测 → 取授权地址 → 回调页兑换一次性 code ----
// 三者都在「还没有本系统登录令牌」阶段调用（后端已放行登录门禁）。
export const getOidcConfig = () => request('/auth/oidc/config')

export const getOidcLoginUrl = (providerId, redirectPath) =>
  request(`/auth/oidc/login-url?providerId=${encodeURIComponent(providerId || '')}&redirectPath=${encodeURIComponent(redirectPath || '/')}`)

export const exchangeOidcCode = code =>
  request('/auth/oidc/exchange-code', { method: 'POST', body: JSON.stringify({ code }) })

export const unbindIdentity = (uid, providerId) =>
  request(`/user/${encodeURIComponent(uid)}/identity-binding/${encodeURIComponent(providerId)}`, { method: 'DELETE' })

export const changePasswordApi = (oldPassword, newPassword) =>
  request('/auth/password', { method: 'POST', body: JSON.stringify({ oldPassword, newPassword }) })

export const resetUserPassword = (uid, password) =>
  request(`/user/${encodeURIComponent(uid)}/password`, { method: 'PUT', body: JSON.stringify({ password }) })

// ---- 统一认证源（SAML/SCIM/LDAP）与身份同步（管理员）----
export const listIdentityProviders = () => request('/identity/providers')

export const createIdentityProvider = payload =>
  request('/identity/providers', { method: 'POST', body: JSON.stringify(payload) })

export const updateIdentityProvider = (id, payload) =>
  request(`/identity/providers/${encodeURIComponent(id)}`, { method: 'PUT', body: JSON.stringify(payload) })

export const deleteIdentityProvider = id =>
  request(`/identity/providers/${encodeURIComponent(id)}`, { method: 'DELETE' })

export const testIdentityProvider = id =>
  request(`/identity/providers/${encodeURIComponent(id)}/test`, { method: 'POST' })

export const listGroupMappings = providerId =>
  request(`/identity/mappings?providerId=${encodeURIComponent(providerId)}`)

export const createGroupMapping = payload =>
  request('/identity/mappings', { method: 'POST', body: JSON.stringify(payload) })

export const updateGroupMapping = (id, payload) =>
  request(`/identity/mappings/${encodeURIComponent(id)}`, { method: 'PUT', body: JSON.stringify(payload) })

export const deleteGroupMapping = id =>
  request(`/identity/mappings/${encodeURIComponent(id)}`, { method: 'DELETE' })

export const triggerIdentitySync = providerId =>
  request(`/identity/sync/${encodeURIComponent(providerId)}`, { method: 'POST' })

export const listSyncLogs = (providerId, limit = 20) =>
  request(`/identity/sync/logs?providerId=${encodeURIComponent(providerId)}&limit=${limit}`)
