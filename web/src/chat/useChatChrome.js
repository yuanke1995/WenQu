// @ts-check
// 聊天页外壳：右栏开合、深度思考/滚动/浮层/来源联动四组 hook 的接线、
// 输入框 chip、反馈、Esc 停止、全局键盘与窗口监听、粘贴与附件入口。
// 纯判据在 chatChrome.js；引擎值、动作、DOM 与现成 hook 全部由 ctx 注入。
import { ref, reactive, computed, watch, nextTick, getCurrentInstance, onMounted, onUnmounted } from 'vue'
import { GOAL_KEY, OVERLAY_ROOT_CLASSES, MENTION_TIP,
         fileKeyOf, imgKeyOf, menKeyOf, skillKeyOf, histKeyOf,
         questionForIndex, processMsgOf, composerPlaceholderOf, anchorQOf, anchorAOf,
         panelOpenOf, panelStoredOf, hitsOverlayPath, inPanelPath, globalKeydownIntent,
         desiredChipKeys, chipDescriptorOf, prunedChipKeys } from './chatChrome.js'
import { buildQaAnchors } from './chatAnchors.js'
import { buildSessionPlans } from './planPanel.js'
import { planStepCount } from './plan.js'
import { MAX_FILES } from './intake.js'
import { useThinkPanel as _useThinkPanel } from './useThinkPanel.js'
import { useChatScroll as _useChatScroll } from './useChatScroll.js'
import { useChatPanels as _useChatPanels } from './useChatPanels.js'
import { useSourceFocus as _useSourceFocus } from './useSourceFocus.js'

const DISCLAIMER_TEXT = `
### 一、内容生成方式

本系统的回答由人工智能模型基于知识库检索结果**自动生成**，仅供学习与工作参考，不构成任何形式的专业建议（包括但不限于法律、医疗、财务、投资建议），亦不代表系统开发方与运营方的官方立场。

### 二、准确性不作保证

AI 生成内容可能存在**错误、遗漏、过时或与实际情况不符**之处。知识库内容可能更新滞后，回答引用的资料版本可能与最新版本存在差异。重要信息（如操作规范、数据口径、流程要求、审批条件等）请以**官方文档、正式通知或相关业务部门的确认为准**。

### 三、引用来源说明

回答中标注的引用来源仅用于帮助定位参考资料。受文档分块与摘要机制影响，展示的片段可能与原文存在出入，完整含义请以知识块原文及原始文档为准。

### 四、使用限制

请勿仅依赖本系统的回答做出对个人或组织有重大影响的决策。因使用或依赖本系统内容而产生的任何直接或间接损失，系统提供方不承担责任。请遵守信息安全相关规定，**不要在提问中输入密码、密钥、客户隐私等敏感信息**。

### 五、反馈与改进

如发现回答有误或内容不当，可通过回答下方的反馈按钮告知我们，帮助我们持续改进。`

const resolveHooks = ctx => ({
  useThinkPanel: ctx.useThinkPanel || _useThinkPanel,
  useChatScroll: ctx.useChatScroll || _useChatScroll,
  useChatPanels: ctx.useChatPanels || _useChatPanels,
  useSourceFocus: ctx.useSourceFocus || _useSourceFocus
})

const createDomEnv = ctx => {
  const win = ctx.win || (typeof window !== 'undefined' ? window
    : { innerWidth: 0, innerHeight: 0, addEventListener () {}, removeEventListener () {} })
  const doc = ctx.doc || (typeof document !== 'undefined' ? document
    : { documentElement: { style: { getPropertyValue: () => '', setProperty: () => {} } },
        activeElement: null, querySelector: () => null,
        addEventListener () {}, removeEventListener () {} })
  const storage = ctx.storage || (typeof localStorage !== 'undefined' ? localStorage
    : { getItem: () => null, setItem: () => {} })
  const schedule = ctx.setTimeout || setTimeout
  const cancel = ctx.clearTimeout || clearTimeout
  return { win, doc, storage, schedule, cancel }
}

