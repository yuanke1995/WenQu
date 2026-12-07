// @ts-check
// 成员管理页「用户编辑」的校验与落库口径（从 useMembersEdit 再拆）：
// 新建账号的格式校验、到期清单缺失的硬拦截、归属变更的单独一步。

import { message } from 'ant-design-vue'
import { createUser, updateUser, moveMemberTenant } from '../../api'

/** 新建账号的三条格式校验；返回错误文案，空串表示通过 */
function checkNewUser(f) {
  const uid = String(f.uid || '').trim()
  if (!uid) return { uidError: '请填写登录账号', pwdError: '' }
  if (!/^[A-Za-z0-9_@.-]+$/.test(uid)) return { uidError: '仅允许字母、数字及 _ @ . -', pwdError: '' }
  if (!f.password || f.password.length < 6) return { uidError: '', pwdError: '密码至少 6 位' }
  if (f.password !== f.confirm) return { uidError: '', pwdError: '两次输入的密码不一致' }
  return null
}

/** 提交载荷：只有手动授予的角色才带到期时间（IdP 组映射的到期由上游管） */
function payloadOf(f, manualRoleList) {
  const base = { username: f.username, departmentId: f.departmentId || '', roles: (f.roles && f.roles.length ? f.roles : ['user']) }
  const roleExpires = {}
  for (const c of manualRoleList.value) if (f.roleExpires && f.roleExpires[c]) roleExpires[c] = f.roleExpires[c]
  return { base, roleExpires }
}

/** 归属变更：只改账号归属，不动他已产出的资源，所以单独一步、单独报错 */
async function moveTenantIfChanged(f, { enterprise, isSuper, loadTenants }) {
  const changed = enterprise.value && f.isEdit && isSuper.value && f.tenantId && f.tenantId !== f.origTenant
  if (!changed) return true
  const mv = await moveMemberTenant(f.uid, f.tenantId)
  if (!mv.success) { message.error(mv.msg || '归属变更失败'); return false }
  await loadTenants()
  return true
}

/**
 * 保存用户：新建或更新，企业版超管改归属时再单独走一步。
 * @param {object} deps
 * @param {any} deps.userForm 表单 ref
 * @param {any} deps.manualRoleList 手动角色 computed（只有这些才有到期）
 * @param {any} deps.expiryKnown 到期清单是否读到
 * @param {any} deps.enterprise 是否企业版
 * @param {any} deps.isSuper 是否超管
 * @param {any} deps.loadTenants 租户清单重载
 * @param {any} deps.afterSaved 保存成功后的刷新（列表/概览/到期）
 */
export async function saveMemberUser({ userForm, manualRoleList, expiryKnown, enterprise, isSuper, loadTenants, afterSaved }) {
  const f = userForm.value
  if (!f.isEdit) {
    const bad = checkNewUser(f)
    if (bad) return bad
  }
  // 到期清单没读到时不保存：后端按「全量替换手动角色」写，缺了 roleExpires 就是把已有的临期改成永久
  if (f.isEdit && !expiryKnown.value) {
    message.error('临时授权的到期时间没读到，本次不能保存（保存会把已有的临期改成永久）。请重试。')
    return null
  }
  const { base, roleExpires } = payloadOf(f, manualRoleList)
  const r = f.isEdit
    ? await updateUser(f.uid, { ...base, status: f.status, roleExpires })
    : await createUser({ ...base, uid: String(f.uid).trim(), password: f.password })
  if (!r.success) { message.error(r.msg || '保存失败'); return null }
  if (!await moveTenantIfChanged(f, { enterprise, isSuper, loadTenants })) return null
  message.success('已保存')
  await afterSaved()
  return null
}
