// @ts-check
// 移动壳「图片查看手势」（从 h5/MobileChatPage.vue 抽出）：双指缩放、双击 1x↔2x、
// 放大后拖动、1x 左右滑切图、下滑关闭、返回键两段式。
//
// 抽出理由：约 150 行纯手势数学；与问答引擎、输入卡、sheet 族都无关，
// 抽出来这一页才看得清「聊天主线」本身。

import { computed, ref, watch } from 'vue'

const LB_MAX = 4

/** 放大后拖动不出图：offsetWidth/Height 是不含 transform 的布局盒，按当前倍率换算可拖范围 */
function clampDrag(el, tx, ty, scale) {
  if (!el) return { x: tx, y: ty }
  const maxX = Math.max(0, (el.offsetWidth * scale - window.innerWidth) / 2)
  const maxY = Math.max(0, (el.offsetHeight * scale - window.innerHeight) / 2)
  return { x: Math.min(maxX, Math.max(-maxX, tx)), y: Math.min(maxY, Math.max(-maxY, ty)) }
}

/** 双指缩放的数学（模块级纯函数）：返回 {scale, x, y}；缩回 1x 返回 null 交给调用方复位 */
function pinchResult(a, b, g) {
  const dist = Math.hypot(a.x - b.x, a.y - b.y) || 1
  const mid = { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 }
  const scale = Math.min(LB_MAX, Math.max(1, g.scale * dist / g.dist))
  if (scale <= 1.01) return null
  const fx = g.mid.x - window.innerWidth / 2
  const fy = g.mid.y - window.innerHeight / 2
  return {
    scale,
    x: fx - (fx - g.tx) * (scale / g.scale) + (mid.x - g.mid.x),
    y: fy - (fy - g.ty) * (scale / g.scale) + (mid.y - g.mid.y)
  }
}


/**
 * @param {object} deps
 * @param {any} deps.preview 图片查看层状态（{ list, idx }）
 * @param {() => void} deps.closePreview 关闭查看层
 */
