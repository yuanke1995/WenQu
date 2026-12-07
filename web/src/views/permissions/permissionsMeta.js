// @ts-check
// 权限管理页的元数据与纯函数（从 PermissionsPage.vue 抽出）：图标白名单、渲染位置文案、
// 菜单树构造、菜单筛选档位。
//
// 抽出理由：图标白名单必须与后端 RbacSeedRunner 的种子三处同步（见 rbac-icon-map-sync 备忘），
// 放在页面里容易被当成随手可改的装饰；单独成文件才看得出它是契约。

import {
  MessageOutlined, RobotOutlined, DatabaseOutlined, TeamOutlined, BarChartOutlined,
  ExperimentOutlined, SafetyOutlined, SettingOutlined, AppstoreOutlined,
  FolderOutlined, UserOutlined, FileOutlined, FileTextOutlined
} from '@ant-design/icons-vue'

/** 图标白名单：值必须是 @ant-design/icons-vue 的真实导出（AppLayout 侧栏有另一份，须同步） */
export const ICONS = {
  MessageOutlined, RobotOutlined, DatabaseOutlined, TeamOutlined, BarChartOutlined,
  ExperimentOutlined, SafetyOutlined, SettingOutlined, AppstoreOutlined,
  FolderOutlined, UserOutlined, FileOutlined, FileTextOutlined
}
const ICON_LABELS = {
  MessageOutlined: '消息', RobotOutlined: '机器人', DatabaseOutlined: '数据库', TeamOutlined: '团队',
  BarChartOutlined: '图表', ExperimentOutlined: '实验', SafetyOutlined: '安全', SettingOutlined: '设置',
  AppstoreOutlined: '应用', FolderOutlined: '文件夹', UserOutlined: '用户', FileOutlined: '文件', FileTextOutlined: '文档'
}

export const iconOf = name => ICONS[name] || FileOutlined
export const iconOptions = Object.keys(ICONS).map(k => ({ label: ICON_LABELS[k] || k, value: k }))

export function filterIcon(input, option) {
  const q = String(input || '').trim().toLowerCase()
  if (!q) return true
  return String(option.label).toLowerCase().includes(q) || String(option.value).toLowerCase().includes(q)
}

export function renderLabel(renderAs) {
  return { sidebar: '侧栏', tab: '页内 Tab', group: '分组', hidden: '仅权限' }[renderAs || 'sidebar'] || '侧栏'
}

/** 平铺 → 树（按 parentId；孤儿当顶级） */
export function buildTree(list) {
  const byId = new Map(list.map(m => [m.id, { ...m, children: undefined }]))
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

export const MENU_FILTERS = [
  { key: 'all', label: '全部' },
  { key: 'sidebar', label: '侧栏' },
  { key: 'tab', label: '页内 Tab' },
  { key: 'group', label: '分组' },
  { key: 'hidden', label: '仅权限' }
]