const createValueTools = (ctx, env) => {
  const isRef = v => !!v && typeof v === 'object' && 'value' in v
  const read = v => isRef(v) ? v.value : (typeof v === 'function' ? v() : v)
  const write = (v, next) => { if (isRef(v)) v.value = next }
  // 只读引擎值允许 getter 或 ref；watch 源两种形状都能直接用。
  const asRef = (v, fallback) => isRef(v) ? v
    : (typeof v === 'function' ? computed(v) : ref(v === undefined ? fallback : v))
  const asSource = v => isRef(v) ? v : (typeof v === 'function' ? v : ref(v))
  // 提示入口：优先取带分级方法的对象；ctx 只给一个函数时四级共用它。
  const rawNotify = ctx.message || ctx.notify
  const notify = typeof rawNotify === 'function'
    ? { warning: rawNotify, info: rawNotify, success: rawNotify, error: rawNotify }
    : (rawNotify || { warning: () => {}, info: () => {}, success: () => {}, error: () => {} })
  const submitFeedback = (...a) => {
    const fn = ctx.apiSubmitFeedback || (ctx.api && ctx.api.submitFeedback)
    return fn ? fn(...a) : Promise.resolve({ success: false, msg: '提交失败' })
  }
  const oneLine = ctx.oneLine || ((s, n) => String(s || '').replace(/\s+/g, ' ').slice(0, n))
  const maxFiles = read(ctx.MAX_FILES) ?? MAX_FILES
  const viewport = () => ({ w: env.win.innerWidth || 0, h: env.win.innerHeight || 0 })
  const styleOf = ctx.styleOf || (typeof getComputedStyle === 'function'
    ? (el => getComputedStyle(el)) : (() => ({ paddingTop: '0px' })))
  return { isRef, read, write, asRef, asSource, notify, submitFeedback, oneLine, maxFiles, viewport, styleOf }
}

const createBaseState = (ctx, env, tools) => {
  const { read, write, isRef } = tools
  const router = ctx.router
  const route = ctx.route

  // 目标模式是否已上膛（还没发出去）：靠输入框里那颗 chip 表示，× 退出。
  // ctx 给了 ref 就共用同一份状态，否则本 composable 自持一份。
  const goalArmed = isRef(ctx.goalArmed) ? ctx.goalArmed : ref(!!read(ctx.goalArmed))
  const goalStarting = isRef(ctx.goalStarting) ? ctx.goalStarting : ref(!!read(ctx.goalStarting))

  // 输入框 DOM ref 由布局层持有并共享：命令面板要在同一份元素上取光标位置。
  const composerRef = ctx.composerRef || ref(null)
  const inlineKeys = ref([])
  const box = ref(null)

  const clusterIconOf = seg => {
    const icons = ctx.CLUSTER_ICONS || {}
    const kind = ctx.clusterHeadKind ? ctx.clusterHeadKind(seg) : ''
    return icons[kind] || ctx.BulbOutlined
  }
  const questionFor = i => questionForIndex(read(ctx.messages), i)

  const goManageAgents = () => {
    write(ctx.agentPickerOpen, false)
    router?.push('/agents')
  }

  const panelStoredRaw = (() => { try { return env.storage.getItem('app_panel') } catch (e) { return null } })()
  const panelStored = ref(panelStoredOf(panelStoredRaw, env.win.innerWidth || 0))
  const panelOpen = computed(() => panelOpenOf(!!read(ctx.isNarrow), panelStored.value))
  const mPanelOpen = ref(false)
  const setPanelOpen = v => {
    if (read(ctx.isNarrow)) { mPanelOpen.value = !!v; return }
    panelStored.value = !!v
    try { env.storage.setItem('app_panel', panelStored.value ? '1' : '0') } catch (e) { /* 忽略：本次会话内仍然可用 */ }
  }
  const togglePanel = () => {
    if (read(ctx.isNarrow)) { mPanelOpen.value = !mPanelOpen.value; return }
    setPanelOpen(!panelStored.value)
  }

  const processMsg = computed(() => processMsgOf(read(ctx.messages)))
  const qaAnchors = computed(() => (ctx.buildQaAnchors || buildQaAnchors)(read(ctx.messages) || []))
  const anchorQ = a => anchorQOf(a, tools.oneLine)
  const anchorA = a => anchorAOf(a, tools.oneLine)
  const sessionPlans = computed(() => (ctx.buildSessionPlans || buildSessionPlans)(
    read(ctx.messages) || [], ctx.planStepCount || planStepCount))

  return {
    router, route, goalArmed, goalStarting, composerRef, inlineKeys, box,
    clusterIconOf, questionFor, goManageAgents,
    panelStoredRaw, panelStored, panelOpen, mPanelOpen, togglePanel, setPanelOpen,
    processMsg, qaAnchors, anchorQ, anchorA, sessionPlans
  }
}

