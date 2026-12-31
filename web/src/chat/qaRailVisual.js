// @ts-check
// 左侧问题锚点轨的刻度视觉（对齐 ZCode ConversationTurnNavigator 的「山峰」交互）：
// 悬浮某条刻度时，近邻按距离依次变大变亮（峰 → 近 → 中 → 静），离开后只点亮当前滚动所在轮。
// 纯函数：索引与状态进、内联样式出，便于在无 DOM 的单测里固定视觉口径。

/** @typedef {{ opacity: number, transform: string, background: string }} QaTickVisual */

/** 焦点色：悬浮/当前轮用正文色；其余用弱文本色 */
export const QA_TICK_FOCUS_BG = 'var(--app-text)'
export const QA_TICK_MUTED_BG = 'var(--app-text3)'

/**
 * @param {{ index: number, focusIdx?: number, activeIdx?: number, loading?: boolean }} opts
 * @returns {QaTickVisual}
 */
export function qaTickVisual ({ index, focusIdx = -1, activeIdx = -1, loading = false }) {
  const focus = Number.isInteger(focusIdx) && focusIdx >= 0
  let colorTone = 'muted'
  let opacity = 0.58
  let scaleX = 1

  if (focus) {
    const distance = Math.abs(index - focusIdx)
    if (distance === 0) { colorTone = 'focus'; opacity = 1; scaleX = 3 }
    else if (distance === 1) { opacity = 0.86; scaleX = 2.55 }
    else if (distance === 2) { opacity = 0.72; scaleX = 1.875 }
    // 正在生成的轮次在别处被指到时仍留一条底线亮度，不整条沉下去
    if (loading) opacity = Math.max(opacity, 0.72)
  } else if (index === activeIdx) {
    colorTone = 'focus'
    opacity = 0.9
  } else if (loading) {
    opacity = 0.72
  }

  return {
    opacity,
    transform: `scaleX(${scaleX})`,
    background: colorTone === 'focus' ? QA_TICK_FOCUS_BG : QA_TICK_MUTED_BG
  }
}
