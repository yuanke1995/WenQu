// @ts-check
// 右栏页签的拖动排序（HTML5 拖放，不依赖第三方库）。
// 只负责「拖哪个实例 / 落在谁前面还是后面」的判定与落点提示，顺序写回由 store.moveTab 完成。
// 单独成文件：ChatRightPanel.vue 已接近 800 行上限，且这份落点判定要能脱离浏览器单测。

/**
 * 给定待落点元素相对于指针的横向位置，判断插在前面还是后面。
 * 鼠标在元素左半边 → 前（before），右半边 → 后（after）。
 * @param {DOMRect} rect 目标页签包裹层的 getBoundingClientRect()
 * @param {number} clientX 指针横坐标
 * @returns {'before'|'after'}
 */
export function dropSideOf (rect, clientX) {
  return clientX < rect.left + rect.width / 2 ? 'before' : 'after'
}

/**
 * 根据拖动中被拖实例与悬停元素，算出需要高亮的落点（贴着哪个页签的哪一侧）。
 * 被拖的就是悬停目标、或落点等于原位（无需移动）时返回 null —— 不画提示线，免得误导。
 * @param {{ id: number }} dragging 被拖的页签实例
 * @param {{ id: number, el: HTMLElement }} target 悬停的页签实例与其包裹元素
 * @param {number} clientX 指针横坐标
 * @param {(id: number) => number} indexOf 当前顺序下标查询函数
 * @returns {{ id: number, side: 'before'|'after' } | null}
 */
export function resolveDropIndicator (dragging, target, clientX, indexOf) {
  if (!dragging || !target || !target.el) return null
  const fromIdx = indexOf(dragging.id)
  const toIdx = indexOf(target.id)
  if (fromIdx < 0 || toIdx < 0 || dragging.id === target.id) return null
  const side = dropSideOf(target.el.getBoundingClientRect(), clientX)
  const moveTo = side === 'before' ? toIdx : toIdx + 1
  // 插回原位（含自己左/右紧邻的一侧）等于没动，不画提示线
  if (moveTo === fromIdx || moveTo === fromIdx + 1) return null
  return { id: target.id, side }
}
