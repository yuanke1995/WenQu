import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { basename, dirname, join } from 'node:path'

// 「子组件样式没跟过去」守卫。
//
// 2026-12 规模债拆分时，ProvidersPage（2582→439）与 DashboardPage（2291→841）都把模板切成
// 同目录下的子组件，而 <style scoped src="./XxxPage.css"> 只留在页面自己身上。
// scoped 样式的 data-v-xxx 只打到父组件元素和子组件根节点，子组件内部模板一个属性都拿不到，
// 整张样式表对它们是死的：卡片墙退化成整宽单列、状态圆点消失、API Key 掩码失效。
// lint / build / 零件单测全绿（同 2026-11 装配层事故）。
//
// 规则：同目录的页面 CSS（非全局）里定义的类名，某 .vue 在模板里用了、自己却没有任何 <style>
// 块——它拿不到这些样式。仓库既有写法是每个子组件都带
// <style scoped src="./XxxPage.css"></style>（见 agents/、eval/、members/）。

const VIEWS = join(import.meta.dirname, '..', 'src', 'views')

// 已知存量违规：修好后删掉对应条目（棘轮只许变少）。
const KNOWN_UNSTYLED = {
  // 2026-12-08 dashboard 四个页签子组件已补 <style scoped src="./DashboardPage.css">，白名单清空
}

const walk = (dir, out = []) => {
  for (const name of readdirSync(dir)) {
    const full = join(dir, name)
    if (statSync(full).isDirectory()) walk(full, out)
    else out.push(full)
  }
  return out
}

// 全局样式（app.css / *.global.css）不受 scoped 限制，任何组件都能用
const isGlobalCss = name => name === 'app.css' || name.endsWith('.global.css')

const classNames = css => {
  const text = css.replace(/\/\*[\s\S]*?\*\//g, '')
  return new Set([...text.matchAll(/\.(-?[_a-zA-Z][\w-]*)/g)].map(m => m[1]))
}

const templateClasses = vue => {
  const tpl = vue.split(/<script/)[0]
  const out = new Set()
  for (const m of tpl.matchAll(/\bclass="([^"]*)"/g)) m[1].split(/\s+/).filter(Boolean).forEach(c => out.add(c))
  return out
}

const violations = () => {
  const files = walk(VIEWS)
  const bad = {}
  for (const cssFile of files.filter(f => f.endsWith('.css') && !isGlobalCss(basename(f)))) {
    const dir = dirname(cssFile)
    const defined = classNames(readFileSync(cssFile, 'utf8'))
    for (const vueFile of files.filter(f => f.endsWith('.vue') && dirname(f) === dir)) {
      const vue = readFileSync(vueFile, 'utf8')
      if (/<style[\s>]/.test(vue)) continue
      const used = [...templateClasses(vue)].filter(c => defined.has(c))
      if (used.length) bad[vueFile.slice(VIEWS.length + 1)] = { css: basename(cssFile), used: used.slice(0, 4) }
    }
  }
  return bad
}

test('没有 <style> 的子组件不该用同目录页面 CSS 的类名（scoped 不穿透子组件内部）', () => {
  const actual = violations()
  const unexpected = Object.keys(actual).filter(rel => !KNOWN_UNSTYLED[rel])
  assert.deepEqual(unexpected.map(rel => `${rel}：${actual[rel].used.join('/')} 只在 ${actual[rel].css}`), [],
    '以下子组件没有任何样式块，却用了同目录页面 CSS 的类名')
})

test('已知存量违规只许变少：修好的条目必须从白名单删掉', () => {
  const actual = violations()
  const stale = Object.keys(KNOWN_UNSTYLED).filter(rel => !actual[rel])
  assert.deepEqual(stale, [], `以下文件已修好，请从 KNOWN_UNSTYLED 删除：\n${stale.join('\n')}`)
})
