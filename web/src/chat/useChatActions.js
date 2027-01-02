// @ts-check
// 会话动作出口：目标模式、插话排序、查找/分享、复制与导出、固化技能、删除与调试。
// 纯判据在 chatActions.js；引擎值、提示、动作与 hooks 由 ctx 注入。
import { ref, reactive, computed, watch, onMounted, onUnmounted, getCurrentInstance, h } from 'vue'
import { parseLocalCommand } from './localCommand.js'
import {
  steerDropTarget, steerExtrasText, hitsNoteText, findQuestion, evalKnowledgeIds,
  moreActionPlan, isSessionShared, solidifyNameValid, solidifySlug as makeSlug,
  seedSolidifyForm, solidifyPayload, searchHotkeyIntent, docEscShouldClose,
  panelNavIntent, panelTriggerChar, projectDebugStages, goalCommandIntent
} from './chatActions.js'

const createGoalEntry = (ctx, notify) => {
  /** 上膛统一出口：开启时收掉计划标记，关闭不涉及冲突。 */
  const armGoal = v => {
    ctx.setGoalArmed(!!v)
    if (v && ctx.planModeOn()) ctx.setPlanMode(false)
  }

  /** 计划模式开关：开启时收掉挂着的目标，保证一轮只有一个模式标记。 */
  const armPlan = v => {
    ctx.setPlanMode(!!v)
    if (v && ctx.goalArmed()) ctx.setGoalArmed(false)
  }

  /** /plan：无参翻转计划模式；带任务则打开计划模式并直接发送这句任务。 */
  const runPlanCommand = args => {
    const task = String(args || '').trim()
    if (!task) { armPlan(!ctx.planModeOn()); return }
    if (ctx.loading()) { notify.info('生成中，请等这轮回答结束后再发送计划任务'); return }
    if (!ctx.planModeOn()) armPlan(true)
    ctx.setText(task)
    ctx.send()
  }

  /** 发送时兜底解析本地斜杠命令（/goal、/plan）与服务端斜杠命令；未命中照常发问。 */
  const inlineSlash = () => {
    const local = parseLocalCommand(ctx.text())
    if (local && local.kind === 'goal') {
      const intent = goalCommandIntent(local.task, ctx.goalModeOn(), ctx.goalArmed())
      if (intent.kind === 'unsupported') { notify.info('这个助手没有开启目标模式'); return true }
      ctx.setText('')
      if (intent.kind === 'start') ctx.startGoalNow(intent.task)
      else armGoal(intent.armed)
      return true
    }
    if (local && local.kind === 'plan') {
      ctx.setText('')
      runPlanCommand(local.task)
      return true
    }
    if (typeof ctx.tryRunInline === 'function' && ctx.tryRunInline(ctx.text())) {
      ctx.setText('')
      return true
    }
    return false
  }

  const sendNow = async () => {
    if (ctx.foreignWorkspace()) {
      notify.warning('这个工作区属于另一台电脑：请在那台电脑上使用（侧栏「这台电脑」可查看当前设备）')
      return
    }
    if (inlineSlash()) { ctx.closeAllPanels(); return }
    if (ctx.goalModeOn() && ctx.goalArmed() && !ctx.sessionGoal() && String(ctx.text() || '').trim()) {
      ctx.setGoalArmed(false)
      if (ctx.planModeOn()) ctx.setPlanMode(false)
      ctx.closeAllPanels()
      const g = await ctx.startGoalNow()
      if (!g) ctx.setGoalArmed(true)
      return
    }
    if (ctx.goalStarting()) return
    ctx.closeAddPanel()
    // 生成中的「发一句」由 sendFlow 自己判定：插话当场送达，不在这里再分两档
    ctx.send()
  }

  return { armGoal, inlineSlash, sendNow, runPlanCommand }
}

