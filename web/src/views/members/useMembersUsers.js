// @ts-check
// 成员管理页「用户列表」域（从 MembersPage.vue 抽出）：筛选 + 服务端分页 + 导出 + 批量选择。
//
// 抽出理由：约 200 行，只关心「这一页显示哪些人」；与部门树、邀请、用户编辑弹窗无关。
// 概览卡点的预设筛选（数字即筛选）也归这里——它本质就是「设一组筛选再查」。

import { ref, reactive, computed } from 'vue'
import { message } from 'ant-design-vue'
import { pageUsers, exportUsersCsv } from '../../api'

export const statusOptions = [
  { label: '启用中', value: 1 },
  { label: '已禁用', value: 0 }
]
export const roleSourceOptions = [
  { label: '手动授予', value: 'manual' },
  { label: '组映射授予', value: 'idp' }
]

/**
 * @param {object} deps
 * @param {any} deps.tab 当前页签 computed
 * @param {any} deps.expiringSoon 7 天内到期的临时授权 computed
 * @param {any} deps.providers 认证源清单 ref
 * @param {any} deps.departments 部门清单 ref
 */
export function useMembersUsers({ tab, expiringSoon, providers, departments }) {
  const loading = ref(false)
  const users = ref([])
  const usersTotal = ref(0)
  const page = ref(1)
  const pageSize = ref(20)
  const selectedUids = ref([])

  /** 每个页签各记自己的筛选（此前共用一个 keyword，切页签即被清空） */
  const filters = reactive({
    users: { kw: '', status: undefined, authSource: undefined, departmentId: undefined, roleSource: undefined },
    departments: { kw: '' },
    invites: {}
  })

  /** 未分配/今日登录是服务端已有的口径，但 /user/page 的入参里没有对应字段时的页内兜底 */
  const unassignedOnly = ref(false)
  const loggedInTodayOnly = ref(false)

  const activeFilterCount = computed(() => {
    const f = filters.users
    const n = [f.kw, f.status, f.authSource, f.departmentId, f.roleSource].filter(v => v !== undefined && v !== '').length
    return n + (unassignedOnly.value ? 1 : 0) + (loggedInTodayOnly.value ? 1 : 0)
  })

  const authSourceOptions = computed(() => {
    const list = [{ label: '本地账号', value: 'local' }]
    for (const p of providers.value) list.push({ label: p.name, value: p.id })
    return list
  })
  const deptFilterOptions = computed(() => departments.value.map(d => ({ label: d.name, value: d.id })))

  const clearFilters = () => {
    const f = filters.users
    f.kw = ''
    f.status = undefined
    f.authSource = undefined
    f.departmentId = undefined
    f.roleSource = undefined
    unassignedOnly.value = false
    loggedInTodayOnly.value = false
    page.value = 1
    reloadUsers()
  }

  /** 概览卡点的预设筛选：数字即筛选 */
  function preset(kind) {
    tab.value = 'users'
    const f = filters.users
    // 先把上一次的预设清掉（预设之间互斥）
    unassignedOnly.value = false
    loggedInTodayOnly.value = false
    if (kind === 'expiring') {
      // 临期授权：定位到对应的人（用 uid 关键字筛）
      const uid = expiringSoon.value[0] && expiringSoon.value[0].uid
      f.kw = uid || ''
    } else if (kind === 'invites') {
      tab.value = 'invites'
      return
    } else if (kind === 'unassigned') {
      f.departmentId = undefined
      f.kw = ''
      f.status = undefined
      f.authSource = undefined
      f.roleSource = undefined
      // 「未分配」由服务端按 department_id 过滤（口径与服务端一致，不在当页里筛）
      unassignedOnly.value = true
    } else if (kind === 'today') {
      f.kw = ''
      f.status = undefined
      f.authSource = undefined
      f.roleSource = undefined
      f.departmentId = undefined
      loggedInTodayOnly.value = true
    } else if (kind === 'active') {
      f.kw = ''
      f.authSource = undefined
      f.roleSource = undefined
      f.departmentId = undefined
      f.status = 1
    } else {
      f.kw = ''
      f.status = undefined
      f.authSource = undefined
      f.roleSource = undefined
      f.departmentId = undefined
    }
    page.value = 1
    reloadUsers()
  }

  /** 列表与导出共用的查询参数（口径必须完全一致，否则「导出」与「看到的」不是一批人） */
  function queryOf() {
    const f = filters.users
    return {
      kw: f.kw || '',
      departmentId: f.departmentId || '',
      status: f.status,
      authSource: f.authSource || '',
      roleSource: f.roleSource || '',
      unassigned: unassignedOnly.value,
      loggedInToday: loggedInTodayOnly.value
    }
  }

  async function reloadUsers() {
    loading.value = true
    try {
      const r = await pageUsers({ ...queryOf(), page: page.value, size: pageSize.value })
      const data = (r && r.data) || {}
      users.value = data.items || []
      usersTotal.value = data.total || 0
    } catch (e) {
      message.error(e.message || '成员名单加载失败')
      users.value = []
      usersTotal.value = 0
    } finally {
      loading.value = false
    }
  }

  const onPageChange = (p, s) => {
    page.value = p
    if (s && s !== pageSize.value) pageSize.value = s
    reloadUsers()
  }
  const onSelect = keys => { selectedUids.value = keys }
  const selectedMembers = computed(() => users.value.filter(u => selectedUids.value.includes(u.uid)))

  async function exportCsv() {
    try {
      await exportUsersCsv(queryOf())
      message.success('已导出')
    } catch (e) {
      message.error(e.message || '导出失败')
    }
  }

  /** 「按部门查看成员」：从部门页签跳回用户页签并带上该部门的筛选 */
  function gotoUsersByDept(id) {
    tab.value = 'users'
    const f = filters.users
    f.departmentId = id || undefined
    f.kw = ''
    f.status = undefined
    f.authSource = undefined
    f.roleSource = undefined
    unassignedOnly.value = !id
    loggedInTodayOnly.value = false
    page.value = 1
    reloadUsers()
  }

  return {
    loading, users, usersTotal, page, pageSize, selectedUids, filters,
    unassignedOnly, loggedInTodayOnly, activeFilterCount,
    authSourceOptions, deptFilterOptions,
    clearFilters, preset, reloadUsers, onPageChange, onSelect, selectedMembers, exportCsv, gotoUsersByDept
  }
}
