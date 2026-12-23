// @ts-check
// 移动壳「目标与计划视图」（从 h5/MobileChatPage.vue 抽出）：目标操作 sheet、目标条第二行派生、
// 过程抽屉跳转、计划全屏视图与批准后调整面板。
//
// 抽出理由：约 290 行，是移动壳里最厚的一块交互装配；与消息流、输入卡、灯箱都无关。
// 引擎口径全部由参数注入，这里只做「移动壳的形状」。
// 内部再拆三个小工厂：useMobileGoal（目标操作）、useMobilePlan（计划视图）、
// useMobilePlanAdjust（批准后调整），每个都在 150 行以内。

import { computed, nextTick, reactive, ref, watch } from 'vue'
import { message } from 'ant-design-vue'

/** 目标操作（移动壳）：更多菜单、过程抽屉、交付包、跳转到某一轮 */
function useMobileGoal({ engine, box, refOpen, openEvents }) {
  const { messages, currentSessionId, sessionGoal, goalBarVisible, goalDelivery, startGoalInlineEdit, runGoalAction } = engine

  // 第一行只留主行动 + 「更多」：修改/过程/取消/删除记录进底部 sheet（触屏没有 hover，
  // 四颗图标挤一行会互相误触）。取消在 sheet 内做二次确认——说清「取消 ≠ 删除」。
  const goalActionsOpen = ref(false)
  const goalCancelAsk = ref(false)
  // 目标条第二行：已跑时长 / 已跑轮次 / 下一版号；与 PC 同一份预算字段，不在这里另算口径
  const mGoalElapsedText = computed(() => {
    const b = sessionGoal.value && sessionGoal.value.budget
    const ms = Number(b && b.ms) || 0
    if (ms <= 0) return ''
    const s = Math.round(ms / 1000)
    if (s < 60) return `已跑 ${s} 秒`
    const m = Math.floor(s / 60)
    return m < 60 ? `已跑 ${m} 分${s % 60 ? ' ' + (s % 60) + ' 秒' : ''}` : `已跑 ${Math.floor(m / 60)} 小时${m % 60 ? ' ' + (m % 60) + ' 分' : ''}`
  })
  const mGoalRounds = computed(() => {
    const g = sessionGoal.value
    return Number(g && g.budget && g.budget.rounds) || Number(g && g.round) || 0
  })
  const mGoalNextVersion = computed(() => {
    const n = Number(sessionGoal.value && sessionGoal.value.objectiveVersion) || 0
    return 'v' + (n + 2)
  })
  const goalViewerOpen = ref(false)

  // 交付包面板：卡片/目标条/终态卡三处入口都落到同一包；底部 sheet 与 PC 抽屉同一份内容
  const deliveryOpen = ref(false)
  const deliveryTarget = ref(/** @type {any} */ (null))
  function openDelivery(pkg) {
    if (!pkg) return
    deliveryTarget.value = pkg
    deliveryOpen.value = true
  }
  /** 「状态与来源」里点交付包：先收起那张 sheet，再开交付 panel（同一层不叠两层） */
  function onRefDelivery(pkg) {
    refOpen.value = false
    openDelivery(pkg)
  }
  /** 「状态与来源」里的「看完整过程」：同一条口径，先收本层再开账本 */
  function onRefEvents() {
    refOpen.value = false
    openEvents()
  }
  function openGoalActions() {
    goalCancelAsk.value = false
    goalActionsOpen.value = true
  }

  async function actFromGoalSheet(action) {
    goalActionsOpen.value = false
    if (action === 'edit') { startGoalInlineEdit(); return }
    if (action === 'view') { goalViewerOpen.value = true; return }
    if (action === 'delivery') { openDelivery(goalDelivery.value); return }
    if (action === 'cancel') { goalCancelAsk.value = false; await runGoalAction('cancel'); return }
    await runGoalAction(action)
  }

  async function onGoalViewerAction(action) {
    if (action === 'edit') {
      goalViewerOpen.value = false
      startGoalInlineEdit()
      return
    }
    if (action === 'cancel') {
      goalViewerOpen.value = false
      goalActionsOpen.value = true
      goalCancelAsk.value = true
      return
    }
    await runGoalAction(action)
    if (action === 'delete') goalViewerOpen.value = false
  }

  /** 过程抽屉里点某一轮：按 turnId 找回回答，滚到它对应的提问行（移动壳行契约同为 data-row-index） */
  function jumpToGoalTurn(turnId) {
    goalViewerOpen.value = false
    const list = messages.value || []
    const aiIdx = list.findIndex(m => m && m.turnId === turnId)
    if (aiIdx < 0) return
    let userIdx = aiIdx
    while (userIdx > 0 && list[userIdx] && list[userIdx].role !== 'user') userIdx--
    nextTick(() => {
      const el = box.value?.querySelector(`[data-row-index="${userIdx}"]`)
      el?.scrollIntoView({ block: 'start', behavior: 'smooth' })
    })
  }

  watch(() => sessionGoal.value && (sessionGoal.value.goalId + ':' + sessionGoal.value.status), () => {
    if (!goalBarVisible.value) { goalActionsOpen.value = false; goalCancelAsk.value = false }
  })
  // 换会话时收起目标操作面板与过程视图：它们读的都是「当前会话的那一条目标」
  watch(currentSessionId, () => {
    goalActionsOpen.value = false
    goalCancelAsk.value = false
    goalViewerOpen.value = false
    deliveryOpen.value = false
    deliveryTarget.value = null
  })

  return {
    goalActionsOpen, goalCancelAsk, goalViewerOpen, deliveryOpen, deliveryTarget,
    mGoalElapsedText, mGoalRounds, mGoalNextVersion,
    openDelivery, onRefDelivery, onRefEvents, openGoalActions, actFromGoalSheet, onGoalViewerAction,
    jumpToGoalTurn
  }
}