const createShare = (ctx, { notify, domWindow }) => {
  const shareVisible = ref(false)
  const {
    loading: shareLoading, info: shareInfo, url: shareUrl,
    load: loadShare, enable: enableShare, disable: stopShare, copyLink: copyShareLink
  } = ctx.useSessionShare({ sessionId: () => ctx.currentSessionId() })
  const shareActive = computed(() => isSessionShared(ctx.sessionStore.list, ctx.currentSessionId()))
  const openShare = async () => {
    if (!ctx.messages().length) { notify.info('当前会话还没有内容可分享'); return }
    shareVisible.value = true
    await loadShare()
  }
  /** 等消息加载完（分享入口来自别的页签时消息区可能还没铺）；用 watch + 超时替代 50ms 轮询 */
  const waitMessagesLoaded = () => new Promise(resolve => {
    if (ctx.messages().length) { resolve(); return }
    let timer = 0
    const stop = watch(() => ctx.messages().length, n => {
      if (!n) return
      stop(); clearTimeout(timer); resolve()
    })
    timer = setTimeout(() => { stop(); resolve() }, 2000)
  })
  const consumeShareOpen = async () => {
    await waitMessagesLoaded()
    await openShare()
  }
  watch(() => ctx.sessionStore.shareOpenTick, () => { if (ctx.route.path === '/chat') consumeShareOpen() })
  const doEnableShare = () => enableShare(false)
  const regenerateShareLink = () => enableShare(true)
  const doDisableShare = () => stopShare()
  const openSharedPage = () => { if (shareUrl.value) domWindow?.open?.(shareUrl.value, '_blank', 'noopener') }

  return {
    shareVisible, shareLoading, shareInfo, shareUrl, loadShare, enableShare, stopShare, copyShareLink,
    shareActive, openShare, consumeShareOpen, doEnableShare, regenerateShareLink, doDisableShare, openSharedPage
  }
}

const createPanelKeyHandlers = (ctx, sendNow) => {
  const onPanelNavKeydown = e => {
    const plan = panelNavIntent(e, {
      addOpen: ctx.addOpen(), addTab: ctx.addTab(), addFromRoot: ctx.addFromRoot(), addHi: ctx.addHi()
    })
    if (!plan) return false
    if (plan.kind === 'move') { e.preventDefault(); ctx.movePanelHi(plan.delta); return true }
    if (plan.kind === 'back') { e.preventDefault(); ctx.backToRoot(); return true }
    if (plan.kind === 'close') { e.preventDefault(); ctx.closeAllPanels(); ctx.focusPanelOwner(); return true }
    if (plan.kind === 'confirmAdd') { e.preventDefault(); ctx.confirmAddHi(plan.hi); return true }
    if (plan.kind === 'confirmHi') {
      if (ctx.confirmPanelHi()) { e.preventDefault(); return true }
      return false
    }
    return false
  }

  const onInputKeydown = e => {
    if (e.isComposing || e.keyCode === 229) return
    if (ctx.slashOpen() || ctx.histOpen() || ctx.addOpen()) {
      // 面板导航可由调用方注入唯一实现；未注入时用本 composable 的等价版本。
      const nav = ctx.onPanelNavKeydown || onPanelNavKeydown
      if (nav(e)) return
    }
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault(); sendNow(); return
    }
    if (e.key === '@' || e.key === '#' || e.key === '/' || e.key === '$') {
      const pos = ctx.composerCaret()
      const before = ctx.text().slice(0, pos)
      const ch = panelTriggerChar(e, before)
      if (ch) {
        ctx.setPanelTrigger(pos, ch)
        if (ch === '@') ctx.openMentionPanel()
        else if (ch === '#') ctx.openHistPanel()
        else if (ch === '$') ctx.openSkillPanel()
        else ctx.openSlashPanel()
      }
    }
  }

  return { onPanelNavKeydown, onInputKeydown }
}