const createPanelHooks = (ctx, env, tools, base, hooksImpl) => {
  const { asRef } = tools
  const { read } = tools
  const { box, qaAnchors } = base
  const {
    thinkHoverRef, thinkPanelPos, thinkPanelEl, mThinkOpen, thinkHoverModel, thinkPanelVisible,
    toggleThinkSheet, onDocPointerDown, thinkPanelCaps, thinkPanelLevelOptions, thinkPanelCurrentLevel,
    thinkPanelStrengthText, thinkPanelFoot, pillLevelRef, pillLevelBadge, pillLevelTitle, thinkPanelCtxText,
    onModelOptionHover, scheduleThinkHide, onThinkPanelEnter, onThinkPanelLeave, onModelSelectOpenChange,
    hideThinkPanel
  } = hooksImpl.useThinkPanel({
    isCoarse: asRef(ctx.isCoarse, false),
    effectiveModel: asRef(ctx.effectiveModel, ''),
    currentOverrideModel: asRef(ctx.currentOverrideModel, ''),
    modelIndex: asRef(ctx.modelIndex, {}),
    thinkCapsOf: ctx.thinkCapsOf || (() => ({ visible: false, locked: false })),
    levelOptionsOf: ctx.levelOptionsOf || (() => []),
    currentLevelOf: ctx.currentLevelOf || (() => ''),
    deepOnOf: ctx.deepOnOf || (() => false),
    fmtWindow: ctx.fmtWindow || (() => ''),
    viewport: tools.viewport, schedule: env.schedule, cancel: env.cancel
  })

  const {
    stickToBottom, tailSpacer, onMessagesScroll, scroll, scrollForce, updateTailSpacer,
    railVis, railHoverIdx, railPopStyle, railHoverAnchor, showAnchor, gotoAnchor, railActiveIdx, updateRailActive
  } = hooksImpl.useChatScroll({
    box,
    messagesOf: () => read(ctx.messages),
    qaAnchorsOf: () => qaAnchors.value,
    styleOf: tools.styleOf
  })

  const {
    eventsOpen, eventsTurn, eventsMsg, eventsQuestion, eventsTitle, openEvents,
    srcOpenOf, toggleSrc, ctxCapOpen, ctxCapPos, ctxCapEl,
    showCtxCap, hideCtxCap, onCtxCapEnter, onCtxCapLeave
  } = hooksImpl.useChatPanels({ viewport: tools.viewport, schedule: env.schedule, cancel: env.cancel })

  const { hoverSource, unhoverSource, locateSource, jumpToPlanRow } = hooksImpl.useSourceFocus({
    hoveredRef: asRef(ctx.hoveredRef, null),
    doc: env.doc, schedule: env.schedule,
    messagesOf: () => read(ctx.messages),
    lastAiOf: () => read(ctx.lastAi)
  })

  return {
    thinkHoverRef, thinkPanelPos, thinkPanelEl, mThinkOpen, thinkHoverModel, thinkPanelVisible,
    toggleThinkSheet, onDocPointerDown, thinkPanelCaps, thinkPanelLevelOptions, thinkPanelCurrentLevel,
    thinkPanelStrengthText, thinkPanelFoot, pillLevelRef, pillLevelBadge, pillLevelTitle, thinkPanelCtxText,
    onModelOptionHover, scheduleThinkHide, onThinkPanelEnter, onThinkPanelLeave, onModelSelectOpenChange,
    hideThinkPanel,
    stickToBottom, tailSpacer, onMessagesScroll, scroll, scrollForce, updateTailSpacer,
    railVis, railHoverIdx, railPopStyle, railHoverAnchor, showAnchor, gotoAnchor, railActiveIdx, updateRailActive,
    eventsOpen, eventsTurn, eventsMsg, eventsQuestion, eventsTitle, openEvents,
    srcOpenOf, toggleSrc, ctxCapOpen, ctxCapPos, ctxCapEl, showCtxCap, hideCtxCap, onCtxCapEnter, onCtxCapLeave,
    hoverSource, unhoverSource, locateSource, jumpToPlanRow
  }
}