export function useMobileLightbox({ preview, closePreview }) {
  const lbImgEl = ref(/** @type {any} */ (null))
  const lbScale = ref(1)
  const lbTx = ref(0)
  const lbTy = ref(0)
  const lbDragging = ref(false)
  const lbImgStyle = computed(() => ({
    transform: `translate3d(${lbTx.value}px, ${lbTy.value}px, 0) scale(${lbScale.value})`
  }))
  let unbind = () => {}
  const lbPtrs = new Map()
  let lbPinch = null
  let lbSingle = null
  let lbSuppressClick = false
  let lbLastTap = { t: 0, x: 0, y: 0 }
  const lbZoomed = () => lbScale.value > 1.01
  const lbResetZoom = () => { lbScale.value = 1; lbTx.value = 0; lbTy.value = 0 }

  const lbClamp = (tx, ty, scale) => clampDrag(lbImgEl.value, tx, ty, scale)

  function lbDown(e) {
    // 切图/关闭钮不是滑动起点，否则点它们会先被当成一次手势
    const target = /** @type {any} */ (e.target)
    if (target && target.closest && target.closest('button')) return
    if (e.pointerType === 'mouse' && e.button !== 0) return
    lbPtrs.set(e.pointerId, { x: e.clientX, y: e.clientY })
    lbDragging.value = true
    lbSuppressClick = false
    try { e.currentTarget.setPointerCapture(e.pointerId) } catch (err) { /* 无捕获也能收到层内移动 */ }
    if (lbPtrs.size === 1) {
      lbPinch = null
      lbSingle = { x: e.clientX, y: e.clientY, t: Date.now(), moved: false, tx: lbTx.value, ty: lbTy.value }
    } else if (lbPtrs.size === 2) {
      lbSingle = null
      const [a, b] = [...lbPtrs.values()]
      lbPinch = {
        dist: Math.hypot(a.x - b.x, a.y - b.y) || 1,
        scale: lbScale.value,
        mid: { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 },
        tx: lbTx.value, ty: lbTy.value
      }
    }
  }

  /** 双指缩放：以中点为锚，指尖下那一点停在原处；双指整体位移同时换算成拖动 */
  function pinchMove() {
    const [a, b] = [...lbPtrs.values()]
    const r = pinchResult(a, b, lbPinch)
    if (!r) { lbResetZoom(); return }
    const c = lbClamp(r.x, r.y, r.scale)
    lbScale.value = r.scale
    lbTx.value = c.x
    lbTy.value = c.y
  }

  function lbMove(e) {
    const p = lbPtrs.get(e.pointerId)
    if (!p) return
    p.x = e.clientX; p.y = e.clientY
    if (lbPinch && lbPtrs.size >= 2) {
      pinchMove()
      lbSuppressClick = true
      return
    }
    if (!lbSingle) return
    const dx = e.clientX - lbSingle.x
    const dy = e.clientY - lbSingle.y
    if (Math.hypot(dx, dy) > 6) { lbSingle.moved = true; lbSuppressClick = true }
    if (lbZoomed()) {
      const c = lbClamp(lbSingle.tx + dx, lbSingle.ty + dy, lbScale.value)
      lbTx.value = c.x; lbTy.value = c.y
    } else if (Math.abs(dx) >= Math.abs(dy)) {
      lbTx.value = dx
    } else if (dy > 0) {
      lbTy.value = dy
    }
  }

  /** 抬手后结算：返回 {single, done}；done=true 表示本次抬手已被消化（双指剩一指） */
  function settleUp() {
    // 双指松开一指：别把剩下那根当成一次新的点按
    if (lbPinch && lbPtrs.size === 1) {
      const r = [...lbPtrs.values()][0]
      lbPinch = null
      lbSingle = { x: r.x, y: r.y, t: Date.now(), moved: true, tx: lbTx.value, ty: lbTy.value }
      return { single: null, done: true }
    }
    if (lbPtrs.size) return { single: null, done: true }
    lbDragging.value = false
    const single = lbSingle
    lbPinch = null
    lbSingle = null
    return { single, done: false }
  }

  function lbUp(e) {
    if (!lbPtrs.has(e.pointerId)) return
    lbPtrs.delete(e.pointerId)
    try { e.currentTarget.releasePointerCapture(e.pointerId) } catch (err) { /* 系统已收回 */ }
    const { single, done } = settleUp()
    if (done) return
    if (!single) return
    const dx = lbTx.value
    const dy = lbTy.value
    const isTap = !single.moved && Date.now() - single.t < 250
    if (isTap) {
      // 双击：命中同一点两次（300ms/30px 内）→ 1x↔2x；只点一次不当双击
      const now = Date.now()
      const last = lbLastTap
      const isDouble = now - last.t < 300 && Math.hypot(e.clientX - last.x, e.clientY - last.y) < 30
      lbLastTap = isDouble ? { t: 0, x: 0, y: 0 } : { t: now, x: e.clientX, y: e.clientY }
      if (isDouble) { if (lbZoomed()) lbResetZoom(); else lbZoomTo(e.clientX, e.clientY) }
      return
    }
    if (lbZoomed()) return
    // 1x：左右滑切图（60px 阈值，横向占优），下滑关闭；都不满足就弹回
    const horiz = Math.abs(dx) > Math.abs(dy) * 1.2 && Math.abs(dx) > 60
    const down = dy > 80 && Math.abs(dy) > Math.abs(dx) * 1.2
    if (horiz) lbNav(dx < 0 ? 1 : -1)
    else if (down) { lbResetZoom(); closePreview() }
    else { lbTx.value = 0; lbTy.value = 0 }
  }

  function lbZoomTo(x, y) {
    const scale = 2
    const fx = x - window.innerWidth / 2
    const fy = y - window.innerHeight / 2
    const c = lbClamp(fx * (1 - scale), fy * (1 - scale), scale)
    lbScale.value = scale
    lbTx.value = c.x
    lbTy.value = c.y
  }

  function lbNav(dir) {
    if (preview.list.length < 2) return
    lbResetZoom()
    preview.idx = (preview.idx + dir + preview.list.length) % preview.list.length
  }

  /** 点黑边关闭；刚做过手势的那一下 click 要吞掉，否则一滑就直接把自己关了 */
  const onLightboxClick = () => {
    if (lbSuppressClick) { lbSuppressClick = false; return }
    closePreview()
  }
  // 返回键：放大态先复位，再按一次才关（与 sheetStack 的结算顺序一致）
  const lbBack = () => { if (lbZoomed()) lbResetZoom(); else closePreview() }

  /** 关闭/换一批图：缩放与手势状态一并归零，下次打开不能继承上一次的倍率与拖动位置 */
  function resetAll() {
    lbResetZoom()
    lbPtrs.clear(); lbPinch = null; lbSingle = null; lbDragging.value = false; lbSuppressClick = false
    lbLastTap = { t: 0, x: 0, y: 0 }
  }

  /**
   * 把图片查看层接进 sheet 栈（整屏、无抓手，但同样得吃系统返回键）。
   * baseZ 与 CSS 对齐（1300），保证「后开的在上面」与「后开的先关」是同一个顺序。
   * @param {(onBack: () => void, z: number) => number} addSheet
   * @param {(token: number) => void} removeSheet
   */
  function bindSheetStack(addSheet, removeSheet) {
    let token = 0
    unbind = () => { if (token) { removeSheet(token); token = 0 } }
    watch(() => preview.list.length, n => {
      if (n && !token) token = addSheet(lbBack, 1300)
      else if (!n && token) { removeSheet(token); token = 0 }
      if (!n) resetAll()
    })
    watch(() => preview.idx, () => lbResetZoom())
  }

  return {
    lbImgEl, lbScale, lbDragging, lbImgStyle,
    lbDown, lbMove, lbUp, lbNav, onLightboxClick, lbBack,
    resetAll, bindSheetStack, unbind
  }
}
