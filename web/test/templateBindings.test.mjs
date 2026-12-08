import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { createRequire } from 'node:module'

// 「模板变量在 setup 里没绑定」守卫。
//
// 2026-12 规模债拆分后连爆三次：DashboardPage 的 fmtInt、ProfilePage 的 shareUrlOf/restartShare、
// AppLayout 的 openLocalDevice……共同点是 `<script setup>` 里模板引用了不存在的名字，
// 编译后落到 `_ctx.X`（undefined）。lint / vite build / 零件单测都不报，只有运行时才炸：
// 要么整块静默不渲染，要么控制台一条 `_ctx.X is not a function`。
//
// 判据：用 @vue/compiler-sfc 以内联模板编译每个 `<script setup>` SFC，扫描产物里的 `_ctx.X`。
// script setup 下模板里的 props 会编译成 `__props.X`、本地声明直接用名字，所以残留 `_ctx.X`
// 只能是「没绑定」。拆分留下的存量已于 2026-12-08 一次性清空（20 个文件 / 49 个名字），
// 白名单从零开始：新出现的未绑定一律当场修，不设例外。

const SRC = join(import.meta.dirname, '..', 'src')
const require = createRequire(new URL('../package.json', import.meta.url))
const { parse, compileScript } = require('@vue/compiler-sfc')

// 模板里出现的全局对象不算未绑定
const JS_GLOBALS = new Set([
  'Number', 'String', 'Boolean', 'Array', 'Object', 'Math', 'JSON', 'Date', 'RegExp', 'Map', 'Set',
  'Promise', 'Symbol', 'Intl', 'parseInt', 'parseFloat', 'isNaN', 'isFinite',
  'encodeURIComponent', 'decodeURIComponent', 'encodeURI', 'decodeURI', 'undefined', 'NaN', 'Infinity'
])

// 存量白名单：2026-12-08 全量清完后为空。新增问题必须当场修，不要往这里加条目。
const KNOWN_UNBOUND = {}

const walk = (dir, out = []) => {
  for (const name of readdirSync(dir)) {
    const full = join(dir, name)
    if (statSync(full).isDirectory()) walk(full, out)
    else if (full.endsWith('.vue')) out.push(full)
  }
  return out
}

/** 返回 { 相对路径: [未绑定的模板变量...] }，只统计 script setup 组件 */
const unbound = () => {
  const bad = {}
  for (const file of walk(SRC)) {
    const src = readFileSync(file, 'utf8')
    if (!/<script setup/.test(src)) continue
    const { descriptor } = parse(src, { filename: file })
    const out = compileScript(descriptor, { id: 'binding-check', inlineTemplate: true })
    const names = [...new Set([...out.content.matchAll(/_ctx\.([A-Za-z_$][\w$]*)/g)].map(m => m[1]))]
      .filter(n => !JS_GLOBALS.has(n) && !n.startsWith('$'))
      .sort()
    if (names.length) bad[file.slice(SRC.length + 1)] = names
  }
  return bad
}

test('模板变量必须在 setup 里绑定（否则运行时 _ctx.X 为 undefined）', () => {
  const actual = unbound()
  const unexpected = Object.keys(actual).filter(rel => !KNOWN_UNBOUND[rel])
  assert.deepEqual(
    unexpected.map(rel => `${rel}：${actual[rel].join(', ')}`),
    [],
    '以下组件模板引用了未绑定的变量（新增问题必须当场修，不要加白名单）'
  )
})

test('已知未绑定清单只许变少：修好的条目必须删掉', () => {
  const actual = unbound()
  const stale = Object.entries(KNOWN_UNBOUND)
    .filter(([rel, names]) => {
      const now = actual[rel] || []
      return names.some(n => !now.includes(n))
    })
    .map(([rel]) => rel)
  assert.deepEqual(stale, [], `以下文件的部分变量已修好，请从 KNOWN_UNBOUND 删除：\n${stale.join('\n')}`)
})

// ---- 同类另一半：模板引用了组件名，但同文件没 import / 没注册 ----
// 与上面同源（拆分搬家时图标 import 没跟着走），运行时打
// `[Vue warn]: Failed to resolve component: xxx`，渲染成空占位。两种写法都查：
// kebab（<download-outlined/>）与 Pascal（<EyeOutlined/>）。antd（a-* / A*）与 router
// 的组件是全局注册的放行；defineAsyncComponent / 渲染函数这类本地 const 也算已绑定。
const kebabToPascal = s => s.split('-').map(p => p.charAt(0).toUpperCase() + p.slice(1)).join('')
const GLOBAL_PREFIX = /^(a|router)-/
const BUILTIN_TAGS = new Set(['keep-alive', 'transition', 'transition-group', 'component', 'slot', 'template', 'teleport', 'suspense'])
const BUILTIN_PASCAL = new Set(['Transition', 'TransitionGroup', 'KeepAlive', 'Component', 'Slot', 'Template', 'Teleport', 'Suspense', 'Fragment'])

const unresolvedTags = () => {
  const bad = {}
  for (const file of walk(SRC)) {
    const src = readFileSync(file, 'utf8')
    const tmpl = (src.match(/<template>([\s\S]*?)<\/template>\s*(?:<script|$)/) || [])[1] || ''
    if (!tmpl) continue
    const local = new Set()
    for (const m of src.matchAll(/import\s*\{([^}]*)\}\s*from\s*['"][^'"]+['"]/g)) {
      for (const part of m[1].split(',')) {
        const name = part.trim().split(/\s+as\s+/).pop().trim()
        if (name) local.add(name)
      }
    }
    for (const m of src.matchAll(/import\s+([A-Za-z_$][\w$]*)\s*(?:,|from)\s*['"][^'"]+['"]/g)) local.add(m[1])
    for (const m of src.matchAll(/const\s+([A-Z][\w$]*)\s*=/g)) local.add(m[1])
    for (const m of src.matchAll(/components\s*:\s*\{([\s\S]*?)\}/g)) {
      for (const part of m[1].split(',')) {
        const name = part.trim().split(':')[0].trim()
        if (name) local.add(name)
      }
    }
    const kebab = [...tmpl.matchAll(/<([a-z][a-z0-9]*(?:-[a-z0-9]+)+)(?=[\s/>])/g)].map(m => m[1])
    const pascal = [...tmpl.matchAll(/<(?:[A-Z][A-Za-z0-9]*)(?=[\s/>])/g)].map(m => m[0].slice(1))
    const missing = [...new Set([...kebab, ...pascal])]
      .filter(t => {
        if (/^[a-z]/.test(t)) return !BUILTIN_TAGS.has(t) && !GLOBAL_PREFIX.test(t) && !local.has(kebabToPascal(t))
        return !BUILTIN_PASCAL.has(t) && !/^A[A-Z]/.test(t) && !local.has(t)
      })
      .sort()
    if (missing.length) bad[file.slice(SRC.length + 1)] = missing
  }
  return bad
}

test('模板里的组件标签必须能解析（否则运行时 Failed to resolve component）', () => {
  const actual = unresolvedTags()
  assert.deepEqual(
    Object.entries(actual).map(([rel, tags]) => `${rel}：${tags.join(', ')}`),
    [],
    '以下组件模板用了未导入的组件（多为拆分时 import 没跟着走），请当场补 import'
  )
})
