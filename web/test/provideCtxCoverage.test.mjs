import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'

// 大 provide 装配守卫：拆分后的子视图靠 `const {...} = ctx` 从父页 provide 的对象里取键。
// 这个对象在 setup 里立即求值，键在对象字面量里手工列举——子视图多解构一个父页没给的键，
// 运行时就是 undefined，静默失效。lint / vite build / 零件单测都抓不到（2026-12 拆分连爆过）。
// 这里做静态对账：`inject('<ctx>')` 子视图的解构键必须 ⊆ 父页 provide 对象的键清单。

const SRC = 'src/views'

/** 递归收集某目录下所有 .vue 文件 */
function vueFiles (dir) {
  const out = []
  const visit = d => {
    for (const e of readdirSync(d)) {
      const full = join(d, e)
      if (statSync(full).isDirectory()) visit(full)
      else if (e.endsWith('.vue')) out.push(full)
    }
  }
  visit(dir)
  return out
}

/**
 * 抽父页 provide 对象的键。支持两种写法：
 *   provide('CTX', { ... })           —— 内联字面量
 *   const pageCtx = { ... }; provide('CTX', pageCtx)  —— 先构建再传
 */
function provideKeys (file, ctxName) {
  const src = readFileSync(file, 'utf8')
  const inline = `provide('${ctxName}', {`
  let start = src.indexOf(inline)
  let bodyStart
  if (start >= 0) {
    bodyStart = start + inline.length
  } else {
    // provide('CTX', pageCtx) 形式：找 provide 之前最近的 `const pageCtx = {`
    const provideAt = src.indexOf(`provide('${ctxName}', pageCtx)`)
    assert.ok(provideAt >= 0, `${file} 找不到 provide('${ctxName}')`)
    const objAt = src.lastIndexOf('const pageCtx = {', provideAt)
    assert.ok(objAt >= 0, `${file} 找不到 pageCtx 构建处`)
    start = objAt
    bodyStart = objAt + 'const pageCtx = {'.length
  }
  let depth = 0
  let end = -1
  for (let i = bodyStart - 1; i < src.length; i++) {
    if (src[i] === '{') depth++
    else if (src[i] === '}') {
      depth--
      if (depth === 0) { end = i; break }
    }
  }
  assert.ok(end > start, `${file} 的 ${ctxName} 对象括号不闭合`)
  const body = src.slice(bodyStart, end)
  // 先剥掉 // 行注释（否则注释里的逗号会干扰切分），保留换行
  const clean = body.split('\n').map(l => l.replace(/\/\/.*$/, '')).join('\n')
  const keys = new Set()
  // 按顶层逗号/换行切分对象体（跳过嵌套的 () / {} / [] 内的逗号），每段取冒号前的键名
  let pDepth = 0
  let token = ''
  const flush = () => {
    const code = token.trim()
    const m = /^([A-Za-z_$][\w$]*)\s*:/.exec(code) || /^([A-Za-z_$][\w$]*)$/.exec(code)
    if (m) keys.add(m[1])
    token = ''
  }
  for (const ch of clean) {
    if (ch === '(' || ch === '[' || ch === '{') pDepth++
    else if (ch === ')' || ch === ']' || ch === '}') pDepth--
    if ((ch === ',' || ch === '\n') && pDepth === 0) { flush(); continue }
    token += ch
  }
  flush()
  return keys
}

/** 子视图解构键：支持 `const {...} = ctx` 与 `const {...} = inject('CTX')` 两种形态 */
function injectedKeys (file, ctxName) {
  const src = readFileSync(file, 'utf8')
  const m = new RegExp(`const\\s*\\{([\\s\\S]*?)\\}\\s*=\\s*(?:ctx|inject\\(['"]${ctxName}['"]\\))`).exec(src)
  if (!m) return null // 用 ctx.x 直接访问或无解构
  const keys = new Set()
  for (const k of m[1].split(',').map(s => s.trim()).filter(Boolean)) {
    const srcKey = k.split(':')[0].trim()
    if (/^[A-Za-z_$][\w$]*$/.test(srcKey)) keys.add(srcKey)
  }
  return keys
}

const ASSEMBLIES = [
  { ctx: 'agentPageCtx', parent: 'AgentsPage.vue' },       // 183 键纯字面量
  { ctx: 'aePageCtx', parent: 'AgentEvalPage.vue' },       // 117 键纯字面量
  { ctx: 'wfPageCtx', parent: 'FlowEditor.vue' },          // 84 键纯字面量
  // 以下两处用 ...spread 混入域对象（evalPageCtx 的 ...ov/...lab/...hist，setPageCtx 的 ...sched/...probe），
  // 静态无法展开 composable 返回的键，严格对账会误报。待这些装配点改为纯字面量后再纳入。
  // { ctx: 'evalPageCtx', parent: 'EvaluationPage.vue' },
  // { ctx: 'setPageCtx', parent: 'SettingsPage.vue' }
]

const allViews = vueFiles(SRC)

for (const asm of ASSEMBLIES) {
  test(`${asm.ctx}: 所有 inject 子视图的解构键都由父页 provide`, () => {
    const provided = provideKeys(`${SRC}/${asm.parent}`, asm.ctx)
    assert.ok(provided.size > 0, `${asm.ctx} 没抽到任何 provide 键（脚本需更新）`)
    let checked = 0
    for (const file of allViews) {
      if (file === `${SRC}/${asm.parent}`) continue
      const src = readFileSync(file, 'utf8')
      if (!src.includes(`inject('${asm.ctx}')`)) continue
      const used = injectedKeys(file, asm.ctx)
      if (!used) continue
      checked++
      const missing = [...used].filter(k => !provided.has(k))
      assert.deepEqual(missing, [], `${file} 解构了 ${asm.ctx} 没提供的键：${missing.join(', ')}`)
    }
    assert.ok(checked > 0, `${asm.ctx} 没找到任何 inject 解构子视图（脚本需更新）`)
  })
}
