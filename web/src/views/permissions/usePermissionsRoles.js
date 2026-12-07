// @ts-check
// 权限管理页「角色」域（从 PermissionsPage.vue 抽出）：角色清单、新建/编辑/复制/删除、
// 数据范围（scope）的读回写。
//
// 抽出理由：约 160 行，只关心「角色本身怎么增删改」；与菜单树、接口治理无关。

import { ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  listRoles, createRole, updateRole, deleteRole,
  getRolePermissions, saveRolePermissionPoints, getRoleDataScope, saveRoleDataScope,
  listDepartments
} from '../../api'

function blankRole() {
  return { isEdit: false, code: '', name: '', description: '', status: 1, builtin: 0, scopeType: 'own', scopeDepartmentId: null }
}

/**
 * @param {object} deps
 * @param {any} deps.roles 角色清单 ref
 * @param {any} deps.route
 * @param {any} deps.router
 * @param {any} deps.loadOverview 概览重载
 */
export function usePermissionsRoles({ roles, route, router, loadOverview }) {
  const rolesLoading = ref(false)
  const saving = ref(false)
  let rolesLoaded = false

  async function loadRoles(force = false) {
    if (rolesLoaded && !force) return
    rolesLoading.value = true
    try {
      const r = await listRoles()
      roles.value = (r && r.data) || []
      rolesLoaded = true
    } catch (e) { message.error(e.message || '角色加载失败') } finally { rolesLoading.value = false }
  }
  async function refreshRoles() {
    await Promise.all([loadRoles(true), loadOverview()])
  }

  /* ==================== 弹窗 ==================== */
  const roleModal = ref(false)
  const roleForm = ref(blankRole())
  const roleAdmin = ref(false)
  const scopeDeptOptions = ref([])
  let scopeDeptLoaded = false

  async function ensureScopeDepts() {
    if (scopeDeptLoaded) return
    try {
      const r = await listDepartments()
      scopeDeptOptions.value = ((r && r.data) || []).map(d => ({ label: d.name, value: d.id }))
      scopeDeptLoaded = true
    } catch (e) { /* 部门选项失败不阻塞弹窗 */ }
  }
  function openRoleCreate() { roleForm.value = blankRole(); roleAdmin.value = false; roleModal.value = true; ensureScopeDepts() }
  async function openRoleEdit(r) {
    roleForm.value = {
      isEdit: true, code: r.code, name: r.name || '', description: r.description || '',
      status: r.status === 0 ? 0 : 1, builtin: r.builtin || 0, scopeType: 'own', scopeDepartmentId: null
    }
    roleAdmin.value = r.adminFlag === 1
    roleModal.value = true
    ensureScopeDepts()
    try {
      const d = await getRoleDataScope(r.code)
      roleForm.value.scopeType = (d && d.data && d.data.scopeType) || 'own'
      roleForm.value.scopeDepartmentId = (d && d.data && d.data.departmentId) || null
    } catch (e) { /* 回显失败按默认 own，保存前不写回 */ }
  }

  async function saveRole() {
    const f = roleForm.value
    if (!f.isEdit && !/^[a-z][a-z0-9_-]{0,19}$/.test(String(f.code || '').trim())) {
      message.warning('角色编码：小写字母开头，仅小写字母/数字/_/-，≤20 字符'); return
    }
    if (!String(f.name || '').trim()) { message.warning('请填写角色名称'); return }
    saving.value = true
    try {
      const body = { name: f.name, description: f.description, adminFlag: roleAdmin.value ? 1 : 0, status: f.status }
      const r = f.isEdit ? await updateRole(f.code, body) : await createRole({ ...body, code: String(f.code).trim() })
      if (r && r.success === false) throw new Error(r.msg || '保存失败')
      try {
        await saveRoleDataScope(String(f.code).trim() || f.code, f.scopeType || 'own', f.scopeDepartmentId || null)
      } catch (e) { message.warning('角色已保存，数据范围未保存') }
      message.success('已保存')
      roleModal.value = false
      await refreshRoles()
    } catch (e) { message.error(e.message || '保存失败') } finally { saving.value = false }
  }

  /** 复制角色：先建副本，再把它原来的菜单/授权点整份拷过去 */
  async function cloneRole(role) {
    if (!role) return
    const baseCode = `${role.code}-copy`
    let code = baseCode
    let i = 2
    while (roles.value.some(r => r.code === code)) { code = `${baseCode}${i++}` }
    saving.value = true
    try {
      const r = await createRole({
        code, name: `${role.name} 副本`, description: role.description || '',
        adminFlag: role.adminFlag === 1 ? 1 : 0, status: 1
      })
      if (r && r.success === false) throw new Error(r.msg || '创建失败')
      try {
        const src = await getRolePermissions(role.code)
        const d = (src && src.data) || {}
        await saveRolePermissionPoints(code, d.menuIds || [], d.permissions || [], d.denies || [])
      } catch (e) { message.warning('角色已创建，但权限未复制，请在权限配置里手动设置') }
      message.success(`已创建 ${code}`)
      await refreshRoles()
    } catch (e) { message.error(e.message || '复制失败') } finally { saving.value = false }
  }

  function askDeleteRole(role) {
    if (!role || role.builtin === 1) { message.warning('内置角色不可删除'); return }
    Modal.confirm({
      title: `删除角色「${role.name}」？`,
      content: '删除后该角色的菜单与授权点绑定一并清除，成员将失去该角色。',
      okText: '删除', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        try {
          const r = await deleteRole(role.code)
          if (r && r.success === false) throw new Error(r.msg || '删除失败')
          message.success('已删除')
          await refreshRoles()
        } catch (e) { message.error(e.message || '删除失败') }
      }
    })
  }

  function onRoleSelect(code) {
    const query = { ...route.query }
    if (code) query.code = code
    else delete query.code
    router.replace({ path: '/permissions', query }).catch(() => {})
  }
  function goMembers() { router.push('/members') }

  /* ==================== 有效权限 ==================== */
  const effectiveOpen = ref(false)
  const effectiveUid = ref('')
  function openEffective(uid) {
    effectiveUid.value = uid || ''
    effectiveOpen.value = true
  }

  return {
    rolesLoading, loadRoles, refreshRoles,
    roleModal, roleForm, roleAdmin, scopeDeptOptions, openRoleCreate, openRoleEdit, saveRole, cloneRole, askDeleteRole,
    onRoleSelect, goMembers,
    effectiveOpen, effectiveUid, openEffective
  }
}
