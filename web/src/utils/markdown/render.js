// @ts-check
// Markdown 同步渲染管线（从 utils/markdown.js 抽出）：markdown-it 实例、围栏骨架、
// 表格容错、DOMPurify 消毒、图片与引用角标的 DOM 后处理、代码块动作按钮、渲染 LRU 缓存。
//
// 抽出理由：这是「文本 → 安全 HTML」的纯同步管线；与 mermaid/echarts 的异步补画、
// 预览弹层、沙盒运行都不相干，拆开后各自可单独读。

import MarkdownIt from 'markdown-it'
import DOMPurify from 'dompurify'
import hljs from 'highlight.js/lib/common'
import { message } from 'ant-design-vue'
import { writeClipboard } from '../clipboard'
import { resolveMediaUrl as resolveImg } from '../mediaUrl'
import { onImgError } from './media'
import {
  COPY_SVG, CHECK_SVG, RUN_ICON, PREVIEW_ICON, actBtn
} from './icons'

// 三条语言白名单与后端 SandboxController.LANGS 保持一致（前端不给按钮，后端也会拒）。
export const MERMAID_LANG = 'mermaid'
// KPI：回答开头的 3–6 个总量/关键指标。围栏内放 JSON（与 echarts 同一条只 parse 不 eval 口径），
// 由界面渲染成指标卡；拿不到真数的项应当整项不出现，而不是补一个估算值。
export const KPI_LANG = 'kpi'
// ECharts：围栏里放一份完整的 option JSON，enhanceDiagrams 解析后用 echarts 渲染成交互图表。
// 只认 JSON（不 eval）：option 里不能带函数/注释，模型给的 formatter 只能用 '{b}: {c}' 字符串模板。
export const ECHARTS_LANG = 'echarts'
export const PREVIEW_LANGS = new Set(['html', 'htm', 'xml', 'svg'])
export const RUNNABLE_LANGS = new Set(['python', 'python3', 'node', 'javascript', 'js', 'bash', 'sh', 'shell'])

// markdown-it 实例（配置与渲染管线整体一致）
// 安全：html:false（不渲染原始 HTML）+ DOMPurify 白名单双保险
export const md = new MarkdownIt({
  html: false,
  linkify: true,
  breaks: true,                 // 单换行即换行
  langPrefix: 'hljs language-', // 代码块带 hljs 类才能着色
  highlight(str, lang) {
    if (lang && hljs.getLanguage(lang)) {
      try { return hljs.highlight(str, { language: lang, ignoreIllegals: true }).value } catch (e) { /* 落空走兜底 */ }
    }
    return md.utils.escapeHtml(str) // 兜底必须手动转义（markdown-it 不自动转义 highlight 返回值）
  }
})
// 降级标题：h1→h2 ... h6 封顶（h1 留给页面）
// 标题锚点：给每条回答的 H2/H3 一个稳定 id，回答大纲与深链都靠它。
// id 只由标题文本 + 本次渲染内的序号决定（不引入时间戳），同一份内容重复渲染得到同一批 id。
const headingSlug = s => String(s || '').trim().toLowerCase()
  .replace(/[^\p{L}\p{N}]+/gu, '-').replace(/^-+|-+$/g, '').slice(0, 48) || 'section'
md.renderer.rules.heading_open = (tokens, idx, options, env) => {
  const tag = Math.min(+tokens[idx].tag[1] + 1, 6)
  const e = env || {}
  const seq = (e.headingSeq = (e.headingSeq || 0) + 1)
  const text = (tokens[idx + 1] && tokens[idx + 1].content) || ''
  return `<h${tag} id="${md.utils.escapeHtml(headingSlug(text))}-${seq}">`
}
md.renderer.rules.heading_close = t => `</h${Math.min(+t[0].tag[1] + 1, 6)}>`

