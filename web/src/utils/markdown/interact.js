// @ts-check
// Markdown 富渲染的交互出口（从 utils/markdown.js 抽出）：HTML/SVG 代码块预览弹层、
// 沙盒运行、页面级动作入口、document 级委托。
//
// 抽出理由：约 150 行，是「点了按钮之后发生什么」；与渲染管线、图表绘制无关。

import { message } from 'ant-design-vue'
import { EVENTS } from '../events.js'
import { sandboxRun } from '../../api.js'
import { CLOSE_ICON } from './icons'
import { lockBodyScroll } from '../bodyLock.js'

/**
 * HTML/SVG 代码块预览：弹层里放 sandbox iframe 载入 srcdoc，不给 same-origin（产物代码读不到本页）。
 *
 * <p>为什么不是「在代码块下面顶一块面板」：回答气泡只有 ~700px 宽、面板高 320px，一份按整页设计的
 * HTML 塞进去等于没预览——布局、响应式、溢出全看不出来。弹层给到 1080×86vh。
 * <p>DOM 由本模块自建、挂在 body 上、关掉即销毁：不进消息 DOM，所以流式每帧重渲染 v-html 拆不掉它，
 * 长会话里也不会攒下一堆还在跑脚本的活 iframe。
 */
let previewLayer = null   // { mask, blobUrl, onKey }；同一时刻只开一个

const closePreview = () => {
  if (!previewLayer) return
  const { mask, blobUrl, onKey, releaseBody } = previewLayer
  previewLayer = null
  document.removeEventListener('keydown', onKey)
  releaseBody()
  mask.remove()
  // 已经开出去的标签不受影响：revoke 只挡住「再拿这个 URL 去导航」
  if (blobUrl) URL.revokeObjectURL(blobUrl)
}

const openPreview = box => {
  const lang = (box.dataset.lang || '').toLowerCase()
  const code = box.querySelector('pre code')?.textContent || ''
  if (!code.trim()) return
  // 换预览对象时先把上次的 iframe 和 blob URL 收掉，别在 body 上叠层
  closePreview()
  // SVG 片段要包一层最小 HTML 才有个可渲染的文档
  const doc = lang === 'svg'
    ? `<!doctype html><meta charset="utf-8"><body style="margin:0;display:flex;justify-content:center">${code}</body>`
    : code
  // 「新窗口打开」用 blob: 而不是 data: —— 浏览器已禁止顶层导航到 data: URL，data: 链接点了没反应
  const blobUrl = URL.createObjectURL(new Blob([doc], { type: 'text/html;charset=utf-8' }))
  const mask = document.createElement('div')
  mask.className = 'md-preview-mask'
  const modal = document.createElement('div')
  modal.className = 'md-preview-modal'
  modal.setAttribute('role', 'dialog')
  modal.setAttribute('aria-label', '代码预览')
  const head = document.createElement('div')
  head.className = 'md-preview-head'
  const title = document.createElement('span')
  title.className = 'md-preview-title'
  title.textContent = '预览 · ' + (lang || 'html')
  const open = document.createElement('a')
  open.className = 'md-preview-open'
  open.href = blobUrl
  open.target = '_blank'
  open.rel = 'noopener'
  open.textContent = '新窗口打开'
  const close = document.createElement('button')
  close.type = 'button'
  close.className = 'md-preview-close'
  close.title = '关闭'
  close.innerHTML = CLOSE_ICON
  close.addEventListener('click', closePreview)
  head.append(title, open, close)
  const frame = document.createElement('iframe')
  frame.className = 'md-preview-frame'
  // allow-scripts 但**不给** allow-same-origin：产物里的脚本能跑，但拿不到父页 origin 去读 token/cookie
  frame.setAttribute('sandbox', 'allow-scripts')
  frame.setAttribute('title', '内容预览')
  frame.srcdoc = doc
  const body = document.createElement('div')
  body.className = 'md-preview-body'
  body.appendChild(frame)
  modal.append(head, body)
  // 只认「点在最外层遮罩本身」的点击：modal 是它的子节点，冒泡上来的那些 e.target 不是 mask
  mask.addEventListener('click', e => { if (e.target === mask) closePreview() })
  mask.appendChild(modal)
  const onKey = e => { if (e.key === 'Escape') closePreview() }
  document.addEventListener('keydown', onKey)
  document.body.appendChild(mask)
  previewLayer = { mask, blobUrl, onKey, releaseBody: lockBodyScroll() }
  close.focus()
}

