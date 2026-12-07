// @ts-check
// 知识块图片灯箱（从 DocumentsPage.vue 抽出）：多图切换 / 滚轮缩放 / 拖动平移 / ESC 关闭。
//
// 抽出理由：这是一组「图片浮层」的交互状态机，与文档列表/知识块数据无关；
// 摊在 2000 行 SFC 里时，改一次滚轮步长要翻整个文件。
//
// 依赖注入：copyCode（代码块复制按钮委托）由调用方传入。

import { ref, computed, watch } from 'vue'

/**
 * @param {object} deps
 * @param {(btn: any) => void} deps.copyCode 代码块复制
 */
export function useKbLightbox({ copyCode }) {
  const kbImgList = ref([])
  const kbImgIndex = ref(0)
  const kbImgUrl = computed(() => kbImgList.value[kbImgIndex.value] || '')
  const kbImgZoom = ref(1)
  const kbImgOffset = ref({ x: 0, y: 0 })
  const kbImgDrag = ref(null)
  const resetKbImgView = () => { kbImgZoom.value = 1; kbImgOffset.value = { x: 0, y: 0 } }
  const kbImgPrev = () => { if (kbImgIndex.value > 0) { kbImgIndex.value--; resetKbImgView() } }
  const kbImgNext = () => { if (kbImgIndex.value < kbImgList.value.length - 1) { kbImgIndex.value++; resetKbImgView() } }
  const closeKbImg = () => { kbImgList.value = []; kbImgIndex.value = 0; resetKbImgView(); kbImgDrag.value = null }
  /** 知识块内容点击（事件委托）：图片 → 灯箱（同容器多图可切换）；代码复制按钮 → copyCode */
  const openKbImgPreview = e => {
    const t = e.target
    const copyBtn = t && t.closest ? t.closest('.code-copy') : null
    if (copyBtn) { copyCode(copyBtn); return }
    if (t && t.tagName && t.tagName.toLowerCase() === 'img') {
      const mdEl = t.closest('.md')
      const imgs = mdEl ? Array.from(mdEl.querySelectorAll('img')) : [t]
      kbImgList.value = imgs.map(i => i.getAttribute('src'))
      kbImgIndex.value = Math.max(0, imgs.indexOf(t))
      resetKbImgView()
    }
  }
  const onKbImgWheel = e => {
    let factor = Math.pow(1.08, -e.deltaY / 100)
    if (factor > 1.3) factor = 1.3
    if (factor < 1 / 1.3) factor = 1 / 1.3
    kbImgZoom.value = Math.min(8, Math.max(0.25, kbImgZoom.value * factor))
  }
  const onKbImgMouseDown = e => {
    if (e.button !== 0) return
    kbImgDrag.value = { startX: e.clientX, startY: e.clientY, ox: kbImgOffset.value.x, oy: kbImgOffset.value.y }
    e.preventDefault()
  }
  const onKbImgMouseMove = e => {
    if (!kbImgDrag.value) return
    kbImgOffset.value.x = kbImgDrag.value.ox + (e.clientX - kbImgDrag.value.startX)
    kbImgOffset.value.y = kbImgDrag.value.oy + (e.clientY - kbImgDrag.value.startY)
  }
  const onKbImgMouseUp = () => { kbImgDrag.value = null }
  const onKbImgKeydown = e => {
    if (e.key === 'Escape') closeKbImg()
    else if (e.key === 'ArrowLeft') kbImgPrev()
    else if (e.key === 'ArrowRight') kbImgNext()
  }
  watch(kbImgUrl, v => {
    if (v) window.addEventListener('keydown', onKbImgKeydown)
    else window.removeEventListener('keydown', onKbImgKeydown)
  })


  return {
    kbImgList, kbImgIndex, kbImgUrl, kbImgZoom, kbImgOffset,
    resetKbImgView, kbImgPrev, kbImgNext, closeKbImg, openKbImgPreview,
    onKbImgWheel, onKbImgMouseDown, onKbImgMouseMove, onKbImgMouseUp
  }
}