// 围栏渲染：语言决定挂哪些能力。此处**只输出无交互的骨架**（容器 + data 属性），
// 按钮/详情节点一律交给后面的 DOM 后处理用 createElement 建——
// v-html 的字符串要过 DOMPurify，按钮与 details 的白名单不该由渲染层去赌。
const fence = (tokens, idx) => {
  const token = tokens[idx]
  const info = (token.info || '').trim()
  const lang = info.split(/\s+/)[0].toLowerCase()
  const code = token.content
  // Mermaid / ECharts：源码放**文本子节点**（pre>code），不放 data-code 属性。
  // 原因：DOMPurify 的 mXSS 守卫（SAFE_FOR_XML，分支 /((--!?|])>)|<\/(style|script|…)/i）
  // 会剥掉任何**值里含 `-->` / `]>`** 的属性，而 mermaid 源码恰恰满屏 `A --> B`、`A -.-> B`，
  // 放属性里等于属性必被剥光。文本节点不受该守卫影响，故源码走 pre>code，由 enhanceDiagrams 取 textContent。
  // echarts 的 option JSON 里也有 `}]`、字符串里可能有 `-->`，同一条路走文本子节点。
  if (lang === MERMAID_LANG || lang === ECHARTS_LANG) {
    const attr = lang === ECHARTS_LANG ? ' data-md-echart' : ''
    return `<div class="md-diagram"${attr} data-md-diagram>`
      + `<pre class="md-diagram-src-code"><code>${md.utils.escapeHtml(code)}</code></pre>`
      + `</div>`
  }
  if (lang === KPI_LANG) {
    return `<div class="md-kpi" data-md-kpi>`
      + `<pre class="md-kpi-src"><code>${md.utils.escapeHtml(code)}</code></pre>`
      + `</div>`
  }
  const highlighted = md.options.highlight(code, lang)
  // data-lang 决定后处理挂哪些按钮；data-md-code 标记「围栏产物」，复制按钮注入据此跳过重复生成
  return `<div class="md-code" data-md-code data-lang="${md.utils.escapeHtml(lang)}">`
    + `<div class="md-code-head"><span class="md-code-lang">${md.utils.escapeHtml(lang)}</span></div>`
    + `<pre><code class="hljs${lang ? ' language-' + md.utils.escapeHtml(lang) : ''}">${highlighted}</code></pre>`
    + `<div class="md-code-slot"></div>`
    + `</div>`
}
md.renderer.rules.fence = fence

// 代码块复制（事件委托入口）：clipboard API 优先（localhost 安全上下文），execCommand 兜底
export const copyCode = btn => {
  // 复制按钮不一定在 pre 里：有语言标注的围栏它挂标题栏，无标注的挂外框（都跟 pre 同级）
  const pre = btn.closest('pre') || btn.closest('.md-code')?.querySelector('pre')
  if (!pre) return
  const txt = (pre.querySelector('code')?.textContent ?? pre.innerText).trim()
  if (!txt) return
  const ok = () => {
    btn.classList.add('copied')
    btn.title = '已复制'
    btn.innerHTML = CHECK_SVG
    setTimeout(() => { btn.classList.remove('copied'); btn.title = '复制'; btn.innerHTML = COPY_SVG }, 1600)
  }
  writeClipboard(txt).then(copied => {
    if (copied) ok(); else message.error('复制失败，请手动复制')
  })
}

// 知识块原文：把无编号的 [图片]/[图片：描述] 按 images 顺序编号，供 renderMd() 渲染
export const prepKnowledgeContent = (content, images) => {
  if (!content) return ''
  if (!images.length) return content.replace(/\[图片(?:[：:][^\]]*)?\]/g, '')
  let i = 0
  return content.replace(/\[图片(?:[：:][^\]]*)?\]/g, () => {
    i++
    return i <= images.length ? `[图片${i}]` : '[图片]'
  })
}

