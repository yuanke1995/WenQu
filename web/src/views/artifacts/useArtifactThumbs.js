// @ts-check
// 产物页「网格真实缩略」域（从 ArtifactsPage.vue 抽出）：可见区域懒加载、iframe 帧名额轮换、
// 文本缩略排队拉取、缩略区尺寸观测。
//
// 抽出理由：约 130 行、纯机制（IntersectionObserver / ResizeObserver / 队列），
// 与筛选排序、重命名、批量操作无关。摊在 1300 行 SFC 里时，改一个限流参数要在模板与函数间翻找。
//
// 为什么要有名额上限：网格一屏给每个网页产物挂一个 iframe，等于同时跑几十份文档；
// 按可见区域懒加载并限量（LIVE_FRAME_MAX），滚出视口的让位给新进视口的。

import { reactive } from 'vue'
import { artifactContent } from '../../api'
import { previewKindOf } from '../../utils/artifactView'
import { pickPreviewLines } from '../../utils/artifactPreview'
import {
  isArtifactMissing, markArtifactMissing, isMissingStatus, resourceStatusOf
} from '../../utils/artifactMissing'

/** 网页缩略按 375 逻辑宽渲染后缩放铺满缩略区（手机首屏比例） */
export const THUMB_LOGICAL_W = 375
const LIVE_FRAME_MAX = 10
const TEXT_FETCH_MAX = 3
const TEXT_KINDS = new Set(['md', 'text', 'table'])

export function useArtifactThumbs() {
  const thumbText = reactive({})
  const frameReady = reactive(new Set())
  const frameScale = reactive({})
  const thumbEls = new Map()
  const frameQueue = []
  const textQueue = []
  let textBusy = 0
  let thumbIo = null
  let frameRo = null

  const thumbLines = r => {
    if (isArtifactMissing(r)) return null
    const st = thumbText[r.id]
    return st && st.lines.length ? st.lines : null
  }

  /** 文本缩略：并发上限内逐个拉原文取前几行 */
  const pumpText = () => {
    while (textBusy < TEXT_FETCH_MAX && textQueue.length) {
      const row = textQueue.shift()
      const st = thumbText[row.id]
      if (!st || st.status !== 'loading') continue
      if (isArtifactMissing(row)) { delete thumbText[row.id]; continue }
      textBusy += 1
      artifactContent(row.id)
        .then(res => {
          const lines = pickPreviewLines((res && res.data && res.data.content) || '')
          thumbText[row.id] = { lines, status: lines.length ? 'ready' : 'empty' }
        })
        .catch(err => {
          // 404 说明文件已被清理：记住缺失、后续不再请求；其它错误只标 error，允许下次再试
          if (isMissingStatus(err && err.status)) markArtifactMissing(row.id)
          thumbText[row.id] = { lines: [], status: 'error' }
        })
        .finally(() => { textBusy -= 1; pumpText() })
    }
  }

  /** 网页缩略 iframe 加载完：从 Resource Timing 读响应码，404/410 记为缺失并撤掉这一帧 */
  const onFrameLoad = (row, e) => {
    const el = e && e.target
    const src = (el && el.src) || (row && row.url) || ''
    if (!isMissingStatus(resourceStatusOf(src))) return
    markArtifactMissing(row)
    frameReady.delete(row.id)
    delete frameScale[row.id]
  }

  /**
   * 网页缩略：名额满时只换掉已经滚出视口的帧。
   * 不在离开视口时直接卸载：滚回来时会退回线框，看着就像「过一会又变回去了」。
   */
  const pumpFrames = () => {
    while (frameQueue.length) {
      if (frameReady.size < LIVE_FRAME_MAX) {
        frameReady.add(frameQueue.shift().id)
        continue
      }
      let victim = ''
      let worst = 0
      for (const id of frameReady) {
        const el = thumbEls.get(id)
        if (!el) { victim = id; worst = Infinity; continue }
        const r = el.getBoundingClientRect()
        const vh = window.innerHeight || 0
        const d = r.bottom < 0 ? -r.bottom : (r.top > vh ? r.top - vh : 0)
        if (d > worst) { worst = d; victim = id }
      }
      if (!victim || worst <= 0) break
      frameReady.delete(victim)
      delete frameScale[victim]
    }
  }
  const enqueueFrame = row => {
    if (frameReady.has(row.id) || frameQueue.some(q => q.id === row.id)) return
    frameQueue.push(row)
    pumpFrames()
  }
  const exitThumb = row => {
    const i = frameQueue.findIndex(q => q.id === row.id)
    if (i >= 0) frameQueue.splice(i, 1)
    if (previewKindOf(row) === 'page') pumpFrames()
  }
  const startThumb = row => {
    if (isArtifactMissing(row)) return
    const kind = previewKindOf(row)
    if (kind === 'page') { enqueueFrame(row); return }
    if (!TEXT_KINDS.has(kind) || thumbText[row.id]) return
    thumbText[row.id] = { lines: [], status: 'loading' }
    textQueue.push(row)
    pumpText()
  }

  const ensureThumbIo = () => {
    if (thumbIo || typeof IntersectionObserver === 'undefined') return thumbIo
    thumbIo = new IntersectionObserver(entries => {
      for (const entry of entries) {
        const row = /** @type {any} */ (entry.target).__artRow
        if (!row) continue
        if (entry.isIntersecting) startThumb(row)
        else exitThumb(row)
      }
    }, { rootMargin: '160px 0px' })
    return thumbIo
  }
  /** 网格项挂载时登记（v-ref 回调）；同一个 id 换元素时先解绑旧的 */
  const registerThumb = (row, el) => {
    if (!el || !ensureThumbIo() || isArtifactMissing(row)) return
    const prev = thumbEls.get(row.id)
    if (prev === el) return
    if (prev) thumbIo.unobserve(prev)
    const elAny = /** @type {any} */ (el)
    elAny.__artRow = row
    thumbEls.set(row.id, el)
    thumbIo.observe(el)
  }
  /** iframe 挂载：量缩略区宽度算缩放比（内容按 375 逻辑宽渲染） */
  const bindFrame = (id, el) => {
    if (!el) return
    const box = el.parentElement
    if (!box) return
    if (typeof ResizeObserver !== 'undefined') {
      if (!frameRo) {
        frameRo = new ResizeObserver(entries => {
          for (const entry of entries) {
            const fid = /** @type {any} */ (entry.target).__artId
            if (fid && entry.contentRect.width) frameScale[fid] = entry.contentRect.width / THUMB_LOGICAL_W
          }
        })
      }
      const boxAny = /** @type {any} */ (box)
      boxAny.__artId = id
      frameRo.observe(box)
    }
    if (box.clientWidth) frameScale[id] = box.clientWidth / THUMB_LOGICAL_W
  }
  /** 列表刷新后：把已不在结果里的帧与排队项清掉（避免名额被幽灵占着） */
  const pruneFrames = ids => {
    for (const id of frameReady) {
      if (!ids.has(id)) {
        frameReady.delete(id)
        delete frameScale[id]
      }
    }
    for (let i = frameQueue.length - 1; i >= 0; i -= 1) {
      if (!ids.has(frameQueue[i].id)) frameQueue.splice(i, 1)
    }
    pumpFrames()
  }

  return {
    thumbText, frameReady, frameScale, thumbLines,
    startThumb, registerThumb, bindFrame, pruneFrames, onFrameLoad
  }
}
