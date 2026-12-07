// @ts-check
// 工作区页的纯函数与常量（从 ProjectPage.vue 抽出）：体积/时间格式化、目录名与面包屑、
// 代码高亮映射与转义、按工作区记的折叠记忆。
//
// 抽出理由：约 90 行、零响应式状态——「这个 1.2MB 怎么说」「这个扩展名该用什么语言高亮」
// 这类口径，与执行器绑定、文件列表、预览编辑都无关。

import hljs from 'highlight.js/lib/common'
import { artifactExt } from '../../utils/artifactView'

export const fmtSize = n => {
  const v = Number(n) || 0
  if (v >= 1024 * 1024) return (v / 1024 / 1024).toFixed(2) + ' MB'
  if (v >= 1024) return (v / 1024).toFixed(1) + ' KB'
  return v + ' B'
}

export const fmtTime = ms => {
  if (!ms) return '—'
  const d = new Date(Number(ms))
  const p = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

export const fmtAgo = ms => {
  const v = Number(ms)
  if (!v) return '—'
  const d = Date.now() - v
  if (d < 0) return fmtTime(v)
  if (d < 60e3) return '刚刚'
  if (d < 3600e3) return Math.floor(d / 60e3) + ' 分钟前'
  if (d < 86400e3) return Math.floor(d / 3600e3) + ' 小时前'
  if (d < 7 * 86400e3) return Math.floor(d / 86400e3) + ' 天前'
  return fmtTime(v)
}

/** 路径末段当别名；Windows 反斜杠一并认 */
export const baseNameOf = p => {
  const s = String(p || '').replace(/[/\\]+$/, '')
  const i = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'))
  return (i >= 0 ? s.slice(i + 1) : s) || '文件夹'
}

/** 目录路径 → 面包屑（逐段累积） */
export const crumbsOf = dir => {
  const segs = String(dir || '').split('/').filter(Boolean)
  const out = []
  let acc = ''
  for (const s of segs) {
    acc = acc ? acc + '/' + s : s
    out.push({ label: s, path: acc })
  }
  return out
}

/** 代码按扩展名挂 highlight.js 语法；映射不到就按纯文本转义 */
const CODE_LANG = {
  java: 'java', js: 'javascript', mjs: 'javascript', jsx: 'javascript', ts: 'typescript', tsx: 'typescript',
  json: 'json', xml: 'xml', html: 'xml', htm: 'xml', vue: 'xml',
  yaml: 'yaml', yml: 'yaml', css: 'css', scss: 'scss', sql: 'sql', py: 'python', go: 'go', rs: 'rust',
  sh: 'bash', bash: 'bash', zsh: 'bash', toml: 'ini', ini: 'ini', conf: 'ini', properties: 'ini'
}

export const escapeHtml = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')

export const highlightText = (text, lang) => {
  if (lang && hljs.getLanguage(lang)) {
    try { return hljs.highlight(text, { language: lang, ignoreIllegals: true }).value } catch (e) { /* 落空走转义 */ }
  }
  return escapeHtml(text)
}

export const codeLangOf = entry => CODE_LANG[artifactExt(entry)] || ''

/** 按工作区各自记住的折叠态（localStorage） */
export const collapseKeyOf = (id, k) => `app_pj_${id}_${k}`
export const readCollapse = (id, k) => {
  try { return localStorage.getItem(collapseKeyOf(id, k)) === '1' } catch (e) { return false }
}
export const writeCollapse = (id, k, v) => {
  try { localStorage.setItem(collapseKeyOf(id, k), v ? '1' : '0') } catch (e) { /* 忽略 */ }
}