// 核心渲染：content(markdown，含 [图片N] 占位) + images(数组) → 安全 HTML
// 产物结构：标题/表格/代码高亮/图文交错(md-img 居中 data-seq)/引用角标(ref-sup)/代码复制按钮(code-copy)
// 事件委托由调用方处理（点击 .code-copy 调 copyCode；.ref-sup/.md-img 按页面语义处理）
// 表格容错：LLM 常在标题/列表项后直接跟表格行（无空行），markdown-it 会把表格行吞进列表/段落变成纯文本。
// 逐行扫描：识别"表头行 + 分隔行(|---|)"表格起点，在其前补空行；分隔行后连续收集表体行。
// 显式区分表头/分隔/表体，避免误伤正常表格。
// 注意：分隔行必须含至少一个 '-' —— [\s:|-]+ 会把"全空单元格表体行"(|  |  |)误判为分隔行，
// 导致表格被拆碎（序号块预览中修订记录表掉行、剩余行渲染成原始竖线文本）。
const isTableRow = l => /^\s*\|.*\|\s*$/.test(l)
const isSepRow = l => /^\s*\|[\s:|-]*-[\s:|-]*\|\s*$/.test(l)
const ensureTableSpacing = text => {
  const lines = text.split('\n')
  const res = []
  let i = 0
  while (i < lines.length) {
    // 表格起点：当前是表格行 且 下一行是分隔行（表头+分隔）
    if (isTableRow(lines[i]) && i + 1 < lines.length && isSepRow(lines[i + 1])) {
      const prev = res.length ? res[res.length - 1] : ''
      if (prev.trim() !== '') res.push('') // 表格前补空行（已有空行则 prev 为空不补）
      res.push(lines[i])                    // 表头行
      res.push(lines[i + 1])                // 分隔行
      i += 2
      while (i < lines.length && isTableRow(lines[i]) && !isSepRow(lines[i])) {
        res.push(lines[i])                  // 表体行（连续表格行）
        i++
      }
      continue
    }
    res.push(lines[i])
    i++
  }
  return res.join('\n')
}

// ==================== 富渲染开关 ====================
// 「在沙盒中运行」要会话上下文（后端 scope = (sessionId, uid)），所以**默认不开**、由问答页显式传
// runnable:true 开。默认关而不是全局开+其它页面关：新增消费方忘了传参时最坏结果是没有按钮，
// 反过来则是每个新页面都挂一个点了必报错的按钮。
// 「预览」同口径默认不开，只有回答正文（AnswerBody）传 preview:true：点它等于在我们这个域上执行这段
// 代码，而知识块原文/技能正文里的 html 围栏是**别人上传的内容**，不是写给当前这个看的人的。
// 图表（Mermaid）无状态、纯排版，任何页面都开。
const RUNNABLE_DEFAULT = false
const PREVIEW_DEFAULT = false

// 渲染缓存（LRU）：renderMd 是纯函数，但模板里直接 v-html="renderMd(...)" 调用——
// 任何响应式状态变化都会让 v-for 全列表重新跑完整管线（markdown-it + DOMPurify + TreeWalker +
// DOM 后处理），消息越多越卡。按输入 key 缓存后，已渲染消息零成本复用；流式段的 content
// 每次变化必然 miss，其渲染频率由调用方的节流控制（本缓存不管流式）。
const RENDER_CACHE = new Map()      // key → html；Map 保持插入序，命中即重插实现 LRU
const RENDER_CACHE_MAX = 200
const imagesKeyOf = imgs => (imgs && imgs.length ? imgs.join('\u0001') : '')

export const renderMd = (t, images = [], opts = {}) => {
  if (!t) return ''
  const runnable = opts.runnable === undefined ? RUNNABLE_DEFAULT : !!opts.runnable
  const preview = opts.preview === undefined ? PREVIEW_DEFAULT : !!opts.preview
  const literal = !!opts.literal
  // key 必须带上这几个开关：同一段文本在两个页面可能一个挂按钮一个不挂，共用缓存条目就会串按钮
  const key = t + '\u0000' + imagesKeyOf(images) + '\u0000' + (runnable ? 'r1' : 'r0') + (preview ? 'p1' : 'p0') + (literal ? 'L1' : 'L0')
  const cached = RENDER_CACHE.get(key)
  if (cached !== undefined) {
    RENDER_CACHE.delete(key)
    RENDER_CACHE.set(key, cached)
    return cached
  }
  const html = renderMdInner(t, images, runnable, preview, literal)
  RENDER_CACHE.set(key, html)
  if (RENDER_CACHE.size > RENDER_CACHE_MAX) {
    RENDER_CACHE.delete(RENDER_CACHE.keys().next().value)
  }
  return html
}

