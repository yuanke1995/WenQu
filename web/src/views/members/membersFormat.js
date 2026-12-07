// @ts-check
// 成员管理页的展示口径（从 MembersPage.vue 抽出）：角色/部门/认证源的名字映射、
// 状态药丸、时间格式、邀请状态、部门树构造。
//
// 抽出理由：这些函数全页四处复用（用户表、部门表、邀请表、弹窗），
// 且依赖同一份 roles/departments/providers 清单——做成一个工厂，绑一次数据、处处同源。

/**
 * @param {object} deps
 * @param {any} deps.roles 角色清单 ref
 * @param {any} deps.departments 部门清单 ref
 * @param {any} deps.providers 认证源清单 ref
 */
export function createMembersFormat({ roles, departments, providers }) {
  /** 未取到数字时显示破折号，而不是 0（「还没加载」与「真是 0」必须能分开） */
  const numOrDash = v => (v === undefined || v === null ? '—' : v)

  const roleName = code => (roles.value.find(r => r.code === code) || {}).name
  const roleLabel = code => roleName(code) || ({ superadmin: '超级管理员', admin: '管理员', user: '成员' }[code] || code)
  const deptName = id => {
    if (!id) return '未分配'
    const d = departments.value.find(x => x.id === id)
    return d ? d.name : '—'
  }
  const providerName = id => {
    const p = providers.value.find(x => x.id === id)
    return (p && p.name) || id
  }
  const roleCodes = record => (record.roles && record.roles.length) ? record.roles : ['user']
  const hasIdpRole = record => Object.values(record.roleSources || {}).some(v => v === 'idp')
  /** 锁定中与已禁用是两种状态：前者是登录失败风控，后者是人为停用 */
  const isLocked = record => !!record.lockedUntil && new Date(String(record.lockedUntil).replace(' ', 'T')) > new Date()
  const statusText = record => (record.status === 0 ? '已禁用' : isLocked(record) ? '锁定中' : '启用')
  const statusPill = record => (record.status === 0 ? 'muted' : isLocked(record) ? 'warn' : 'ok')
  const fmt = s => (s ? String(s).replace('T', ' ').slice(0, 16) : '')

  const inviteRoleText = raw => {
    const codes = String(raw || '').split(',').filter(Boolean)
    if (!codes.length) return '成员'
    return codes.map(c => roleLabel(c)).join('、')
  }
  const inviteStatusText = s => ({ active: '有效', revoked: '已撤销', exhausted: '已用尽', expired: '已过期' }[s] || s || '有效')
  const inviteStatusPill = s => ({ active: 'ok', revoked: 'err', exhausted: 'muted', expired: 'muted' }[s] || 'muted')

  return {
    numOrDash, roleName, roleLabel, deptName, providerName, roleCodes, hasIdpRole,
    statusText, statusPill, fmt, inviteRoleText, inviteStatusText, inviteStatusPill
  }
}

/** 平铺 → 树（按 parentId；孤儿当顶级），带层级深度。deptTreeRows 与父部门候选共用 */
export function buildDeptTree(list) {
  const byId = new Map(list.map(d => [d.id, { ...d, children: undefined }]))
  const roots = []
  for (const node of byId.values()) {
    const parent = node.parentId ? byId.get(node.parentId) : null
    if (parent && parent.id !== node.id) {
      parent.children = parent.children || []
      parent.children.push(node)
    } else roots.push(node)
  }
  return roots
}

/** 树 → 平铺行（带 depth，供左侧缩进渲染） */
export function flattenDeptTree(tree) {
  const flat = []
  const walk = (list, depth) => {
    for (const n of list) {
      flat.push({ id: n.id, name: n.name, depth })
      if (n.children && n.children.length) walk(n.children, depth + 1)
    }
  }
  walk(tree, 0)
  return flat
}
