<template>
  <!-- 一段回答正文。class="md" 与 data-msg-index 都留在这里：
       md.css 靠 .md 命中排版，页面的「右栏来源 ↔ 正文角标」联动靠 data-msg-index 反查 DOM。
       外部传入的 class（如时间线段的 tl-text）由 Vue 的属性透传落到本根元素上，不用另开入口。 -->
  <!-- eslint-disable-next-line vue/no-v-html -- 内容经 sanitize 的受控 Markdown/公告 HTML -->
  <div ref="rootEl" class="md" :data-msg-index="msgIndex >= 0 ? msgIndex : undefined" @click="onClick" @mouseover="onHover" @mouseleave="scheduleCloseRefTip" v-html="html" />
</template>

<script setup>
// ==================== 回答正文（主聊天页 / 分享页共用）====================
// 只负责「把一段 markdown 渲染出来 + 把点击/悬浮交给查看器」。
// 图片、引用角标、代码复制、沙盒运行按钮的**行为**都在 chat/answerViewer.js 与 AnswerViewerHost.vue，
// 所以新增一种正文内交互不必在聊天页和分享页各补一遍。
import { computed, nextTick, ref, watch } from 'vue'
import { renderMd, enhanceDiagrams, reattachCharts } from '../utils/markdown'
import { handleBodyClick, handleBodyHover, scheduleCloseRefTip } from '../chat/answerViewer'

const props = defineProps({
  /** markdown 正文（含 [图片N] 与 [N] 角标占位） */
  content: { type: String, default: '' },
  /** 本轮图片：[图片N] 按下标取第 N 张，缺数组就等于图全成文字占位 */
  images: { type: Array, default: () => [] },
  /** 本轮引用来源：角标点开的就是 sources[n-1] */
  sources: { type: Array, default: () => [] },
  /** 代码块是否给「在云端沙盒运行」按钮：需要会话上下文，故默认关，由页面显式开 */
  runnable: { type: Boolean, default: false },
  /** 沙盒运行所需的会话号（runnable 为真时必传） */
  sessionId: { type: String, default: '' },
  /** 整条消息的序号（-1 = 不参与页面级角标联动） */
  msgIndex: { type: Number, default: -1 },
  /** 正在流式输出：正文每 120ms 刷一帧。echarts 半截 JSON 有截断探测（pending→补全自愈）照画，
   *  mermaid 半截必失败 → enhanceDiagrams 落「接收中」提示、流结束后自动补画（见下方 watch） */
  streaming: { type: Boolean, default: false },
  /**
   * true（默认）：点角标/图片走共用浮层（chat/answerViewer 的来源弹窗与灯箱），悬浮出角标卡。
   * false：一律改为 emit('citation'|'preview') 交给页面自己弹——移动壳用的是底部抽屉与简化
   * 灯箱，触屏也没有 hover 悬浮卡这回事；只读会话分享页刻意不外发知识块原文，同样走这条。
   */
  viewer: { type: Boolean, default: true },
  /**
   * `[N]` 角标是否可交互（悬浮卡 + 点开来源详情）。
   * 只读会话分享页要置 false：那条链接刻意只外发文档名/章节，不外发知识块原文，
   * 点开只能得到一个空弹窗和一句误导说明——不如让角标保持纯上标。
   */
  citations: { type: Boolean, default: true },
  /**
   * 原样排版：不做图片占位与引用角标替换。
   * <p>给「用户提问」用——提问里的 {@code [图片N]} / {@code [N]} 是用户手打的字，
   * 替换掉会改他的原文（{@code [图片N]} 那条正则会连后面的空格一起吞）。
   * 回答正文不要开：那里的标记是模型写的，本来就该渲染成图与角标。
   */
  literal: { type: Boolean, default: false }
})

const emit = defineEmits(['citation', 'preview'])

const rootEl = ref(null)
// preview 写死为真、不做成 prop：这个组件覆盖的就是「回答正文」这一族界面（主聊天页、H5、
// 分享页、子智能体卡、事件面板），而知识块原文/技能正文那些直接调 renderMd 的地方默认不给预览
// ——那儿的 html 围栏是别人上传的内容，不该由看的人点一下就在我们域上跑起来
// 团队唤醒轮的收件箱提示会被模型原样带回正文开头（<system-notification>…</system-notification>）；
// 团队动态已有协作台完整呈现，正文里只保留模型真正的回复，避免聊天区出现原始协议块。
const visibleContent = computed(() => String(props.content || '')
  .replace(/<system-notification>[\s\S]*?<\/system-notification>\s*/g, ''))

const html = computed(() => renderMd(visibleContent.value, props.images,
  { runnable: props.runnable, preview: true, literal: props.literal }))

// citations=false 时按「本轮没有可点的来源」处理：传空数组，角标点击自然落空（不弹空窗）
const sourcesOf = () => (props.citations ? props.sources : [])

const onClick = e => handleBodyClick(e, {
  images: props.images,
  sources: sourcesOf(),
  sessionId: props.sessionId,
  ...(props.viewer ? {} : {
    onCitation: src => emit('citation', src),
    onImages: (urls, index) => emit('preview', urls, index)
  })
})
const onHover = e => { if (props.viewer && props.citations) handleBodyHover(e, props.sources) }

// 图表补画：流式期间**也画**——echarts 半截 JSON 有截断探测兜底（pending 提示、补全自愈），
// 用户能看着图在回答中途长出来；只有 mermaid 因「半截必失败」延迟到流结束（enhanceDiagrams
// 的 streaming 开关内部处理）。流式 content 每 120ms 刷一帧、每帧 v-html 整棵重建（data-done
// 随之丢失 → 已画过的图也会重画），所以流式路径按 300ms 节流；流结束边沿落掉节流立即画最终版。
// 历史消息 streaming 恒 false，直接走立即路径。
const ENHANCE_GAP = 300
let enhanceLast = 0
let enhanceTimer = null
const enhanceNow = async () => {
  enhanceLast = Date.now()
  await nextTick()
  if (rootEl.value) enhanceDiagrams(rootEl.value, { streaming: props.streaming })
    .catch(() => { /* 绘图失败已在容器内就地提示，不外抛 */ })
}
const scheduleEnhance = () => {
  if (enhanceTimer) return   // 已挂着：最迟 enhanceLast+300 必执行，重排只是白忙
  const wait = Math.max(0, enhanceLast + ENHANCE_GAP - Date.now())
  enhanceTimer = setTimeout(() => { enhanceTimer = null; enhanceNow() }, wait)
}
watch([html, () => props.streaming], () => {
  if (props.streaming) { scheduleEnhance(); return }
  // 流结束（或非流式更新）：落掉挂着的流式节流，立即画最终版
  if (enhanceTimer) { clearTimeout(enhanceTimer); enhanceTimer = null }
  enhanceNow()
}, { immediate: true })

// 每帧 v-html 之后、浏览器绘制之前，把画好的 echarts 宿主同步搬回新容器（见 markdown.js 的
// reattachCharts）。补画走 300ms 节流，搬回不能跟着一起等——否则节流那一拍之间图表是离场
// 状态，屏幕上图一闪一闪。post 监视器和 DOM 更新同属一个任务，绘制时图已经在场。
watch(html, () => { if (rootEl.value) reattachCharts(rootEl.value) }, { flush: 'post' })
</script>
