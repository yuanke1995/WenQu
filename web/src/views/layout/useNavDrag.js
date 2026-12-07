// @ts-check
// 侧栏菜单「拖拽排序」域（从 AppLayout.vue 抽出）：指针拖拽 + FLIP 位移动画。
//
// 抽出理由：这一段约 130 行，只关心「把一行拖到新位置」，与菜单草稿的保存/复位无关；
// 摊在 1900 行外壳里时，改一次阈值要跨模板与三处函数翻找。
//
// 为什么不用原生 HTML5 DnD：
// 1. 拖影是浏览器在 dragstart 拍的**静态快照**，行在脚下让位后快照不会更新 ——
//    屏幕上同时出现「快照」和「真实行」两份，一个跟着鼠标、一个在被重排，视觉上就是「闪一下」；
// 2. dragover 每帧触发数次，每次越过中线就 splice 一次数组，列表反复重排，
//    而且没有过渡 ⇒ 位移是瞬跳而非滑动。
// 用指针事件自绘：一个 fixed 的幽灵行跟手（transform 合成层，不触发布局），
// 原行留作虚线占位，其他行用 FLIP（先量后移，差值补 transform 再放行）滑到新位。
// 三点注意：
// 1. 阈值 4px 才起拖 —— 否则一次普通点击会被判成拖拽；
// 2. 监听挂 window 而非元素：指针移出侧栏、或在松手前划出浏览器窗口也不丢事件；
// 3. 开关上 @pointerdown.stop 掐断起点，否则拨开关会顺带把行拖走。

import { ref, computed, nextTick, onUnmounted } from 'vue'

/**
 * @param {object} deps
 * @param {any} deps.navEditRows 编辑草稿行数组 ref（重排直接改它）
 * @param {any} deps.navEl 菜单容器 ref（量行位置用）
 */
export function useNavDrag({ navEditRows, navEl }) {
  const editDragId = ref('')
  const ghostTop = ref(0)       // 幽灵行 top（fixed，跟指针）
  const ghostBox = ref(/** @type {any} */ (null))    // { left, width } 按下瞬间量，用于幽灵行对齐原行
  let grabOffset = 0            // 指针按下点距行顶的距离：抓住哪一块就按哪一块拖
  let dragging = false

  /** id → 行元素（编辑态才存在，用于量位置） */
  function rowEl (id) {
    if (!navEl.value) return null
    return navEl.value.querySelector(`.nav-edit-row[data-id="${id}"]`)
  }
  /** 拖动行当前所在位置（数组重排会带着它跑，落点判定必须用实时位置而非按下时的） */
  function dragRowTop () {
    const el = rowEl(editDragId.value)
    return el ? el.getBoundingClientRect().top : 0
  }

  function onEditPointerDown (id, ev) {
    if (ev.button != null && ev.button !== 0) return
    const el = rowEl(id)
    if (!el) return
    grabOffset = ev.clientY - el.getBoundingClientRect().top
    editDragId.value = id
    dragging = false
    ghostBox.value = { left: el.getBoundingClientRect().left, width: el.getBoundingClientRect().width }
    window.addEventListener('pointermove', onEditPointerMove)
    window.addEventListener('pointerup', onEditPointerUp)
    window.addEventListener('pointercancel', onEditPointerUp)
  }
  function onEditPointerMove (ev) {
    if (!editDragId.value) return
    // 未达阈值前不动手：普通点击不该被拖拽取消动作搅一下
    if (!dragging && Math.abs(ev.clientY - (dragRowTop() + grabOffset)) < 4) return
    dragging = true
    ghostTop.value = ev.clientY - grabOffset
    reorderToPointer(ev.clientY)
  }
  function onEditPointerUp () {
    window.removeEventListener('pointermove', onEditPointerMove)
    window.removeEventListener('pointerup', onEditPointerUp)
    window.removeEventListener('pointercancel', onEditPointerUp)
    editDragId.value = ''
    ghostBox.value = null
    dragging = false
    // 兜底：动画中途松手/被 cancel 时清掉残留的 transform，否则下次 FLIP 会带着旧偏移起跑
    clearFlipOffsets()
  }
  onUnmounted(onEditPointerUp)

  /**
   * 落点判定：第一个「中线在指针下方」的非拖动行之前；都不在则排到末尾。
   * 以中线为界而不是行顶/行底 —— 行高与指针命中区不对称，用顶/底会让「拖过一半」的手感明显偏早或偏晚。
   * 逐行量 getBoundingClientRect（含正在滑动的动画位置），因此动画进行中也不会跳。
   */
  function reorderToPointer (y) {
    const list = navEditRows.value
    const fi = list.findIndex((r) => r.id === editDragId.value)
    if (fi < 0) return
    const rest = list.filter((r) => r.id !== editDragId.value)
    let idx = rest.length
    for (let i = 0; i < rest.length; i++) {
      const el = rowEl(rest[i].id)
      if (!el) continue
      const r = el.getBoundingClientRect()
      if (y < r.top + r.height / 2) { idx = i; break }
    }
    const next = rest.slice(0, idx).concat([list[fi]], rest.slice(idx))
    // 位置没变就别动数组：一次赋值就是一次 patch，dragover 级别的高频调用下这是主要开销来源
    if (next.every((r, i) => r.id === list[i].id)) return
    const before = captureRects()
    navEditRows.value = next
    playFlip(before)
  }

  /** FLIP：量下移动前的各行 top */
  function captureRects () {
    const map = new Map()
    if (!navEl.value) return map
    navEl.value.querySelectorAll('.nav-edit-row').forEach((el) => {
      map.set(el.dataset.id, el.getBoundingClientRect().top)
    })
    return map
  }
  /**
   * FLIP 的 F/L：补 transform 让行「先留在原处」，再放行让它滑到新位。
   * 强制读一次 offsetHeight 触发重排——不打断这个节奏，补上的 transform 会被
   * 连同新位置一起算掉，动画就退化成瞬移（等于没做）。
   * 拖动行自己不走 FLIP（它由指针直接驱动，且 dragging 类禁用 transition）。
   */
  function playFlip (before) {
    nextTick(() => {
      if (!navEl.value) return
      navEl.value.querySelectorAll('.nav-edit-row').forEach((el) => {
        const b = before.get(el.dataset.id)
        if (b == null) return
        const dy = b - el.getBoundingClientRect().top
        if (!dy) return
        el.style.transition = 'none'
        el.style.transform = `translateY(${dy}px)`
        void el.offsetHeight
        el.style.transition = ''
        el.style.transform = ''
      })
    })
  }
  function onFlipEnd (e) {
    if (e.target && e.target.style) {
      e.target.style.transform = ''
      e.target.style.transition = ''
    }
  }
  function clearFlipOffsets () {
    if (!navEl.value) return
    navEl.value.querySelectorAll('.nav-edit-row').forEach((el) => {
      if (el.style.transform) { el.style.transform = ''; el.style.transition = '' }
    })
  }

  /** 幽灵行数据：与占位行同源，改名/显隐立刻反映在指针下 */
  const dragRow = computed(() =>
    editDragId.value ? navEditRows.value.find((r) => r.id === editDragId.value) || null : null)

  return {
    editDragId, ghostTop, ghostBox, dragRow,
    onEditPointerDown, onEditPointerUp, onFlipEnd
  }
}