const createOverlayActions = (ctx, env, tools, base, hooks) => {
  const { read, notify, submitFeedback } = tools
  const { doc, schedule, cancel } = env
  const { box } = base

  const jumpToPlan = mi => hooks.jumpToPlanRow(mi)
  const openPlanFromRail = p => {
    const m = (read(ctx.messages) || [])[p.mi]
    if (!m || !m.planCard) return
    ctx.openPlanViewer?.(m, p.mi)
  }

  const focusSpawn = ({ run, msg }) => {
    const t = run && run.t
    if (!t) return
    ctx.openDispatchCard?.(msg, t)
    const anchor = ctx.spawnAnchorOf ? ctx.spawnAnchorOf(t) : t
    // 人是奔着那张卡去的：先解开贴底，别让随后的流式帧把视口又拽回底部
    hooks.stickToBottom.value = false
    // 四层折叠是刚改的状态，卡片要等这一拍渲染完才在 DOM 里；同步查会查空、白点一下
    nextTick(() => {
      const el = box.value && box.value.querySelector('[data-spawn="' + anchor + '"]')
      if (el) el.scrollIntoView({ block: 'center', behavior: 'smooth' })
    })
  }
  const focusHitl = kind => {
    if (kind === 'approval') {
      const el = box.value && box.value.querySelector('[data-approval-card]')
      if (el) el.scrollIntoView({ block: 'center', behavior: 'smooth' })
      return
    }
    const panel = doc.querySelector('.askp-box, .planp-box')
    if (!panel) return
    panel.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
    const first = panel.querySelector('.askp-opt:not([disabled]), .planp-opt:not([disabled])')
    if (first) first.focus()
  }
  // 通知深链落到审批卡：滚到那一张并闪一圈，不新增常驻 UI。
  const revealApprovalCard = id => {
    nextTick(() => {
      const key = String(id || '')
      const cssLib = ctx.CSS || (typeof CSS !== 'undefined' ? CSS : null)
      const safe = (cssLib && cssLib.escape) ? cssLib.escape(key) : key
      const el = box.value && box.value.querySelector('[data-approval-id="' + safe + '"]')
      if (!el) return
      el.scrollIntoView({ block: 'center', behavior: 'smooth' })
      el.classList.remove('flash')
      void el.offsetWidth
      el.classList.add('flash')
      schedule(() => el.classList.remove('flash'), 1800)
    })
  }

  const disclaimerVisible = ref(false)

  const feedbackVisible = ref(false)
  const feedbackSubmitting = ref(false)
  const feedbackText = ref('')
  const feedbackTarget = ref(null)
  const openFeedback = (m, rating) => {
    if (m.fb != null && m.fb !== rating) {
      notify.warning(`已评价为「${m.fb === 1 ? '有帮助' : '没帮助'}」，同一回答只能选择一项`)
      return
    }
    feedbackTarget.value = { msg: m, rating }
    feedbackText.value = ''
    feedbackVisible.value = true
  }
  const doSubmitFeedback = async () => {
    const t = feedbackTarget.value
    if (!t || !t.msg.messageId) { notify.warning('该回答不可反馈'); return }
    feedbackSubmitting.value = true
    try {
      const r = await submitFeedback(t.msg.messageId, t.rating, feedbackText.value.trim())
      if (r.success) { t.msg.fb = t.rating; notify.success('感谢反馈'); feedbackVisible.value = false }
      else notify.error(r.msg || '提交失败')
    } catch (e) { notify.error(e.message || '提交失败') }
    finally { feedbackSubmitting.value = false }
  }

  // 生成中按第一次 Esc 只上膛，2s 内再按才真正停止，超时自动回落。
  const escArmed = ref(false)
  let escArmTimer = null
  const armEsc = () => {
    escArmed.value = true
    cancel(escArmTimer)
    escArmTimer = schedule(() => { escArmed.value = false }, 2000)
  }
  const disarmEsc = () => {
    escArmed.value = false
    cancel(escArmTimer)
  }
  const stopNow = () => { disarmEsc(); ctx.stop?.() }
  const cancelEscTimer = () => cancel(escArmTimer)

  return {
    jumpToPlan, openPlanFromRail, focusSpawn, focusHitl, revealApprovalCard,
    disclaimerVisible,
    feedbackVisible, feedbackSubmitting, feedbackText, feedbackTarget, openFeedback, doSubmitFeedback,
    escArmed, escArmTimer, armEsc, disarmEsc, stopNow, cancelEscTimer
  }
}

const restoreMentionNode = (el, ctx) => {
  const type = el.getAttribute('data-wenqu-mtype')
  const id = el.getAttribute('data-wenqu-id')
  const name = el.getAttribute('data-wenqu-name')
  if (type && id && !ctx.isMentioned?.(type, id)) {
    ctx.toggleMention?.(type, { id, name, fileName: name })
    return true
  }
  return false
}

const restoreSkillNode = (el, ctx, read) => {
  const name = el.getAttribute('data-wenqu-name')
  if (name && !(read(ctx.pickedSkills) || []).includes(name)) {
    ctx.toggleSkill?.(name)
    return true
  }
  return false
}

const restoreHistNode = (el, ctx, read) => {
  const id = el.getAttribute('data-wenqu-id')
  const hit = id && (read(ctx.histPool) || []).find(m => String(m.messageId) === String(id))
  if (hit && !ctx.isHistPicked?.(hit.messageId)) {
    ctx.toggleHistoryRef?.(hit)
    return true
  }
  return false
}

