// @ts-check
// 成员管理页「成员编辑」域（从 MembersPage.vue 抽出）：用户新建/编辑弹窗、临时授权到期、
// 重置密码、状态开关、删除、360 抽屉与批量操作入口。
//
// 抽出理由：约 260 行，只关心「一个人的属性怎么改」；与列表筛选、部门树、邀请无关。
// 到期清单与保存口径分别再拆到 useMembersExpiry / membersSave（保存的硬拦截在那里）。

import { ref, computed } from 'vue'
import { message } from 'ant-design-vue'
import { deleteUser, updateUser, resetUserPassword, unbindIdentity } from '../../api'
import { useMembersExpiry } from './useMembersExpiry'
import { saveMemberUser } from './membersSave'

function blankUser() {
  return {
    isEdit: false, uid: '', username: '', password: '', confirm: '',
    departmentId: undefined, roles: ['user'], status: 1,
    tenantId: 'default', origTenant: 'default', roleExpires: {}, roleSources: {}
  }
}

/**
 * @param {object} deps
 * @param {any} deps.roles 角色清单 ref
 * @param {any} deps.enterprise 是否企业版
 * @param {any} deps.isSuper 是否超管
 * @param {any} deps.loadTenants 租户清单重载（归属变更后要刷新）
 * @param {any} deps.reloadUsers 用户列表重载
 * @param {any} deps.loadOverview 概览重载
 */
function useRoleOptions(roles, userForm) {
  const roleOptions = computed(() => roles.value.map(r => {
    const src = (userForm.value.roleSources || {})[r.code]
    const idpLocked = src === 'idp'
    return {
      label: r.name + (idpLocked ? '（组映射授予，不可改）' : ''),
      value: r.code,
      disabled: idpLocked
    }
  }))
  const roleTip = computed(() => {
    const picked = userForm.value.roles || []
    if (!picked.length) return '至少保留一个角色，否则按「成员」权限判定。'
    if (picked.some(c => (roles.value.find(x => x.code === c) || {}).adminFlag === 1)) {
      return '已包含管理员级角色：该用户可访问全部管理功能（并集放大权限）。'
    }
    return '手动角色与 IdP 组映射角色并存（并集判定）；组映射授予的角色在成员管理中不可改。'
  })
  return { roleOptions, roleTip }
}

