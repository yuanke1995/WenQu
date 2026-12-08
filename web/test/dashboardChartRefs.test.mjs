import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync } from 'node:fs'
import { join } from 'node:path'
import { OVERVIEW_KEYS, TRACE_KEYS, POOL_KEYS, COST_KEYS } from '../src/views/dashboard/dashCtx.js'

// 看板页签子组件的模板 ref 必须能在本组件里解析：
//   - 要么是子组件自己声明的变量（图表以外的本地 DOM），
//   - 要么是 dashCtx 交下来的那条 ref（图表容器：父页 renderCharts 要读同一个 ref）。
// 两边都不满足时 Vue 不会报错，ref 永远 null —— 2026-12-08 实机发现「总览的趋势图/命中构成永远空白」
// 就是这个：模板写了 ref="trendEl"，父页持有 ref 并渲染，但 OVERVIEW_KEYS 里没这两个键，
// buildDashCtx 把它们滤掉，子组件拿不到、父页也就永远收不到元素。

const DIR = join(import.meta.dirname, '..', 'src', 'views', 'dashboard')
const PROVIDED = new Set([...OVERVIEW_KEYS, ...TRACE_KEYS, ...POOL_KEYS, ...COST_KEYS])

const files = readdirSync(DIR).filter(f => f.endsWith('.vue'))

const templateRefs = src => {
  const tpl = src.split(/<script/)[0]
  return [...tpl.matchAll(/\bref="([A-Za-z_$][\w$]*)"/g)].map(m => m[1])
}

const localDecls = src => {
  const script = src.split(/<script[^>]*>/)[1] || ''
  const names = new Set()
  for (const m of script.matchAll(/\b(?:const|let|var)\s+([A-Za-z_$][\w$]*)/g)) names.add(m[1])
  // 解构声明：const { a, b } = xxx
  for (const m of script.matchAll(/\b(?:const|let|var)\s*\{([^}]*)\}/g)) {
    for (const part of m[1].split(',')) {
      const n = part.trim().split(':').pop().trim().split(/\s*=/)[0].trim()
      if (/^[A-Za-z_$][\w$]*$/.test(n)) names.add(n)
    }
  }
  return names
}

test('看板子组件的模板 ref 要么本地声明、要么由 dashCtx 下发', () => {
  const bad = []
  for (const f of files) {
    const src = readFileSync(join(DIR, f), 'utf8')
    const locals = localDecls(src)
    for (const ref of templateRefs(src)) {
      if (!locals.has(ref) && !PROVIDED.has(ref)) bad.push(`${f}: ref="${ref}" 既没本地声明也不在 dashCtx 键清单`)
    }
  }
  assert.deepEqual(bad, [], bad.join('\n'))
})

test('图表容器 ref 必须在 dashCtx 键清单里（父页要拿同一个 ref 渲染）', () => {
  const chartRefs = new Set()
  for (const f of files) {
    const src = readFileSync(join(DIR, f), 'utf8')
    const tpl = src.split(/<script/)[0]
    for (const m of tpl.matchAll(/ref="([A-Za-z_$][\w$]*)"/g)) {
      // 图表容器 = 该元素带 echart 类
      const tag = tpl.slice(Math.max(0, m.index - 200), m.index + 200)
      if (/echart/.test(tag)) chartRefs.add(`${f}:${m[1]}`)
    }
  }
  assert.ok(chartRefs.size >= 5, `至少应有 5 个图表容器，实际 ${[...chartRefs].join(',')}`)
  for (const entry of chartRefs) {
    const ref = entry.split(':')[1]
    assert.ok(PROVIDED.has(ref), `${entry} 不在 dashCtx 键清单里，父页 renderCharts 收不到元素`)
  }
})