const restoreChipNode = (el, k, ctx, read) => {
  switch (k) {
    case 'file':
      return !!ctx.attachUploaded?.({
        name: el.getAttribute('data-wenqu-name'), mime: el.getAttribute('data-wenqu-mime'),
        size: Number(el.getAttribute('data-wenqu-size') || 0), fileId: el.getAttribute('data-wenqu-file-id')
      })
    case 'img':
      return !!ctx.attachImage?.(el.getAttribute('data-wenqu-dataurl'))
    case 'mention': return restoreMentionNode(el, ctx)
    case 'skill': return restoreSkillNode(el, ctx, read)
    case 'hist': return restoreHistNode(el, ctx, read)
    default: return false
  }
}

const createWenquChipsRestore = (ctx, tools) => {
  const { read } = tools
  // 粘回自己复制出去的一轮：只认 data-wenqu-* 属性，正文仍取 text/plain。
  return html => {
    const Parser = ctx.DOMParser || (typeof DOMParser !== 'undefined' ? DOMParser : null)
    if (!Parser) return false
    let pasted = null
    try { pasted = new Parser().parseFromString(html, 'text/html') } catch (e) { return false }
    const nodes = Array.from(pasted.querySelectorAll('[data-wenqu-kind]'))
    if (!nodes.length) return false
    let n = 0
    for (const el of nodes) {
      const k = el.getAttribute('data-wenqu-kind')
      if (restoreChipNode(el, k, ctx, read)) n++
    }
    return n > 0
  }
}

const createInputActions = (ctx, deps) => {
  const { env, tools, base, hooks, actions, restoreWenquChips } = deps
  const { read, write, notify, maxFiles } = tools
  const { doc, schedule } = env
  const { composerRef, box, goalArmed } = base

  const composerPlaceholder = computed(() => composerPlaceholderOf({
    loading: !!read(ctx.loading),
    goalTurnStreaming: !!read(ctx.goalTurnStreaming),
    isNarrow: !!read(ctx.isNarrow),
    goalArmed: goalArmed.value,
    hasSessionGoal: !!read(ctx.sessionGoal)
  }))
  const composerFocused = () => {
    const el = composerRef.value && composerRef.value.rootEl
    return !!(el && (doc.activeElement === el || el.contains?.(doc.activeElement)))
  }
  const onGlobalKeydown = e => {
    const intent = globalKeydownIntent(e, {
      loading: !!read(ctx.loading),
      previewOpen: !!read(ctx.previewUrl),
      escArmed: actions.escArmed.value,
      composerFocused: composerFocused(),
      hasText: !!read(ctx.text)
    })
    if (intent === 'stop') actions.stopNow()
    else if (intent === 'arm') actions.armEsc()
    else if (intent === 'clear') write(ctx.text, '')
    else if (intent === 'blur') doc.activeElement?.blur?.()
  }
  const onGlobalPaste = e => ctx.takePastedFiles?.(e)

  // 消息区滚动条槽宽写入 --chat-sbw，供输入框右内边距补偿；覆盖式滚动条槽宽为 0。
  const syncScrollbarGutter = () => {
    const el = box.value
    if (!el) return
    const gutter = el.offsetWidth - el.clientWidth
    const host = (el.closest && el.closest('.chat2')) || doc.documentElement
    const next = gutter > 0 ? gutter + 'px' : '0px'
    if (host.style.getPropertyValue('--chat-sbw') !== next) host.style.setProperty('--chat-sbw', next)
  }
  const onWindowResize = () => {
    hooks.updateTailSpacer()
    if (hooks.stickToBottom.value) hooks.scroll()
    syncScrollbarGutter()
  }
  const onOrientationChange = () => { schedule(onWindowResize, 120) }

  const focusInput = () => nextTick(() => composerRef.value?.focus())
  const openPreviewFromMsg = (m, index) => {
    const resolve = ctx.resolveImg || (u => u)
    ctx.openImages?.((m.images || []).map(resolve), index || 0)
  }
  const onDropFiles = files => ctx.addFiles?.(files)
  // 编辑区一律拦掉浏览器默认粘贴（外部 HTML 会连样式一起搬进正文），正文这步自己插。
  const onComposerPaste = e => {
    const done = () => e.stopPropagation()
    if (ctx.takePastedFiles?.(e) || ctx.takePastedText?.(e)) return done()
    const cd = e.clipboardData
    const plain = (cd && cd.getData ? cd.getData('text/plain') : '') || ''
    const html = (cd && cd.getData ? cd.getData('text/html') : '') || ''
    if (html.indexOf('data-wenqu-kind') >= 0) restoreWenquChips(html)
    if (plain) composerRef.value?.insertText(plain)
    done()
  }
  const pasteView = reactive({ open: false, name: '', text: '' })
  const openPasteView = a => {
    if (!a) return
    if (!a.text) { notify.info('这条粘贴文本的正文未随历史记录保留，无法回看'); return }
    pasteView.name = a.name
    pasteView.text = a.text
    pasteView.open = true
  }
  const attachInput = ref(null)
  const pickAttachments = () => {
    if ((read(ctx.pendingFiles) || []).length >= maxFiles) {
      notify.warning(`一次最多上传 ${maxFiles} 个附件`)
      return
    }
    attachInput.value?.click()
  }
  // 选完即收面板：面板正盖着输入框上方的附件 chip，收起来让用户看到已加上。
  const onAttachChange = e => {
    const files = Array.from(e.target.files || [])
    e.target.value = ''
    if (!files.length) return
    ctx.addFiles?.(files)
    ctx.closeAddPanel?.()
  }

  // 敲 @ 唤起「+」面板并停在「引用」页；只能逐个关其它面板，避免抹掉触发位置。
  const openMentionPanel = () => {
    write(ctx.slashOpen, false)
    write(ctx.histOpen, false)
    write(ctx.addTarget, 'main')
    write(ctx.addTab, 'ref')
    write(ctx.addOpen, true)
    write(ctx.addHi, 0)
    write(ctx.addFromRoot, false)
    write(ctx.mentionQuery, '')
    ctx.ensureRefCandidates?.()
  }
  const hitsOverlay = path => hitsOverlayPath(path, OVERLAY_ROOT_CLASSES)
  // 点面板/输入区之外关闭；composedPath 含换层前的旧祖先链，用它认面板。
  const onDocClickForMention = e => {
    if (!read(ctx.slashOpen) && !read(ctx.histOpen) && !read(ctx.addOpen)) return
    const path = typeof e.composedPath === 'function' ? e.composedPath() : []
    if (hitsOverlay(path)) return
    if (inPanelPath(path)) return
    ctx.closeAllPanels?.()
  }

  return {
    composerPlaceholder, composerFocused, onGlobalKeydown, onGlobalPaste,
    syncScrollbarGutter, onWindowResize, onOrientationChange,
    focusInput, openPreviewFromMsg, onDropFiles, onComposerPaste,
    pasteView, openPasteView, attachInput, pickAttachments, onAttachChange,
    openMentionPanel, hitsOverlay, onDocClickForMention
  }
}

