// @ts-check
// Markdown 图片常量（从 utils/markdown.js 抽出）：图片加载兜底占位与 URL 前缀转出。
//
// 抽出理由：这几个符号被十几个组件直接 import（头像、产物卡、分享页），
// 独立成小模块后那些组件不必为「Markdown 渲染管线」付出依赖。

import { resolveMediaUrl as resolveImg } from '../mediaUrl'

// 媒体（文档图片/产物）URL 前缀：解析规则集中在 utils/mediaUrl.js（头像/Logo 等轻量组件共用），
// 这里转出给既有调用方，避免两套前缀逻辑各走各的（开发态漏加 /proxy 就会落到 SPA 回退拿到 index.html）。
export { resolveImg }

// 图片加载兜底：加载失败替换为灰底占位图（签名过期/文件缺失等场景避免裂图）
export const FALLBACK_IMG = 'data:image/svg+xml;utf8,' + encodeURIComponent(
  '<svg xmlns="http://www.w3.org/2000/svg" width="200" height="120"><rect width="100%" height="100%" fill="#f5f5f5"/><text x="50%" y="50%" fill="#999" font-size="14" text-anchor="middle" dominant-baseline="middle">图片加载失败</text></svg>')
export const onImgError = e => { e.target.onerror = null; e.target.src = FALLBACK_IMG }
