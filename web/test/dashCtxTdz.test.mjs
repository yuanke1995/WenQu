import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'

// 数据看板页签子组件（dashboard/DashboardOverview|Trace|Pool|Cost.vue）靠父页
// `buildDashCtx({ ...裸标识符... })` 装配（见 src/views/dashboard/dashCtx.js 的四个键清单）。
// 这个对象字面量在 setup 里**立即求值**，所以它引用的每个变量都必须在那一行之前已用
// const/let 声明；否则触发 JS 的 TDZ（Cannot access 'x' before initialization），
// 表现为页面一加载就整页报错（2026-12 拆分就因 fmtTime 定义被挪到 provide 之后而白屏）。
//
// lint / vite build / 零件单测都抓不到这类时序错误，故与 chatCtxTdz.test.mjs 同款静态对账。

const DASHBOARD = 'src/views/DashboardPage.vue'
const CTX = 'src/views/dashboard/dashCtx.js'

const scriptSetup = file => {
  const src = readFileSync(file, 'utf8')
  const m = /<script setup>([\s\S]*?)<\/script>/.exec(src)
  assert.ok(m, `${file} 缺少 <script setup>`)
  return { body: m[1], offset: src.slice(0, m.index).split('\n').length }
}

// 按出现顺序记录「名字 -> 行号」，覆盖单行/多行 import 与单行/多行解构。
const collectDecls = (lines, offset) => {
  const decls = new Map()
  const add = (name, absLine) => { if (!decls.has(name)) decls.set(name, absLine) }
  let i = 0
  while (i < lines.length) {
    const line = lines[i]
    if (/^\s*import\b/.test(line)) {
      let buf = line
      while (!/from\s+['"]/.test(buf) && i + 1 < lines.length) buf += ' ' + lines[++i]
      const spec = buf.replace(/^\s*import\s*/, '').split(' from ')[0]
      for (const n of spec.match(/[A-Za-z_$][\w$]*/g) || []) {
        if (n !== 'as' && n !== 'type') add(n, offset + i)
      }
    } else if (/^\s*(?:const|let|var)\s*\{/.test(line)) {
      let buf = line
      const start = i
      while (!buf.includes('}') && i + 1 < lines.length) buf += '\n' + lines[++i]
      for (const n of (buf.split('}', 1)[0].match(/[A-Za-z_$][\w$]*/g) || [])) {
        if (n !== 'const' && n !== 'let' && n !== 'var') add(n, offset + start)
      }
    } else {
      const m = /^\s*(?:const|let|var)\s+([A-Za-z_$][\w$]*)/.exec(line)
        || /^\s*(?:async\s+)?function\s+([A-Za-z_$][\w$]*)/.exec(line)
      if (m) add(m[1], offset + i)
    }
    i += 1
  }
  return decls
}

const ctxKeys = () => {
  const src = readFileSync(CTX, 'utf8')
  const keys = new Set()
  for (const m of src.matchAll(/export const \w+_KEYS\s*=\s*\[([\s\S]*?)\]/g)) {
    for (const k of m[1].matchAll(/'([A-Za-z_$][\w$]*)'/g)) keys.add(k[1])
  }
  assert.ok(keys.size > 100, `上下文键数异常：${keys.size}`)
  return [...keys]
}

test('DashboardPage 的子组件上下文装配不得早于任何键的声明（TDZ 白屏）', () => {
  const { body, offset } = scriptSetup(DASHBOARD)
  const lines = body.split('\n')
  const callIdx = lines.findIndex(l => l.includes('buildDashCtx({'))
  assert.ok(callIdx >= 0, 'DashboardPage 未调用 buildDashCtx')
  const callLine = offset + callIdx

  const decls = collectDecls(lines, offset)
  const late = []
  const missing = []
  for (const k of ctxKeys()) {
    if (!decls.has(k)) { missing.push(k); continue }
    if (decls.get(k) > callLine) late.push(`${k}(声明于 ${decls.get(k)}，装配于 ${callLine})`)
  }

  assert.deepEqual(missing, [], '这些键在 setup 里找不到声明（拼错或已删）：')
  assert.deepEqual(late, [], '这些键在 buildDashCtx 求值时还没初始化，会抛 ReferenceError 白屏：')
})

test('provide(dashCtx) 在 setup 内且与装配同处', () => {
  const { body } = scriptSetup(DASHBOARD)
  assert.match(body, /provide\('dashCtx',\s*buildDashCtx\(\{/, 'provide 的第二个参数必须就是装配调用')
})

// ---------------------------------------------------------------------------------------------
// 另一半白屏：模板引用了 setup 里根本不存在的名字。`<script setup>` 编译后，未绑定的标识符
// 会落到 `_ctx.X`（运行时 undefined），子页签静默不渲染——2026-12 拆分时 DashboardOverview
// 的 fmtInt/fmtTime/fmtAgo 就漏在装配之外，总览整块空白。
// ---------------------------------------------------------------------------------------------

const CHILDREN = ['DashboardOverview', 'DashboardTrace', 'DashboardPool', 'DashboardCost']
const JS_GLOBALS = new Set([
  'Number', 'String', 'Boolean', 'Array', 'Object', 'Math', 'JSON', 'Date', 'RegExp', 'Map', 'Set',
  'Promise', 'Symbol', 'Intl', 'parseInt', 'parseFloat', 'isNaN', 'isFinite',
  'encodeURIComponent', 'decodeURIComponent', 'encodeURI', 'decodeURI', 'undefined', 'NaN', 'Infinity'
])

test('页签子组件模板只能引用 setup 里已绑定的名字（经由 dashCtx 解构或本地声明）', () => {
  const req = createRequire(new URL('../package.json', import.meta.url))
  const { parse, compileScript } = req('@vue/compiler-sfc')

  const problems = []
  for (const name of CHILDREN) {
    const file = `src/views/dashboard/${name}.vue`
    const { descriptor } = parse(readFileSync(file, 'utf8'), { filename: file })
    const out = compileScript(descriptor, { id: name, inlineTemplate: true })
    const refs = [...new Set([...out.content.matchAll(/_ctx\.([A-Za-z_$][\w$]*)/g)].map(m => m[1]))]
    const missing = refs.filter(r => !JS_GLOBALS.has(r) && !r.startsWith('$'))
    if (missing.length) problems.push(`${name}: ${missing.join(', ')}`)
  }
  assert.deepEqual(problems, [], '这些模板变量在 setup 里没有绑定，运行时会静默不渲染：')
})