// 图片标记（与 renderMdInner ① 同语法）：[图片N] / [图片N：描述]
const IMG_MARK_SRC = '\\[图片\\s*\\d+(?:[：:][^\\]]*)?\\]'
// 只含图片标记的括注：「（[图片1]）」「（[图片2]～[图片3]）」。
// 括号里一旦出现汉字就整体不匹配——拆了会剩半个括号。
const IMG_ONLY_PAREN = new RegExp(
  `[(（][ \\t\\u3000，。、；：！？～~/.／/]*(?:${IMG_MARK_SRC})`
  + `(?:[ \\t\\u3000，。、；：！？～~/.／/]*(?:${IMG_MARK_SRC}))*`
  + `[ \\t\\u3000，。、；：！？～~/.／/]*[)）]`, 'g')
const IMG_MARK_ALL = new RegExp(IMG_MARK_SRC, 'g')

/** ① 预处理 + ② 表格容错 + ③ 尾部孤立竖线：纯文本改写，单独成函数便于读 */
function preprocessMd(t, literal) {
  // literal：整段**原样**排版，不做任何标记替换（图片占位、引用角标都不碰）。
  // 给「用户提问」用：提问里的 [图片N] / [N] 是用户手打的字，替换掉会改他的原文
  // （而且 [图片N] 那条正则会连它后面的空格一起吞，看着像自己少打了一个空格）。
  // 正文（回答）永远不走这条路——那里的标记是模型写的，本来就该渲染成图与角标。
  let pre = t
  if (!literal) {
    // 先拆纯括注：⑤ 会把图片换成整块居中的 div，div 截断 <p>/<li> 后模型写的「（[图片1]）」
    // 就变成挂在图上下的两个孤立括号（浏览器解析时连行内文字都会被拆开）
    pre = pre.replace(IMG_ONLY_PAREN, m => (m.match(IMG_MARK_ALL) || []).join(' '))
    pre = pre.replace(/\[图片\s*(\d+)(?:[：:][^\]]*)?\][，。、；：！？ \u3000]*/g, '![img](__AI_IMG_$1__)')
  }
  pre = ensureTableSpacing(pre)
  return pre.replace(/\n\s*\|\s*$/g, '')
}

/** ⑤ DOM 后处理：图片占位 → 真实 src；[N] → 引用角标；代码块动作按钮 */
function postProcess(box, images, { literal, runnable, preview }) {
  // 图片：占位 → 真实 src + 居中 + data-seq；图片缺失保留原文 [图片N]
  box.querySelectorAll('img[src^="__AI_IMG_"]').forEach(img => {
    const m = (img.getAttribute('src') || '').match(/^__AI_IMG_(\d+)__$/)
    const n = m ? m[1] : ''
    const u = images[Number(n) - 1]
    if (!u) { img.replaceWith(document.createTextNode(`[图片${n}]`)); return }
    const wrap = document.createElement('div')
    wrap.style.textAlign = 'center'
    const real = document.createElement('img')
    real.className = 'md-img'
    real.src = resolveImg(u)
    real.alt = '文档图片'
    real.onerror = onImgError
    real.dataset.seq = n
    wrap.appendChild(real)
    img.replaceWith(wrap)
  })
  // 历史里的图片一律延迟加载：长会话里图文交错的配图全量拉会一次吃掉几 MB，手机上这正是最贵的一笔。
  // 视口内的浏览器本来就会立刻取，
  // 视口外的等滚到跟前——滚动位置由 Chrome 的 scroll anchoring 兜住，不会跳。
  box.querySelectorAll('img').forEach(img => { img.loading = 'lazy'; img.decoding = 'async' })
  // 引用角标：[N] → sup（TreeWalker 跳过 pre/code/a，防误伤代码块/链接内的 [1]）
  // literal 模式整段跳过：提问里的 [1] 是用户打的字，不是引用角标
  if (!literal) markRefSup(box)
  // 代码块动作按钮：只生成 HTML 结构（事件统一由调用方委托，避免 innerHTML 序列化丢失事件）。
  // 有语言标注的围栏把「运行 / 预览 / 复制」并排挂进标题栏右侧，复制固定在最右——动作都挤在
  // 代码区右上角两行里，既对不齐也认不出谁是谁；复制钉在同一个角才谈得上肌肉记忆。
  box.querySelectorAll('.md-code[data-md-code]').forEach(codeBox => {
    const lang = (codeBox.dataset.lang || '').toLowerCase()
    const head = codeBox.querySelector('.md-code-head')
    if (!lang) {
      // 无语言标注不留空标题栏（md-bare 让 CSS 把 pre 的圆角还回去）。复制按钮挂外框而非 pre 内：
      // pre 自身是滚动容器，挂进去一往下滚按钮就跟着滚走
      head.remove()
      codeBox.classList.add('md-bare')
      codeBox.appendChild(actBtn('code-copy', '复制', COPY_SVG))
      return
    }
    // 按 data-lang 挂「在沙盒中运行」/「预览」（后端 SandboxController.LANGS 同口径）
    if (runnable && RUNNABLE_LANGS.has(lang)) head.appendChild(actBtn('md-act-run', '在云端沙盒中运行（不影响本机）', RUN_ICON, '运行'))
    if (preview && PREVIEW_LANGS.has(lang)) head.appendChild(actBtn('md-act-preview', '预览', PREVIEW_ICON))
    head.appendChild(actBtn('code-copy', '复制', COPY_SVG))
  })
  // 围栏之外的 pre（Mermaid 源码折叠区）没有标题栏可挂，仍在代码右上浮一个
  box.querySelectorAll('pre').forEach(pre => {
    if (!pre.closest('.md-code')) pre.appendChild(actBtn('code-copy', '复制', COPY_SVG))
  })
}