const createSolidify = (ctx, { notify, api }) => {
  const solidifyOpen = ref(false)
  const solidifyBusy = ref(false)
  const solidifyForm = reactive({ name: '', description: '', content: '' })
  const gotoSkillsPage = () => ctx.router.push({ path: '/agents', query: { tab: 'skills' } })
  const solidifySlug = makeSlug
  const openSolidify = mi => {
    const m = ctx.messages()[mi]
    if (!m || !m.content) { notify.warning('这一轮还没有可固化的回答'); return }
    const question = findQuestion(ctx.messages(), mi)
    const seed = seedSolidifyForm(String(question?.content || ''))
    solidifyForm.name = seed.name
    solidifyForm.description = seed.description
    solidifyForm.content = seed.content
    solidifyOpen.value = true
  }
  const submitSolidify = async () => {
    const name = String(solidifyForm.name || '').trim()
    if (!solidifyNameValid(name)) { notify.warning('给技能起个名字'); return }
    if (solidifyBusy.value) return
    solidifyBusy.value = true
    try {
      await api.createSkill(solidifyPayload(solidifyForm))
      solidifyOpen.value = false
      ctx.loadSkills()
      notify.success(h('span', null, ['已创建技能「' + name + '」，',
        h('a', { onClick: gotoSkillsPage }, '去技能页查看')]), 5)
    } catch (e) {
      notify.error(e.message || '创建技能失败')
    } finally {
      solidifyBusy.value = false
    }
  }
  return { solidifyOpen, solidifyBusy, solidifyForm, gotoSkillsPage, solidifySlug, openSolidify, submitSolidify }
}

const createDebug = (ctx, { notify, api }) => {
  const debugVisible = ref(false)
  const debugLoading = ref(false)
  const debugQuestion = ref('')
  const debugResult = ref(null)
  // 追问改写复现：带上会话与当轮模型，后端才能真实跑一次「短词/指代词 → 独立检索词」
  const debugSessionId = ref('')
  const debugModelRef = ref('')
  const openDebug = mi => {
    const q = findQuestion(ctx.messages(), mi, false)
    if (q) debugQuestion.value = q.content
    debugSessionId.value = ctx.currentSessionId ? ctx.currentSessionId() : ''
    const rows = ctx.messages ? ctx.messages() : []
    const row = rows && rows[mi]
    debugModelRef.value = row && row.model
      ? row.model
      : ((rows || []).slice(mi).find(x => x && x.role === 'assistant' && x.model) || {}).model || ''
    debugVisible.value = true
    runDebug()
  }
  const runDebug = async () => {
    const q = String(debugQuestion.value || '').trim()
    if (!q) { notify.warning('请输入问题'); return }
    debugLoading.value = true
    debugResult.value = null
    try {
      const r = await api.debugRetrieval(q, {
        sessionId: debugSessionId.value,
        modelRef: debugModelRef.value
      })
      if (r.success) debugResult.value = r.data
      else notify.error(r.msg || '调试失败')
    } catch (e) { notify.error(e.message || '调试失败') }
    finally { debugLoading.value = false }
  }
  const debugStages = computed(() => projectDebugStages(debugResult.value))
  return { debugVisible, debugLoading, debugQuestion, debugResult, openDebug, runDebug, debugStages }
}