/** 代码块「在沙盒中运行」：POST /sandbox/run，输出回填到该代码块下方的槽位 */
const runInSandbox = async (box, sessionId) => {
  const slot = box.querySelector('.md-code-slot')
  const btn = box.querySelector('.md-act-run')
  if (!slot || !btn) return
  const lang = (box.dataset.lang || '').toLowerCase()
  const code = box.querySelector('pre code')?.textContent || ''
  if (!code.trim()) return
  // 复用同一槽位：重复点覆盖上一次结果，不堆面板
  slot.textContent = ''
  box.classList.add('md-code-open')
  btn.disabled = true
  const panel = document.createElement('div')
  panel.className = 'md-run'
  const head = document.createElement('div')
  head.className = 'md-run-head'
  head.textContent = '运行中…'
  const out = document.createElement('pre')
  out.className = 'md-run-out'
  panel.append(head, out)
  slot.appendChild(panel)
  try {
    const r = await sandboxRun(sessionId, lang, code)
    const d = r.data || {}
    const exit = d.exitCode
    const dur = d.elapsedMs != null ? Math.round(d.elapsedMs) : null
    head.textContent = (exit === 0 ? '运行完成' : '运行失败（退出码 ' + exit + '）')
      + (dur != null ? ' · ' + dur + ' ms' : '')
      + (d.truncated ? ' · 输出过长已截断' : '')
    head.className = 'md-run-head ' + (exit === 0 ? 'ok' : 'err')
    out.textContent = d.output || '(无输出)'
    // 这段代码可能在沙盒里留下不会自己退的进程（跑个 server 试效果就是这种）。发一声，
    // 让对话页把「后台进程」卡揭出来：那张卡默认按「本会话有过沙盒工具调用」判存在，
    // 而只点过这个运行按钮的会话没有工具调用——不揭它就看不见、也停不掉自己起的进程。
    window.dispatchEvent(new CustomEvent(EVENTS.SANDBOX_RAN))
  } catch (e) {
    head.textContent = '运行失败'
    head.className = 'md-run-head err'
    out.textContent = e && e.message ? e.message : String(e)
  } finally {
    btn.disabled = false
  }
}

/**
 * 「在沙盒中运行」按钮的事件入口（与 copyCode 同为页面级委托，页面在 click 里先判 .code-copy 再判本函数）。
 * ctx: { sessionId } ——沙盒执行要会话上下文；缺 sessionId 时运行按钮不响应（不静默失败，给出提示）。
 * 「内联预览」**不在此列**：它不需要页面上下文，由下面的全局委托统一处理（单一入口，避免两处都命中）。
 */
export const handleMdAction = (btn, ctx = {}) => {
  if (btn.classList.contains('md-act-run')) {
    const box = btn.closest('.md-code')
    if (!box) return true
    const sid = ctx.sessionId
    if (!sid) {
      message.warning('当前不在会话中，无法在沙盒中运行')
      return true
    }
    runInSandbox(box, sid)
    return true
  }
  return false
}

// ==================== 全局委托：预览弹层 ====================
// 纯前端行为、不需要任何页面上下文，所以用 document 级委托统一处理：传了 preview:true 的那一页
// 不必自己接事件，也不会因为「某页忘了加委托」而留下一个点了没反应的按钮。
if (typeof document !== 'undefined') {
  document.addEventListener('click', e => {
    const target = /** @type {any} */ (e.target)
    const btn = target && target.closest ? target.closest('.md-act-preview') : null
    const box = btn && btn.closest('.md-code')
    if (box) openPreview(box)
  })
}