/** 引用角标：[N] → sup，跳过代码块与链接内的方括号 */
function markRefSup(box) {
  const walker = document.createTreeWalker(box, NodeFilter.SHOW_TEXT)
  const targets = []
  while (walker.nextNode()) {
    const node = walker.currentNode
    if (node.nodeValue && /\[\d+\]/.test(node.nodeValue) && !node.parentElement.closest('pre,code,a')) targets.push(node)
  }
  for (const node of targets) {
    const frag = document.createDocumentFragment()
    node.nodeValue.split(/(\[\d+\])/).forEach(part => {
      const m = part.match(/^\[(\d+)\]$/)
      if (m) {
        const sup = document.createElement('sup')
        sup.className = 'ref-sup'
        sup.dataset.ref = m[1]
        sup.textContent = part
        frag.appendChild(sup)
      } else if (part) {
        frag.appendChild(document.createTextNode(part))
      }
    })
    node.parentNode.replaceChild(frag, node)
  }
}

const renderMdInner = (t, images = [], runnable = RUNNABLE_DEFAULT, preview = PREVIEW_DEFAULT, literal = false) => {
  const pre = preprocessMd(t, literal)
  // ④ 渲染 + 消毒（放行内部图片占位前缀 __AI_IMG_，否则 DOMPurify 会剥掉其 src 导致图片丢失）
  // ADD_URI_SAFE_ATTR：DOMPurify 对白名单内属性的"值"也统一走 ALLOWED_URI_REGEXP 校验
  // （URI_SAFE_ATTRIBUTES 默认不含数值型属性）。上面的严格 URI 正则只认 __AI_IMG_、/manual/ 随包插图与 http/data，
  // start="6"/colspan 等纯数字值会被当非法 URI 剥掉 → 列表被图片打断后每段从 1 重排、合并单元格丢失。
  // 这些属性值天然不是 URI，走官方扩展点跳过 URI 校验（base 合并默认列表，不影响其它安全检查）。
  // /manual/：手册正文里随包分发的插图（web/public/manual/*），只放行这一个站内目录，不开任意相对路径。
  const html = DOMPurify.sanitize(md.render(pre, { headingSeq: 0 }), {
    ALLOWED_URI_REGEXP: /^(?:__AI_IMG_|\/manual\/|https?:|data:image\/|mailto:|tel:)/i,
    ADD_URI_SAFE_ATTR: ['start', 'colspan', 'rowspan', 'span']
  })
  // ⑤ DOM 后处理（sanitize 之后新建元素不受白名单限制）
  const box = document.createElement('div')
  box.innerHTML = html
  postProcess(box, images, { literal, runnable, preview })
  return box.innerHTML
}
