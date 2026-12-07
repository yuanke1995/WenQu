// @ts-check
// 图表容器的源码折叠区与错误卡（从 utils/markdown.js 抽出）：mermaid 与 echarts 共用。
//
// 抽出理由：两个绘制层都要「成功换图、失败留源码」，节点构造完全同形；抽出来两边各调一次，
// 省得任何一边改了文案另一边没跟上。

export const showDiagramError = (el, code, e, onRetry) => {
  el.dataset.state = 'err'
  // 可重试的失败（组件加载/初始化）不写 data-done：源码不变时下次 enhance 还能再试一次
  if (onRetry) delete el.dataset.done
  else el.dataset.done = code
  el.textContent = ''
  const tip = document.createElement('div')
  tip.className = 'md-diagram-err'
  tip.textContent = '图表渲染失败：' + (e && e.message ? String(e.message).split('\n')[0] : '语法错误')
  el.append(tip)
  if (onRetry) {
    const btn = document.createElement('button')
    btn.type = 'button'
    btn.className = 'md-diagram-retry'
    btn.textContent = '重试'
    btn.addEventListener('click', () => {
      delete el.dataset.state
      delete el.dataset.done
      onRetry()
    })
    el.appendChild(btn)
  }
  el.appendChild(diagramSource(code, true))
}

/** 源码折叠区：优先复用渲染层已产出的 pre>code（省一次重建，且高亮/转义已在管线里做过） */
export const diagramSource = (code, open, reusePre) => {
  const det = document.createElement('details')
  det.className = 'md-diagram-src'
  det.open = !!open
  const sum = document.createElement('summary')
  sum.textContent = open ? '查看源码' : '图表源码'
  let pre = reusePre
  if (!pre) {
    pre = document.createElement('pre')
    const c = document.createElement('code')
    c.textContent = code
    pre.appendChild(c)
  }
  det.append(sum, pre)
  return det
}