export function useMembersEdit({ roles, enterprise, isSuper, loadTenants, reloadUsers, loadOverview }) {
  const saving = ref(false)
  const expiry = useMembersExpiry()
  const { expiringAll, expiryKnown, expiringFailed, expiringSoon, loadExpiring } = expiry

  /* ==================== 用户新建/编辑 ==================== */
  const userModal = ref(false)
  const userForm = ref(/** @type {any} */ (blankUser()))
  const uidError = ref('')
  const pwdError = ref('')
  const expiryOpen = ref(false)

  function expiryOf(uid) {
    const out = {}
    for (const e of expiringAll.value) {
      if (e.uid !== uid || e.grantedBy === 'idp') continue
      if (e.roleCode && e.expireAt) out[e.roleCode] = String(e.expireAt).slice(0, 19)
    }
    return out
  }
  const manualRoleList = computed(() => {
    const f = userForm.value
    return (f.roles || []).filter(c => c && (!f.roleSources || f.roleSources[c] !== 'idp'))
  })
  const expirySummary = computed(() => {
    const f = userForm.value
    const hits = manualRoleList.value.filter(c => f.roleExpires && f.roleExpires[c])
    if (!hits.length) return '全部永久有效'
    return `${hits.length} 个角色是临期的：` + hits.map(c => `${c} 至 ${String(f.roleExpires[c]).replace('T', ' ').slice(0, 16)}`).join('、')
  })
  function setExpiry(code, v) {
    const f = userForm.value
    const next = { ...(f.roleExpires || {}) }
    if (v) next[code] = v
    else delete next[code]
    f.roleExpires = next
  }

  function openUserCreate() { userForm.value = blankUser(); uidError.value = ''; expiryOpen.value = false; userModal.value = true }
  function openUserEdit(r) {
    userForm.value = {
      isEdit: true,
      uid: r.uid,
      username: r.username || '',
      departmentId: r.departmentId || undefined,
      roles: (r.roles && r.roles.length ? r.roles : ['user']).slice(),
      status: r.status === 0 ? 0 : 1,
      tenantId: r.tenantId || 'default',
      origTenant: r.tenantId || 'default',
      roleSources: r.roleSources || {},
      roleExpires: expiryOf(r.uid)
    }
    expiryOpen.value = Object.keys(userForm.value.roleExpires).length > 0
    uidError.value = ''
    userModal.value = true
  }
  /** 抽屉里点「调整到期」：直接打开编辑弹窗并展开到期区 */
  function adjustExpiry(record) {
    openUserEdit(record)
    expiryOpen.value = true
  }

  async function saveUser() {
    uidError.value = ''
    pwdError.value = ''
    saving.value = true
    try {
      const bad = await saveMemberUser({
        userForm, manualRoleList, expiryKnown, enterprise, isSuper, loadTenants,
        afterSaved: async () => {
          userModal.value = false
          await reloadUsers()
          loadOverview()
          loadExpiring()
        }
      })
      if (bad) {
        uidError.value = bad.uidError
        pwdError.value = bad.pwdError
      }
    } catch (e) { message.error(e.message || '保存失败') }
    finally { saving.value = false }
  }

  async function delUser(record) {
    try {
      const r = await deleteUser(record.uid)
      if (r.success) { message.success('已删除'); await reloadUsers(); loadOverview() }
      else message.error(r.msg || '删除失败')
    } catch (e) { message.error(e.message || '删除失败') }
  }

  async function toggleStatus(record) {
    try {
      const roleCodes = (record.roles && record.roles.length) ? record.roles : ['user']
      const r = await updateUser(record.uid, {
        username: record.username || '',
        departmentId: record.departmentId || '',
        roles: roleCodes,
        status: record.status === 0 ? 1 : 0
      })
      if (!r.success) { message.error(r.msg || '操作失败'); return }
      message.success(record.status === 0 ? '已启用' : '已禁用')
      await reloadUsers()
      loadOverview()
    } catch (e) { message.error(e.message || '操作失败') }
  }

  /** 逐源解绑身份：只清除该账号在指定认证源的绑定，其他认证源不动 */
  async function unbind(uid, providerId) {
    try {
      const r = await unbindIdentity(uid, providerId)
      if (r.success) { message.success('已解绑'); await reloadUsers() }
      else message.error(r.msg || '解绑失败')
    } catch (e) { message.error(e.message || '解绑失败') }
  }

  /* ==================== 重置密码 ==================== */
  const pwdModal = ref(false)
  const pwdForm = ref(/** @type {any} */ ({ uid: '', password: '', confirm: '' }))
  function openResetPwd(r) { pwdForm.value = { uid: r.uid, password: '', confirm: '' }; pwdError.value = ''; pwdModal.value = true }
  async function savePwd() {
    const f = pwdForm.value
    pwdError.value = ''
    if (!f.password || f.password.length < 6) { pwdError.value = '密码至少 6 位'; return }
    if (f.password !== f.confirm) { pwdError.value = '两次输入的密码不一致'; return }
    saving.value = true
    try {
      const r = await resetUserPassword(f.uid, f.password)
      if (r.success) { message.success('密码已重置'); pwdModal.value = false }
      else message.error(r.msg || '重置失败')
    } catch (e) { message.error(e.message || '重置失败') }
    finally { saving.value = false }
  }

  /* ==================== 360 抽屉 / 批量 ==================== */
  const drawerOpen = ref(false)
  const currentMember = ref({})
  const open360 = record => { currentMember.value = record; drawerOpen.value = true }

  const batchOpen = ref(false)
  const batchAction = ref('setDepartment')
  const openBatch = action => { batchAction.value = action; batchOpen.value = true }

  const { roleOptions, roleTip } = useRoleOptions(roles, userForm)

  return {
    saving,
    expiringAll, expiryKnown, expiringFailed, expiringSoon, loadExpiring,
    userModal, userForm, uidError, pwdError, expiryOpen,
    manualRoleList, expirySummary, setExpiry,
    openUserCreate, openUserEdit, adjustExpiry, saveUser, delUser, toggleStatus, unbind,
    pwdModal, pwdForm, openResetPwd, savePwd,
    drawerOpen, currentMember, open360,
    batchOpen, batchAction, openBatch,
    roleOptions, roleTip
  }
}
