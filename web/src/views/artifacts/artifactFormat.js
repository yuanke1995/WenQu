// @ts-check
// 产物页的格式化与类型判定（从 ArtifactsPage.vue 抽出）：体积/时间/过期文案、类型分组与图标。
//
// 抽出理由：约 80 行、零响应式状态——「这个文件多大、还有几天清理、属于哪类」，
// 与列表加载、批量操作、缩略图都无关。

import {
  CodeOutlined, FileImageOutlined, FileOutlined, FileTextOutlined, FileZipOutlined,
  GlobalOutlined, TableOutlined
} from '@ant-design/icons-vue'
import { fmtClock } from '../../utils/format'

/** 判据只认服务端下发的 kind（扩展名清单只在后端 PreviewTypes 一处） */
export const KIND_OPTIONS = [
  { key: 'all', label: '全部' },
  { key: 'page', label: '网页' },
  { key: 'doc', label: '文档' },
  { key: 'sheet', label: '表格' },
  { key: 'image', label: '图片' },
  { key: 'code', label: '代码' },
  { key: 'archive', label: '压缩包' },
  { key: 'other', label: '其他' }
]

export const KIND_ICONS = {
  page: GlobalOutlined,
  doc: FileTextOutlined,
  sheet: TableOutlined,
  image: FileImageOutlined,
  code: CodeOutlined,
  archive: FileZipOutlined,
  other: FileOutlined
}

export const kindOfRow = r => (r && r.kind && KIND_ICONS[r.kind]) ? r.kind : 'other'
export const kindIcon = r => KIND_ICONS[kindOfRow(r)] || FileOutlined
export const extOfRow = r => String(r.ext || '').toUpperCase() || 'FILE'

/** 去掉扩展名（重命名草稿的初始值；隐藏文件 .gitignore 不当有扩展名） */
export const baseName = name => {
  const s = String(name || '')
  const i = s.lastIndexOf('.')
  return i > 0 ? s.slice(0, i) : s
}
export const isRenamed = r => !!r.displayName && r.displayName !== baseName(r.originalFilename || r.filename)
export const sourceTitle = r => r.sessionTitle || '会话'

export const fmtSize = n => {
  const v = Number(n) || 0
  if (v >= 1024 * 1024 * 1024) return (v / 1024 / 1024 / 1024).toFixed(2) + ' GB'
  if (v >= 1024 * 1024) return (v / 1024 / 1024).toFixed(2) + ' MB'
  if (v >= 1024) return (v / 1024).toFixed(1) + ' KB'
  return v + ' B'
}
export const fmtTime = s => fmtClock(s)
/** 网格卡片上的短日期：只留 MM-DD */
export const gridTime = s => (s ? String(s).replace('T', ' ').slice(5, 10) : '')

const DAY_MS = 24 * 3600 * 1000
const expireDaysLeft = t => {
  if (!t) return null
  const exp = new Date(String(t).replace(' ', 'T')).getTime()
  if (Number.isNaN(exp)) return null
  return (exp - Date.now()) / DAY_MS
}
export const fmtExpire = t => {
  const d = expireDaysLeft(t)
  if (d === null) return '永久保留'
  if (d <= 0) return '即将清理'
  if (d < 1) return '1 天内清理'
  return `${Math.ceil(d)} 天后清理`
}
export const expireSoon = t => {
  const d = expireDaysLeft(t)
  return d !== null && d <= 3
}
