// @ts-check
// 展开回答头上的「过程」后，把正文顶部的过程块滚到吸顶回答头下方。
// 按钮停在吸顶头里、内容却在正文顶端——长回答滚到中段时点「过程」，展开的块在屏幕上方，
// 得手动往上翻才看得见。这里把「让出多少顶距 / 找哪个滚动容器」做成可单测的纯口径，
// DOM 读写留在组件里。

/**
 * 吸顶回答头在滚动口顶端占掉的高度：容器上内边距 + 头高 + 呼吸留白。
 * 与 AnswerOutline 的 stickyInset 同一口径——头贴在滚动容器 padding 之下，不是滚动口边框顶端；
 * 写死一个数会比实际小，滚过去过程中仍被头压住半行。
 * @param {number} padTop 滚动容器的 padding-top
 * @param {number} headHeight 吸顶头高度
 * @param {number} [gap] 头与内容之间的留白，默认 12px
 * @returns {string} scroll-margin-top 的 CSS 值
 */
export const revealMargin = (padTop, headHeight, gap = 12) =>
  Math.round((padTop || 0) + (headHeight || 0) + gap) + 'px'

/**
 * 从吸顶头往上找它所在的最近滚动容器（overflow auto/scroll 且实际可滚）。
 * @param {Element} el 起点元素（吸顶回答头）
 * @param {(el: Element) => CSSStyleDeclaration} [styleOf] 取计算样式，测试注入
 * @returns {Element | null}
 */
export const scrollerOf = (el, styleOf = e => getComputedStyle(e)) => {
  for (let p = el.parentElement; p; p = p.parentElement) {
    const oy = styleOf(p).overflowY
    if ((oy === 'auto' || oy === 'scroll') && p.scrollHeight > p.clientHeight) return p
  }
  return null
}