/** 批准后调整计划：弹层状态 + 提交（与 PC 同一份引擎动作） */
function useMobilePlanAdjust({ engine, currentSessionId }) {
  const { planExecProgressOf, adjustPlanAfterApproval } = engine
  const planAdjust = reactive({
    open: false, m: null, fromViewer: false,
    running: false, done: 0, doing: 0, total: 0, failed: 0, stepLabel: '',
    busy: false, error: '', suggestReplan: false
  })
  /* 面板打开期间本轮结束：running 跟着消息对象走；切会话时整块作废 */
  watch(() => planAdjust.m && planAdjust.m.loading, v => {
    if (!planAdjust.open) return
    planAdjust.running = !!v
  })
  watch(currentSessionId, () => {
    planAdjust.open = false
    planAdjust.m = null
    planAdjust.error = ''
    planAdjust.suggestReplan = false
  })

  /** @param {{ m?: any, fromViewer?: boolean }} [arg] */
  function openPlanAdjust(arg = {}) {
    const { m, fromViewer = false } = arg
    const c = m && m.planCard
    if (!c || c.status !== 'approved' || c.restored) return
    if (c.replannedBy || c.replannedAt) return
    const prog = planExecProgressOf(m)
    const items = (prog && prog.items) || []
    const doingAt = items.findIndex(i => i.status === 'doing')
    planAdjust.m = m
    planAdjust.fromViewer = !!fromViewer
    planAdjust.running = !!m.loading
    planAdjust.done = prog ? prog.done : 0
    planAdjust.doing = doingAt >= 0 ? 1 : 0
    planAdjust.total = prog ? prog.total : 0
    planAdjust.failed = prog ? prog.failed : 0
    planAdjust.stepLabel = doingAt >= 0 ? `第 ${doingAt + 1} 步「${items[doingAt].text}」` : ''
    planAdjust.busy = false
    planAdjust.error = ''
    planAdjust.suggestReplan = false
    planAdjust.open = true
  }
  function closePlanAdjust() {
    if (planAdjust.busy) return
    planAdjust.open = false
    planAdjust.m = null
    planAdjust.error = ''
    planAdjust.suggestReplan = false
  }

  /** 提交失败原因 → 用户下一步该怎么办（每种 reason 的动作不同） */
  const adjustErrorText = reason => reason === 'ended'
    ? '这一轮刚好结束了。要改计划，请改用「停止并重新计划」。'
    : reason === 'stop-failed'
      ? '这一轮没停下来，先不要重新计划。可以稍后再试。'
      : reason === 'busy'
        ? '还有一轮在跑，等它结束再调整。'
        : reason === 'restored'
          ? '这张计划是恢复的，请回到发起它的设备调整。'
          : reason === 'model'
            ? '还没有可用模型，请先选择模型。'
            : reason === 'empty'
              ? '先写下要改什么。'
              : '提交失败，请重试。'

  async function submitPlanAdjust({ text, mode }, onDone) {
    if (planAdjust.busy) return
    const m = planAdjust.m
    if (!m) return
    planAdjust.busy = true
    planAdjust.error = ''
    planAdjust.suggestReplan = false
    let r
    try {
      r = await adjustPlanAfterApproval(m, text, mode)
    } catch (e) {
      r = { ok: false, reason: 'error' }
    }
    planAdjust.busy = false
    if (!r || !r.ok) {
      const reason = r && r.reason
      planAdjust.error = adjustErrorText(reason)
      if (reason === 'ended') planAdjust.suggestReplan = true
      return
    }
    const wasRunning = planAdjust.running
    const fromViewer = planAdjust.fromViewer
    planAdjust.open = false
    planAdjust.m = null
    planAdjust.error = ''
    planAdjust.suggestReplan = false
    if (fromViewer && onDone) onDone()
    message.info(mode === 'replan'
      ? (wasRunning ? '已停止本轮，正在按新意见重新计划' : '正在按新意见重新计划')
      : (r.queued
        ? '这一轮暂时收不下，已排队：目标轮下一次开跑时自动送达'
        : '已送到正在执行的一轮，下一步开始前生效'))
  }

  return { planAdjust, openPlanAdjust, closePlanAdjust, submitPlanAdjust }
}