export const useChatActions = ctx => {
  const notify = ctx.notify || { info() {}, warning() {}, success() {}, error() {} }
  const api = ctx.api || ctx
  const hitsOverlay = ctx.hitsOverlay || (() => false)
  const domDocument = ctx.document || (typeof document !== 'undefined' ? document : undefined)
  const domWindow = ctx.window || (typeof window !== 'undefined' ? window : undefined)
  const HTMLElementCtor = ctx.HTMLElement || (typeof HTMLElement !== 'undefined' ? HTMLElement : class {})

  // ==================== 目标模式 / 计划入口 ====================
  const { armGoal, inlineSlash, sendNow, runPlanCommand } = createGoalEntry(ctx, notify)

  // ==================== 插话队列拖动排序 ====================
  const steerDragIdx = ref(-1)
  const steerDragOver = ref(-1)
  const onSteerDragStart = (i, e) => {
    steerDragIdx.value = i
    try { e.dataTransfer.setData('text/plain', String(i)); e.dataTransfer.effectAllowed = 'move' } catch (err) { /* 忽略 */ }
  }
  const onSteerDragOver = i => { steerDragOver.value = i }
  const onSteerDragEnd = () => { steerDragIdx.value = -1; steerDragOver.value = -1 }
  const onSteerDrop = () => {
    const target = steerDropTarget(steerDragIdx.value, steerDragOver.value)
    if (target) ctx.moveSteer(target.from, target.to)
    onSteerDragEnd()
  }
  const steerExtras = s => steerExtrasText(s)

  // ==================== 会话内查找 ====================
  const {
    searchOpen, searchQuery, searchPos, searchInputRef, matchedIdxs, searchPosShown,
    openSearch, closeSearch, gotoMatch, paintHighlight: paintSearchHighlight, scrollToMatch
  } = ctx.useChatSearch({
    boxRef: ctx.box,
    messages: () => ctx.messages()
  })
  const onSearchHotkey = e => {
    const intent = searchHotkeyIntent(e, searchOpen.value)
    if (intent === 'focus') { e.preventDefault(); searchInputRef.value?.focus?.() }
    else if (intent === 'open') { e.preventDefault(); openSearch() }
    else if (intent === 'close') closeSearch()
  }

  // ==================== 全局 Esc 兜底 ====================
  const onDocEscKeydown = e => {
    const path = typeof e.composedPath === 'function' ? e.composedPath() : (Array.isArray(e.path) ? e.path : [])
    const shouldClose = docEscShouldClose(e, {
      panelsOpen: ctx.slashOpen() || ctx.histOpen() || ctx.addOpen(),
      overlayHit: hitsOverlay,
      path,
      isHTMLElement: n => n instanceof HTMLElementCtor
    })
    if (!shouldClose) return
    e.preventDefault()
    ctx.closeAllPanels()
    ctx.focusInput()
  }

  // 仅在组件 setup 内注册文档监听；无组件实例时不注册，处理器仍可独立调用。
  if (getCurrentInstance()) {
    onMounted(() => domDocument?.addEventListener?.('keydown', onSearchHotkey))
    onUnmounted(() => domDocument?.removeEventListener?.('keydown', onSearchHotkey))
    onMounted(() => domDocument?.addEventListener?.('keydown', onDocEscKeydown))
    onUnmounted(() => domDocument?.removeEventListener?.('keydown', onDocEscKeydown))
  }

  // ==================== 会话分享 ====================
  const {
    shareVisible, shareLoading, shareInfo, shareUrl, loadShare, enableShare, stopShare, copyShareLink,
    shareActive, openShare, consumeShareOpen, doEnableShare, regenerateShareLink, doDisableShare, openSharedPage
  } = createShare(ctx, { notify, domWindow })

  // ==================== 面板与输入框键盘 ====================
  const { onPanelNavKeydown, onInputKeydown } = createPanelKeyHandlers(ctx, sendNow)

  const hitsNote = m => hitsNoteText(m)

  // ==================== 复制与更多动作 ====================
  const copyAnswer = async mi => {
    const m = ctx.messages()[mi]
    if (!m || !m.content) { notify.warning('该回答无可复制内容'); return }
    await ctx.copyText(m.content.trim())
  }
  const copyUserMessage = m => {
    const txt = (m?.content || '').trim()
    if (!txt) { notify.warning('该消息无可复制内容'); return }
    ctx.copyText(txt, '已复制')
  }
  const onMoreAction = (key, mi) => {
    const plan = moreActionPlan(key, mi, ctx.messages())
    if (!plan) return
    if (plan.kind === 'regenerate') ctx.regenerate(plan.mi)
    else if (plan.kind === 'solidify') openSolidify(plan.mi)
    else if (plan.kind === 'debug') openDebug(plan.mi)
    else if (plan.kind === 'addEval') addToEval(plan.mi)
    else if (plan.kind === 'deleteRound') deleteRound(plan.mi)
    else if (plan.kind === 'export') exportRound(plan.mi)
    else if (plan.kind === 'schedule') openSchedule(plan)
    else if (plan.kind === 'events') ctx.openEvents(plan.turnId, plan.ai, plan.question)
  }
  /** 从对话创建定时任务：把本轮提问作为指令，智能体随手带走；草稿走 sessionStorage，避免长 prompt 塞 URL */
  const openSchedule = plan => {
    const prompt = String(plan.question || '').trim()
    if (!prompt) { notify.warning('找不到本轮对应的提问'); return }
    const draft = {
      name: prompt.replace(/\s+/g, ' ').slice(0, 30),
      prompt,
      agentId: plan.ai?.agentId || ''
    }
    try {
      const storage = domWindow?.sessionStorage
      if (storage) storage.setItem('wenqu.scheduledDraft', JSON.stringify(draft))
    } catch (e) { /* 隐私模式/配额满时退化为普通跳转 */ }
    ctx.router.push({ path: '/agents', query: { tab: 'scheduled', draft: '1' } })
  }
  const addToEval = async mi => {
    const kids = evalKnowledgeIds(ctx.messages()[mi])
    if (!kids.length) { notify.warning('本轮没有可固化的知识块引用'); return }
    const question = findQuestion(ctx.messages(), mi)
    if (!question?.content) { notify.warning('找不到本轮对应的提问'); return }
    try {
      const r = await api.addEvalCase(question.content, kids)
      if (r && r.success !== false) {
        if (r.data?.added === false) notify.info(r.data.reason || '评估集已存在相同问题')
        else notify.success('已加入评测集')
      } else notify.error(r?.msg || '加入评测集失败')
    } catch (e) { notify.error(e.message || '加入评测集失败') }
  }

  // ==================== 固化为技能 ====================
  const {
    solidifyOpen, solidifyBusy, solidifyForm, gotoSkillsPage, solidifySlug, openSolidify, submitSolidify
  } = createSolidify(ctx, { notify, api })

  // ==================== 单轮导出与删除 ====================
  const exportRound = mi => {
    const m = ctx.messages()[mi]
    if (!m || !m.content) { notify.warning('该回答无可导出内容'); return }
    const question = findQuestion(ctx.messages(), mi)
    ctx.exportAnswerMd({ answer: m, question, title: ctx.currentSessionTitle() })
  }
  const deleteRound = async mi => {
    const mid = ctx.messages()[mi]?.messageId
    if (!mid) { notify.warning('该轮对话不可删除'); return }
    try {
      const r = await api.deleteMessageGroup(mid)
      if (r.success) {
        let from = mi
        if (mi > 0 && ctx.messages()[mi - 1]?.role === 'user') from = mi - 1
        ctx.messages().splice(from, mi - from + 1)
        notify.success('已删除本轮对话')
        ctx.loadSessions()
      } else notify.error(r.msg || '删除失败')
    } catch (e) { notify.error(e.message || '删除失败') }
  }

  // ==================== 检索调试 ====================
  const {
    debugVisible, debugLoading, debugQuestion, debugResult, openDebug, runDebug, debugStages
  } = createDebug(ctx, { notify, api })

  return {
    armGoal, inlineSlash, sendNow, runPlanCommand,
    steerDragIdx, steerDragOver, onSteerDragStart, onSteerDragOver, onSteerDragEnd, onSteerDrop, steerExtras,
    searchOpen, searchQuery, searchPos, searchInputRef, matchedIdxs, searchPosShown,
    openSearch, closeSearch, gotoMatch, paintSearchHighlight, scrollToMatch,
    onSearchHotkey, onDocEscKeydown,
    shareVisible, shareLoading, shareInfo, shareUrl, loadShare, enableShare, stopShare, copyShareLink,
    shareActive, openShare, consumeShareOpen, doEnableShare, regenerateShareLink, doDisableShare, openSharedPage,
    onPanelNavKeydown, onInputKeydown, hitsNote,
    copyAnswer, copyUserMessage, onMoreAction, addToEval,
    solidifyOpen, solidifyBusy, solidifyForm, gotoSkillsPage, solidifySlug, openSolidify, submitSolidify,
    exportRound, deleteRound,
    debugVisible, debugLoading, debugQuestion, debugResult, openDebug, runDebug, debugStages
  }
}