const createChipActions = (ctx, tools, base, input) => {
  const { read } = tools
  const { composerRef, inlineKeys } = base
  const { focusInput, openPasteView } = input

  const desiredKeys = () => desiredChipKeys({
    goalModeOn: !!read(ctx.goalModeOn),
    goalArmed: base.goalArmed.value,
    hasSessionGoal: !!read(ctx.sessionGoal),
    teamEnabled: !!read(ctx.teamEnabled),
    planModeOn: !!read(ctx.planModeOn),
    files: read(ctx.pendingFiles) || [],
    images: read(ctx.pendingImages) || [],
    mentions: read(ctx.pendingMentions) || [],
    skills: read(ctx.pickedSkills) || [],
    histRefs: read(ctx.pendingHistoryRefs) || []
  })
  const chipOf = key => chipDescriptorOf(key, {
    files: read(ctx.pendingFiles) || [],
    images: read(ctx.pendingImages) || [],
    mentions: read(ctx.pendingMentions) || [],
    skills: read(ctx.pickedSkills) || [],
    histRefs: read(ctx.pendingHistoryRefs) || []
  }, {
    isPastedText: ctx.isPastedText, pasteTitle: ctx.pasteTitle, pasteSub: ctx.pasteSub,
    fmtSize: ctx.fmtSize, histChipLabel: ctx.histChipLabel
  })
  // 只剪「上一次在 DOM 里、这一次不在了」的：程序化新增的条目 DOM 还没同步，全量比会误剪。
  const onKeys = keys => {
    const { removed, goalOff, teamOff, planOff } = prunedChipKeys(keys, inlineKeys.value)
    inlineKeys.value = keys
    if (!removed.length) return
    const gone = new Set(removed)
    const hit = k => gone.has(k)
    const prune = (r, keyOf) => {
      if (tools.isRef(r) && r.value.some(x => hit(keyOf(x)))) r.value = r.value.filter(x => !hit(keyOf(x)))
    }
    prune(ctx.pendingFiles, fileKeyOf)
    prune(ctx.pendingImages, imgKeyOf)
    prune(ctx.pendingMentions, menKeyOf)
    prune(ctx.pendingHistoryRefs, histKeyOf)
    prune(ctx.pickedSkills, skillKeyOf)
    if (goalOff) base.goalArmed.value = false
    if (planOff && read(ctx.planModeOn)) ctx.setPlanMode(false)
    // 团队 chip 被用户删掉才算关闭；状态驱动移除（服务端已关）时 teamEnabled 已是 false，不重复调接口
    if (teamOff && read(ctx.teamEnabled)) ctx.closeTeam?.()
  }
  const syncChips = () => {
    const cp = composerRef.value
    if (!cp) return
    cp.sync(desiredKeys())
    cp.repaint()
    inlineKeys.value = cp.domKeys()
  }
  const onChipClick = key => {
    if (key === GOAL_KEY) { focusInput(); return }
    const d = chipOf(key)
    if (d && d.kind === 'file' && d.paste) {
      openPasteView((read(ctx.pendingFiles) || []).find(x => fileKeyOf(x) === key))
    }
  }

  return { desiredKeys, chipOf, onKeys, syncChips, onChipClick }
}