/** 计划全屏视图：与 PC 同一个 PlanViewer；≤720px 时组件自身切全屏 sheet */
function useMobilePlan({ engine, currentSessionId, box }) {
  const { messages, planExecProgressOf, planAdjustsOfMsg, submitPlanApproval, revisePlanInPlace, continuePlanConversation, stop } = engine

  const planViewer = reactive({ open: false, card: null, sid: '', pkey: '', title: '', version: -1, tab: 'plan', mi: -1 })
  /** 卡片「查看完整计划/执行详情」→ 全屏计划视图（version=null 按上次停留版/当前版） */
  /** @param {{ m?: any, index?: number, version?: number, tab?: string }} [arg] */
  function openPlanViewer(arg = {}) {
    const { m, index, version, tab } = arg
    if (!m || !m.planCard) return
    planViewer.card = m.planCard
    planViewer.sid = currentSessionId.value || ''
    planViewer.pkey = m.planCard.id || ('i' + index)
    planViewer.mi = index
    planViewer.version = Number.isInteger(version) ? version : -1
    planViewer.tab = tab === 'exec' ? 'exec' : 'plan'
    let title = ''
    for (let j = index - 1; j >= 0; j--) {
      const prev = messages.value[j]
      if (prev && prev.role === 'user' && String(prev.content || '').trim()) {
        title = String(prev.content).trim().split('\n')[0]
        break
      }
    }
    planViewer.title = title.length > 60 ? title.slice(0, 60) + '…' : title
    planViewer.open = true
  }
  const closePlanViewer = () => { planViewer.open = false }
  const viewerMsg = () => {
    if (!planViewer.card || planViewer.sid !== (currentSessionId.value || '')) return null
    return messages.value.find(m => m && m.planCard === planViewer.card) || null
  }
  /** 抽屉当前那条消息与执行进度（执行页签用；消息流/清单变化时一起刷新） */
  const viewerMsgLive = computed(() => viewerMsg())
  const viewerProgress = computed(() => {
    const m = viewerMsgLive.value
    return m ? planExecProgressOf(m) : null
  })
  /** 执行页签的「停止执行」：与输入区的停止按钮同一入口 */
  const onViewerStop = () => { stop() }
  /** 抽屉里的本轮调整记录（执行页签） */
  const viewerAdjusts = computed(() => {
    const m = viewerMsgLive.value
    return m ? planAdjustsOfMsg(m) : []
  })

  const adjust = useMobilePlanAdjust({ engine, currentSessionId })

  /** 抽屉里点「调整计划」：面板盖在抽屉上，成功后一起收 */
  const onViewerAdjust = () => {
    const m = viewerMsg()
    if (m) adjust.openPlanAdjust({ m, fromViewer: true })
  }
  /** 按计划卡 id 定位（H5 用行的 data-row-index 滚动，不另造一套锚点） */
  const locatePlanCardById = id => {
    if (!id) return
    const mi = messages.value.findIndex(m => m && m.planCard && m.planCard.id === id)
    if (mi < 0) return
    nextTick(() => {
      box.value?.querySelector(`[data-row-index="${mi}"]`)
        ?.scrollIntoView({ behavior: 'smooth', block: 'center' })
    })
  }
  /** 抽屉卡头的血缘标：回到旧计划的执行记录 */
  const onViewerLocateSource = () => {
    const id = planViewer.card && planViewer.card.adjustFrom && planViewer.card.adjustFrom.cardId
    closePlanViewer()
    locatePlanCardById(id)
  }
  const locateReplanned = m => {
    const id = m && m.planCard && m.planCard.replannedBy && m.planCard.replannedBy.cardId
    locatePlanCardById(id)
  }
  const locatePlanSource = m => {
    const id = m && m.planCard && m.planCard.adjustFrom && m.planCard.adjustFrom.cardId
    locatePlanCardById(id)
  }

  const onViewerApprove = () => {
    const m = viewerMsg()
    if (!m) return
    submitPlanApproval(m, 'approve')
    closePlanViewer()
  }
  const onViewerRevise = t => {
    const m = viewerMsg()
    if (m) revisePlanInPlace(m, t)
  }
  const onViewerSupersede = async t => {
    const m = viewerMsg()
    if (!m) return
    closePlanViewer()
    await continuePlanConversation(m, t)
  }
  watch(currentSessionId, () => { planViewer.open = false })

  return {
    planViewer, openPlanViewer, closePlanViewer, viewerMsgLive, viewerProgress, viewerAdjusts,
    onViewerStop, onViewerAdjust, onViewerLocateSource, locateReplanned, locatePlanSource,
    onViewerApprove, onViewerRevise, onViewerSupersede,
    planAdjust: adjust.planAdjust,
    openPlanAdjust: adjust.openPlanAdjust,
    closePlanAdjust: adjust.closePlanAdjust,
    submitPlanAdjust: payload => adjust.submitPlanAdjust(payload, closePlanViewer)
  }
}

/**
 * @param {object} deps
 * @param {any} deps.engine useChatEngine 实例
 * @param {any} deps.box 消息流容器 ref（滚动定位用）
 * @param {any} deps.refOpen 「状态与来源」sheet 开关 ref
 * @param {any} deps.openEvents 打开过程账本（签名 (turnId?, msg?, question?)）
 */
export function useMobileGoalPlan({ engine, box, refOpen, openEvents }) {
  const goal = useMobileGoal({ engine, box, refOpen, openEvents })
  const plan = useMobilePlan({ engine, currentSessionId: engine.currentSessionId, box })
  return { ...goal, ...plan }
}
