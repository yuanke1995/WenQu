// @ts-check
// 知识块编辑弹窗的 Markdown 工具栏（从 DocumentsPage.vue 抽出）：包裹语法 / 行前缀 / 表格模板 / 快捷键。
//
// 抽出理由：这一族只操作「一个 textarea + 一份表单内容」，与页面数据无关；
// 摊在 2000 行 SFC 里时，改一次行前缀规则要翻整个文件。
//
// 关键约束：必须拿到底层原生 textarea 才能读写 selectionStart/selectionEnd——
// antd 的 a-textarea 有两层封装，路径兜底见 getTextarea。

import { nextTick } from 'vue'

/**
 * @param {object} deps
 * @param {any} deps.taRef a-textarea 的模板 ref
 * @param {any} deps.form 表单（含 content）
 */
export function useKbMarkdownTools({ taRef, form }) {
  /** 取 a-textarea 内部原生 textarea（antd 封装层级兜底，保证拿得到 selectionStart） */
  const getTextarea = () => {
    const r = taRef.value
    const ta = r?.resizableTextArea?.textArea || r?.textArea
    if (ta) return ta
    const el = r?.$el
    return el ? (el.tagName === 'TEXTAREA' ? el : el.querySelector?.('textarea')) : null
  }

  /** 在光标处插入包裹语法（**xx** / [图片N] / 代码围栏 / 链接）：选中文字进包裹内，无选中插占位文字并选中 */
  const wrap = (before, after = '', placeholder = '') => {
    const ta = getTextarea()
    const v = form.value.content
    const s = ta ? ta.selectionStart : v.length
    const e = ta ? ta.selectionEnd : s
    const sel = v.slice(s, e) || placeholder
    form.value.content = v.slice(0, s) + before + sel + after + v.slice(e)
    nextTick(() => {
      if (!ta) return
      ta.focus()
      ta.setSelectionRange(s + before.length, s + before.length + sel.length)
    })
  }

  /** 行前缀语法（## / - / > / 1.）：作用于光标所在行（多行选区逐行生效），已有前缀再点一次取消 */
  const linePrefix = (prefix, ordered = false) => {
    const ta = getTextarea()
    const v = form.value.content
    const s = ta ? ta.selectionStart : v.length
    const e = ta ? ta.selectionEnd : s
    const ls = v.lastIndexOf('\n', Math.max(s - 1, 0)) + 1
    let le = v.indexOf('\n', e)
    if (le === -1) le = v.length
    const lines = v.slice(ls, le).split('\n')
    const has = l => ordered ? /^\s*\d+\.\s/.test(l) : l.trimStart().startsWith(prefix)
    const strip = l => ordered
      ? l.replace(/^(\s*)\d+\.\s*/, '$1')
      : l.replace(new RegExp('^(\\s*)' + prefix.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '(\\s*)'), '$1')
    const all = lines.every(has)
    const out = lines.map((l, i) => {
      if (all) return strip(l)
      if (ordered) {
        const indent = l.match(/^\s*/)[0]
        const body = l.trimStart().replace(/^\d+\.\s+|^[-*+]\s+|^>\s?/, '')
        return `${indent}${i + 1}. ${body}`
      }
      return has(l) ? l : prefix + l.trimStart().replace(/^\d+\.\s+/, '')
    })
    form.value.content = v.slice(0, ls) + out.join('\n') + v.slice(le)
    nextTick(() => {
      if (!ta) return
      ta.focus()
      ta.setSelectionRange(ls, ls + out.join('\n').length)
    })
  }

  /** 插入三列表格模板（markdown 表格需独立成块：前后补空行；插入后选中"列1"便于直接改表头） */
  const insertTable = () => {
    const ta = getTextarea()
    const v = form.value.content
    const s = ta ? ta.selectionStart : v.length
    const e = ta ? ta.selectionEnd : s
    const head = v.slice(0, s)
    const lead = head === '' || /\n\s*\n$/.test(head) ? '' : /\n$/.test(head) ? '\n' : '\n\n'
    form.value.content = head + lead + '| 列1 | 列2 | 列3 |\n| --- | --- | --- |\n|  |  |  |\n\n' + v.slice(e)
    nextTick(() => {
      if (!ta) return
      ta.focus()
      const p = head.length + lead.length + 2
      ta.setSelectionRange(p, p + 2)
    })
  }

  /** 编辑区快捷键：Ctrl/⌘+B 加粗 */
  const onKeydown = e => {
    if (!(e.ctrlKey || e.metaKey)) return
    if ((e.key || '').toLowerCase() === 'b') { e.preventDefault(); wrap('**', '**', '加粗文字') }
  }

  return { getTextarea, wrap, linePrefix, insertTable, onKeydown }
}