const createLifecycle = (ctx, deps) => {
  const { env, tools, base, hooks, actions, input, chips } = deps
  const { read, asSource } = tools
  const todoOpen = ref(false)
  const srcCardOpen = ref(true)
  const goalOpen = ref(true)

  // 副作用只在组件 setup 内注册：无实例时不挂全局监听、不排卸载回调。
  const inSetup = !!getCurrentInstance()
  const onMount = inSetup ? onMounted : () => {}
  const onUnmount = inSetup ? onUnmounted : () => {}

  watch(base.qaAnchors, () => nextTick(hooks.updateRailActive), { deep: false })
  watch(() => read(ctx.messages), () => nextTick(() => { hooks.updateTailSpacer(); hooks.scrollForce() }))
  watch([
    asSource(ctx.pendingFiles), asSource(ctx.pendingImages), asSource(ctx.pendingMentions),
    asSource(ctx.pickedSkills), asSource(ctx.pendingHistoryRefs), asSource(ctx.planModeOn),
    asSource(ctx.goalModeOn), asSource(ctx.teamEnabled), base.goalArmed, asSource(ctx.goalBarVisible),
    () => read(ctx.sessionGoal)?.status
  ], chips.syncChips, { deep: true })
  onMount(() => env.doc.addEventListener('click', input.onDocClickForMention))
  onUnmount(() => {
    env.win.removeEventListener('keydown', input.onGlobalKeydown)
    env.win.removeEventListener('paste', input.onGlobalPaste)
    env.win.removeEventListener('resize', input.onWindowResize)
    env.win.removeEventListener('orientationchange', input.onOrientationChange)
    env.doc.removeEventListener('pointerdown', hooks.onDocPointerDown)
    actions.cancelEscTimer()
    ctx.stopTick?.()
  })
  onUnmount(() => env.doc.removeEventListener('click', input.onDocClickForMention))

  return { todoOpen, srcCardOpen, goalOpen }
}

