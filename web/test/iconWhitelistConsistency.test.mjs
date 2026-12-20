import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

// 图标白名单一致性守卫（单向蕴含）：权限管理页可选择的图标（permissionsMeta.ICONS）
// 必须是侧栏渲染能识别的图标（AppLayout.ICONS）的子集。否则管理页选了一个图标，
// 侧栏认不出就回落成默认文件图标——功能上不报错，但展示静默错位。
// 两边刻意不完全相等（侧栏还有 Plus/Question 等自用图标），故只守子集方向。

const META = 'src/views/permissions/permissionsMeta.js'
const LAYOUT = 'src/views/AppLayout.vue'

/** 从 `const ICONS = { ... }` 里抽图标名（标识符形式，逗号分隔） */
function iconKeys (file) {
  const src = readFileSync(file, 'utf8')
  const m = /(?:const|export const) ICONS\s*=\s*\{([\s\S]*?)\}/.exec(src)
  assert.ok(m, `${file} 找不到 ICONS 定义`)
  const keys = new Set()
  for (const line of m[1].split('\n')) {
    const code = line.split('//')[0]
    for (const token of code.split(',')) {
      const name = token.trim()
      if (/^[A-Za-z_$][\w$]*$/.test(name)) keys.add(name)
    }
  }
  return keys
}

test('权限页可选图标全部能被侧栏识别', () => {
  const meta = iconKeys(META)
  const layout = iconKeys(LAYOUT)
  assert.ok(meta.size > 0 && layout.size > 0, '两侧 ICONS 不得为空')
  const missing = [...meta].filter(k => !layout.has(k))
  assert.deepEqual(missing, [],
    `权限页可选用但侧栏不认的图标（会回落文件图标）：${missing.join(', ')}`)
})
