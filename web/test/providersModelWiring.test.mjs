import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

// 「模型编辑域与模型登记域共用同一份待保存列表」装配守卫。
//
// 2026-12-07 ProvidersPage 拆分（346cdb85）用「占位 ref 再回填另一个 ref」交接列表：
// const holder = { models: ref([]) }; holder.models.value = modelsApi.models
// Vue 的 ref 套 ref 会把内层 ref 包成 reactive 代理，于是编辑域里的 models.value 是 Ref 而不是数组，
// 点「确定」时 models.find 不是函数（页面只弹「页面出现异常，请刷新重试」）。
// 打开弹窗与 e2e 冒烟都走不到这条路径，只有真正点确定才炸——故用静态对账钉死装配。
//
// 规则：ProvidersPage 建一份 stagingModels，useModelEditForm 与 useProviderModels 收到的
// 必须是同一个 ref；useProviderModels 必须消费注入的 deps.models 而不是自建。

const PAGE = 'src/views/ProvidersPage.vue'
const MODELS = 'src/views/providers/useProviderModels.js'

const scriptSetup = file => {
  const src = readFileSync(file, 'utf8')
  const m = /<script setup>([\s\S]*?)<\/script>/.exec(src)
  assert.ok(m, `${file} 缺少 <script setup>`)
  return m[1]
}

/** 取 `name({ ... })` 调用的参数原文（按花括号配平，容忍多行） */
const callArgs = (body, name) => {
  const start = body.indexOf(`${name}({`)
  assert.ok(start >= 0, `找不到 ${name}({...}) 调用`)
  const open = body.indexOf('{', start)
  let depth = 0
  for (let i = open; i < body.length; i++) {
    if (body[i] === '{') depth++
    else if (body[i] === '}' && --depth === 0) return body.slice(open + 1, i)
  }
  assert.fail(`${name}({...}) 花括号未配平`)
}

test('ProvidersPage 把同一个待保存列表 ref 交给编辑域与登记域', () => {
  const body = scriptSetup(PAGE)
  assert.doesNotMatch(body, /modelsHolder/, '不要再引入占位 ref（ref 套 ref 会让 models.find 变成 undefined）')
  assert.match(body, /const stagingModels = ref\(/, '待保存列表应由页面持有一份 ref')

  const editArgs = callArgs(body, 'useModelEditForm')
  assert.match(editArgs, /models:\s*stagingModels\b/, '编辑域必须拿到页面那份 stagingModels')

  const modelsArgs = callArgs(body, 'useProviderModels')
  assert.match(modelsArgs, /models:\s*stagingModels\b/, '登记域必须拿到同一份 stagingModels')
})

test('useProviderModels 在注入时复用外部 ref，而不是自建', () => {
  const src = readFileSync(MODELS, 'utf8')
  assert.match(
    src,
    /const models = deps\.models \|\| ref\(/,
    'useProviderModels 必须优先用 deps.models 注入的 ref'
  )
})