export const useChatChrome = ctx => {
  const env = createDomEnv(ctx)
  const tools = createValueTools(ctx, env)
  const hooksImpl = resolveHooks(ctx)
  const base = createBaseState(ctx, env, tools)
  const hooks = createPanelHooks(ctx, env, tools, base, hooksImpl)
  const actions = createOverlayActions(ctx, env, tools, base, hooks)
  const restoreWenquChips = createWenquChipsRestore(ctx, tools)
  const input = createInputActions(ctx, { env, tools, base, hooks, actions, restoreWenquChips })
  const chips = createChipActions(ctx, tools, base, input)
  const lifecycle = createLifecycle(ctx, { env, tools, base, hooks, actions, input, chips })

  return {
    router: base.router, route: base.route,
    clusterIconOf: base.clusterIconOf, questionFor: base.questionFor,
    goalArmed: base.goalArmed, goalStarting: base.goalStarting, composerRef: base.composerRef,
    inlineKeys: base.inlineKeys, box: base.box,
    thinkHoverRef: hooks.thinkHoverRef, thinkPanelPos: hooks.thinkPanelPos, thinkPanelEl: hooks.thinkPanelEl,
    mThinkOpen: hooks.mThinkOpen, thinkHoverModel: hooks.thinkHoverModel, thinkPanelVisible: hooks.thinkPanelVisible,
    toggleThinkSheet: hooks.toggleThinkSheet, onDocPointerDown: hooks.onDocPointerDown,
    thinkPanelCaps: hooks.thinkPanelCaps, thinkPanelLevelOptions: hooks.thinkPanelLevelOptions,
    thinkPanelCurrentLevel: hooks.thinkPanelCurrentLevel,
    thinkPanelStrengthText: hooks.thinkPanelStrengthText, thinkPanelFoot: hooks.thinkPanelFoot,
    pillLevelRef: hooks.pillLevelRef, pillLevelBadge: hooks.pillLevelBadge, pillLevelTitle: hooks.pillLevelTitle,
    thinkPanelCtxText: hooks.thinkPanelCtxText,
    onModelOptionHover: hooks.onModelOptionHover, scheduleThinkHide: hooks.scheduleThinkHide,
    onThinkPanelEnter: hooks.onThinkPanelEnter, onThinkPanelLeave: hooks.onThinkPanelLeave,
    onModelSelectOpenChange: hooks.onModelSelectOpenChange,
    hideThinkPanel: hooks.hideThinkPanel,
    goManageAgents: base.goManageAgents,
    stickToBottom: hooks.stickToBottom, tailSpacer: hooks.tailSpacer, onMessagesScroll: hooks.onMessagesScroll,
    scroll: hooks.scroll, scrollForce: hooks.scrollForce, updateTailSpacer: hooks.updateTailSpacer,
    railVis: hooks.railVis, railHoverIdx: hooks.railHoverIdx, railPopStyle: hooks.railPopStyle,
    railHoverAnchor: hooks.railHoverAnchor, showAnchor: hooks.showAnchor, gotoAnchor: hooks.gotoAnchor,
    railActiveIdx: hooks.railActiveIdx, updateRailActive: hooks.updateRailActive,
    panelStoredRaw: base.panelStoredRaw, panelStored: base.panelStored, panelOpen: base.panelOpen,
    mPanelOpen: base.mPanelOpen, togglePanel: base.togglePanel, setPanelOpen: base.setPanelOpen, processMsg: base.processMsg,
    focusSpawn: actions.focusSpawn, focusHitl: actions.focusHitl, revealApprovalCard: actions.revealApprovalCard,
    eventsOpen: hooks.eventsOpen, eventsTurn: hooks.eventsTurn, eventsMsg: hooks.eventsMsg,
    eventsQuestion: hooks.eventsQuestion, eventsTitle: hooks.eventsTitle, openEvents: hooks.openEvents,
    srcOpenOf: hooks.srcOpenOf, toggleSrc: hooks.toggleSrc, ctxCapOpen: hooks.ctxCapOpen,
    ctxCapPos: hooks.ctxCapPos, ctxCapEl: hooks.ctxCapEl, showCtxCap: hooks.showCtxCap,
    hideCtxCap: hooks.hideCtxCap, onCtxCapEnter: hooks.onCtxCapEnter, onCtxCapLeave: hooks.onCtxCapLeave,
    sessionPlans: base.sessionPlans, jumpToPlan: actions.jumpToPlan, openPlanFromRail: actions.openPlanFromRail,
    disclaimerVisible: actions.disclaimerVisible, DISCLAIMER_TEXT,
    hoverSource: hooks.hoverSource, unhoverSource: hooks.unhoverSource, locateSource: hooks.locateSource,
    jumpToPlanRow: hooks.jumpToPlanRow,
    feedbackVisible: actions.feedbackVisible, feedbackSubmitting: actions.feedbackSubmitting,
    feedbackText: actions.feedbackText, feedbackTarget: actions.feedbackTarget,
    openFeedback: actions.openFeedback, doSubmitFeedback: actions.doSubmitFeedback,
    escArmed: actions.escArmed, escArmTimer: actions.escArmTimer, armEsc: actions.armEsc,
    disarmEsc: actions.disarmEsc, stopNow: actions.stopNow, composerPlaceholder: input.composerPlaceholder,
    onGlobalKeydown: input.onGlobalKeydown, onGlobalPaste: input.onGlobalPaste,
    syncScrollbarGutter: input.syncScrollbarGutter, onWindowResize: input.onWindowResize,
    onOrientationChange: input.onOrientationChange,
    focusInput: input.focusInput, openPreviewFromMsg: input.openPreviewFromMsg,
    onDropFiles: input.onDropFiles, onComposerPaste: input.onComposerPaste,
    pasteView: input.pasteView, openPasteView: input.openPasteView, attachInput: input.attachInput,
    pickAttachments: input.pickAttachments, onAttachChange: input.onAttachChange,
    openMentionPanel: input.openMentionPanel, OVERLAY_ROOT_CLASSES,
    hitsOverlay: input.hitsOverlay, onDocClickForMention: input.onDocClickForMention,
    qaAnchors: base.qaAnchors, anchorQ: base.anchorQ, anchorA: base.anchorA,
    GOAL_KEY, fileKeyOf, imgKeyOf, menKeyOf, skillKeyOf, histKeyOf, MENTION_TIP,
    desiredKeys: chips.desiredKeys, chipOf: chips.chipOf, onKeys: chips.onKeys,
    syncChips: chips.syncChips, onChipClick: chips.onChipClick, restoreWenquChips,
    todoOpen: lifecycle.todoOpen, srcCardOpen: lifecycle.srcCardOpen, goalOpen: lifecycle.goalOpen
  }
}
