// @ts-check
// 成员管理页「部门」域（从 MembersPage.vue 抽出）：左树右详情、部门成员清单、部门增删改。
//
// 抽出理由：约 180 行，只关心「组织架构怎么长、某个部门下有哪些人」；
// 与用户列表筛选、邀请链接、用户编辑弹窗无关。

import { ref, computed, watch } from 'vue'
import { message } from 'ant-design-vue'
import { pageUsers, createDepartment, updateDepartment, deleteDepartment } from '../../api'
import { buildDeptTree, flattenDeptTree } from './membersFormat'

/**
 * @param {object} deps
 * @param {any} deps.departments 部门清单 ref
 * @param {any} deps.roles 角色清单 ref
 * @param {any} deps.overview 概览 ref（部门人数口径来自这里）
 * @param {any} deps.filters 筛选 reactive（跳用户页签时写入）
 * @param {any} deps.gotoUsersByDept 跳用户页签并按部门筛选
 * @param {any} deps.loadOverview 概览重载
 * @param {any} deps.loadDepartments 部门清单重载
 */
export function useMembersDepts({ departments, roles, overview, gotoUsersByDept, loadOverview, loadDepartments }) {
  const deptKeyword = ref('')
  /** 选中部门：null=没选，''=未分配，其余=部门 id */
  const selectedDeptId = ref(null)
  const selectedDept = computed(() => departments.value.find(d => d.id === selectedDeptId.value))

  /** 平铺 → 树（带层级深度），搜索时按名字过滤平铺结果 */
  const deptTreeRows = computed(() => {
    const k = deptKeyword.value.trim().toLowerCase()
    const flat = flattenDeptTree(buildDeptTree(departments.value))
    if (k) return flat.filter(n => (n.name || '').toLowerCase().includes(k))
    return flat
  })

  const selectDept = id => { selectedDeptId.value = id }
  const deptCount = id => {
    const counts = overview.value.departmentCounts || {}
    return counts[id || '__unassigned__'] || 0
  }
  const deptDesc = id => {
    if (!id) return '没有归属到任何部门的成员'
    const d = departments.value.find(x => x.id === id)
    const parent = d && d.parentId ? departments.value.find(x => x.id === d.parentId) : null
    const kids = departments.value.filter(x => x.parentId === id).length
    const bits = []
    if (parent) bits.push('上级：' + parent.name)
    bits.push('子部门 ' + kids + ' 个')
    if (d && d.description) bits.push(d.description)
    return bits.join(' · ')
  }
  const childCount = id => departments.value.filter(x => x.parentId === id).length

  /** 部门成员清单：与用户页签同一口径（服务端按部门过滤） */
  const deptMembers = ref([])
  const loadDeptMembers = async () => {
    const id = selectedDeptId.value
    if (id === null) { deptMembers.value = []; return }
    try {
      const r = await pageUsers({ departmentId: id || '', page: 1, size: 100 })
      deptMembers.value = (r && r.data && r.data.items) || []
    } catch (e) {
      deptMembers.value = []
    }
  }
  const roleIsAdmin = code => {
    const r = roles.value.find(x => x.code === code)
    return !!(r && r.adminFlag === 1)
  }
  const deptRoleCounts = () => {
    let admin = 0
    for (const m of deptMembers.value) {
      if ((m.roles || []).some(rc => ['admin', 'superadmin'].includes(rc) || roleIsAdmin(rc))) admin++
    }
    return { admin }
  }
  const deptNeverLogged = () => deptMembers.value.filter(m => !m.lastLoginTime).length
  watch(() => selectedDeptId.value, loadDeptMembers)

  /* ==================== 部门写操作 ==================== */
  const deptModal = ref(false)
  const saving = ref(false)
  const deptForm = ref(blankDept())
  function blankDept() { return { id: '', parentId: undefined, name: '', description: '' } }
  function openDeptCreate() { deptForm.value = blankDept(); deptModal.value = true }
  function openDeptEdit(r) {
    if (!r) return
    deptForm.value = { id: r.id, parentId: r.parentId || undefined, name: r.name || '', description: r.description || '' }
    deptModal.value = true
  }
  /** 父部门候选：排除自身及其后代（防环） */
  const deptParentTreeData = computed(() => {
    const tree = buildDeptTree(departments.value)
    if (!deptForm.value.id) return tree
    const strip = list => (list || [])
      .filter(n => n.id !== deptForm.value.id)
      .map(n => ({ ...n, children: strip(n.children) }))
    return strip(tree)
  })
  async function saveDept() {
    const f = deptForm.value
    if (!String(f.name || '').trim()) { message.warning('请填写部门名称'); return }
    saving.value = true
    try {
      const body = { name: f.name, description: f.description, parentId: f.parentId || '' }
      const r = f.id ? await updateDepartment(f.id, body) : await createDepartment(body)
      if (r.success) { message.success('已保存'); deptModal.value = false; await loadDepartments(); loadOverview() }
      else message.error(r.msg || '保存失败')
    } catch (e) { message.error(e.message || '保存失败') }
    finally { saving.value = false }
  }
  async function delDept(id) {
    try {
      const r = await deleteDepartment(id)
      if (r.success) { message.success('已删除'); await loadDepartments(); loadOverview() }
      else message.error(r.msg || '删除失败')
    } catch (e) { message.error(e.message || '删除失败') }
  }

  return {
    deptKeyword, selectedDeptId, selectedDept, deptTreeRows, selectDept,
    deptCount, deptDesc, childCount, deptMembers, deptRoleCounts, deptNeverLogged,
    gotoUsersByDept,
    deptModal, saving, deptForm, openDeptCreate, openDeptEdit, deptParentTreeData, saveDept, delDept
  }
}
