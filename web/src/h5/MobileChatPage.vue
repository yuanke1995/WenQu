<template>
  <!-- 移动原生壳（M2）：独立于工作台三栏布局的聊天主线。
       引擎（会话/流式/选择器/附件/引用）与 PC 壳共用同一份 useChatEngine，此处只做移动呈现：
       顶栏 + 全屏消息流 + 贴底输入区 + 底部 sheet 族（会话/模型思考/引用与附件/状态来源）。
       发送靠按钮（移动键盘的回车是换行）、停止直点（无桌面 ESC 两段式）。 -->
  <div class="m-chat">
    <header class="m-bar">
      <button class="m-bar-btn" type="button" title="会话列表" aria-label="会话列表" @click="sessionsOpen = true">
        <menu-outlined />
        <span v-if="loading" class="m-bar-dot" />
      </button>
      <button class="m-bar-title" type="button" title="查看状态与来源" @click="refOpen = true">
        <span class="m-bar-t">{{ currentSessionTitle }}</span>
        <caret-down-outlined class="m-bar-caret" />
      </button>
      <button class="m-bar-btn" type="button" title="在本会话中查找" aria-label="在本会话中查找" @click="openSearch">
        <search-outlined />
      </button>
      <button class="m-bar-btn" type="button" title="新建对话" aria-label="新建对话" @click="createNewSession()">
        <plus-outlined />
      </button>
      <!-- 通知：手机上「平台有新事」的唯一入口（PC 是侧栏 foot 的铃铛 popover）。
           取数实例由本页 provide，角标与 sheet 列表共用同一份未读数 -->
      <button class="m-bar-btn" type="button" title="通知" aria-label="通知" @click="notifOpen = true">
        <bell-outlined />
        <span v-if="notifUnread > 0" class="m-bar-badge">{{ notifUnread > 99 ? '99+' : notifUnread }}</span>
      </button>
    </header>

    <!-- 连通性：本机断网与服务器不通分开说一行（/m/chat 不经工作台外壳，这里自己挂一份） -->
    <NetBanner />

    <!-- 团队任务条：会话开启团队且有名册时显示，点开全高团队 sheet -->
    <MobileTeamBar :sid="currentSessionId || ''" @open="teamOpen = true" />

    <!-- 新版本已就绪：Service Worker 装好新资源后提示一次（见 h5/pwa.js）。
         不自动刷新——生成中的回答会被打断；用户自己决定什么时候换到新版 -->
    <div v-if="swUpdateReady" class="m-update" role="status">
      <span class="m-update-t">新版本已就绪</span>
      <button class="m-update-go" type="button" @click="applySwUpdate">刷新</button>
      <button class="m-update-x" type="button" title="稍后" aria-label="稍后" @click="dismissSwUpdate">×</button>
    </div>

    <!-- 会话内查找：移动壳没有 Ctrl+F，入口在顶栏。行作为 flex:none 插在消息流之上——
         不用 fixed 是刻意的：keyboard.js 已把容器高写成 --app-vh（已扣软键盘），
         键盘弹起时容器自然收缩，查找条不会被盖住也不会悬浮错位。 -->
    <div v-if="searchOpen" class="m-find">
      <search-outlined class="mf-ic" />
      <input ref="searchInputRef" v-model="searchQuery" class="mf-input" type="search"
             placeholder="在本会话中查找…" enterkeyhint="search"
             @keydown.enter.prevent="gotoMatch(1)" />
      <span class="mf-count">
        {{ searchQuery.trim() ? (matchedIdxs.length ? searchPosShown + ' / ' + matchedIdxs.length : '无匹配') : '' }}
      </span>
      <button class="mf-btn" type="button" title="上一个匹配" aria-label="上一个匹配" :disabled="!matchedIdxs.length" @click="gotoMatch(-1)"><up-outlined /></button>
      <button class="mf-btn" type="button" title="下一个匹配" aria-label="下一个匹配" :disabled="!matchedIdxs.length" @click="gotoMatch(1)"><down-outlined /></button>
      <button class="mf-btn" type="button" title="关闭查找" aria-label="关闭查找" @click="closeSearch"><close-outlined /></button>
    </div>

    <!-- 工具审批走对话里的内联卡（MobileMsgRow 的 .approval）：通知深链由引擎按 approvalId
         定位到那一张并闪一圈，不再在顶部另画一张横幅。已处理/已失效只弹一句提示。 -->

    <!-- 智能体提问不走顶部横幅（与 PC 壳同口径）：卡片已落库、等待期间断线不中止本轮，
         会话加载时由引擎按待答记录重建底部答题面板；答复后问答记录以工具卡形态留在气泡里。 -->

    <main ref="box" class="m-list" @scroll.passive="onScroll">
      <!-- 历史没取回来：这是一次失败，不是「这个会话还没有消息」。
           错误卡占住空态的位置，给出原因和重试出口。 -->
      <div v-if="historyError" class="m-herr" role="alert">
        <exclamation-circle-outlined class="mhe-ic" />
        <div class="mhe-t">这个会话的历史没有加载出来</div>
        <div class="mhe-s">{{ historyError }}</div>
        <button class="mhe-btn" type="button" @click="retryHistory">重试</button>
      </div>

      <!-- 空态：品牌 + 欢迎语。门控与 PC 欢迎区同一条：聊天/默认模型未就绪时换成配置引导
           （没有可用模型时任何提问都只会弹拦截 toast）；loaded=false（首次对账未成功）维持现状，不闪假引导
           —— 且必须排掉 historyError：那是「没取回来」，不是「没有」 -->
      <div v-if="!messages.length && !historyError" class="m-welcome">
        <BrandMark class="m-brand" />
        <template v-if="setupGuide.loaded && !chatDone && !guideSnoozed">
          <div class="m-welcome-title">欢迎使用问渠</div>
          <div class="m-welcome-sub">先完成 2 步，即可开始对话</div>
          <div class="m-setup"><SetupGuide scope="chat" variant="card" /></div>
        </template>
        <WelcomeCopy v-else variant="mobile" :agent-name="engine.currentAgent?.name || ''" :think-on="deepThinkOn"
                     :attach-count="pendingImages.length + pendingFiles.length" :mentions="mentionNames" />
      </div>

      <!-- 键用消息对象本身：m.messageId 在 done 才回填，用「messageId 或下标」会让那颗回答
           在收尾一刻换键重挂；插话插进流中间时同样会整列错位重渲染 -->
      <template v-for="(m, i) in messages" :key="m">
        <!-- 压缩记录：这条提问上方出现分隔线=本轮开始前压过一次早期对话（判据与 PC 同源，在引擎里；
             本轮刚压完、回答还没落库的那一档由 liveCompactAt 顶上，两条共用同一个位子不空窗） -->
        <MsgDivider v-if="compactDividerAt(m, i) || liveCompactAt(m, i)" touch class="m-cdiv">
          <compress-outlined />
          <span>已压缩上下文</span>
          <button class="app-link-btn" type="button" :disabled="compactSummaryLoading"
                  @click="openCompactSummary">{{ compactSummaryLoading ? '读取中…' : '查看摘要' }}</button>
        </MsgDivider>
        <MobileMsgRow
          :m="m" :index="i" :active="activeIdx === i" :is-last="i === messages.length - 1"
          :last-round="m === panelAi"
          :show-related="showRelatedSuggestions"
          :debug-display="debugDisplayVisible" :session-id="currentSessionId || ''" :loading="loading"
          :variant-switching="variantSwitching" :goal="sessionGoal"
          :delivery="deliveryCardOfMessage(m)" :goal-delivery="goalDelivery"
          :pending="artifactPendingOf(m)" :fresh="freshDeliveryOf(m)"
          :approval-now="approvalNow" :progress="planExecProgressOf(m)"
          :adjusts="planAdjustsOfMsg(m)"
          @activate="activeIdx = $event"
          @adjust="openPlanAdjust({ m, index: i })"
          @locate-replanned="locateReplanned(m)"
          @locate-source="locatePlanSource(m)"
          @preview="openPreview"
          @paste-view="openPasteView"
          @source="openSourceDetail"
          @retry="regenerate"
          @edit="startEdit"
          @feedback="submitFeedback"
          @approve="resolveApproval"
          @switch-version="switchBranch"
          @ask="ask"
          @copy="copyAnswer"
          @copy-user="copyUserMessage"
          @more="openRound"
          @open-plan="openPlanViewer"
          @goal-view="goalViewerOpen = true"
          @goal-delivery="openDelivery(goalDelivery)"
          @goal-edit="startGoalInlineEdit"
          @goal-restart="startGoal($event)"
          @goal-delete="runGoalAction('delete')"
          @delivery-view="openDelivery"
          @delivery-zip="downloadDeliveryZip"
        />
      </template>
    </main>

    <!-- 完整计划：与 PC 同款抽屉，窄屏由组件切全屏 sheet；裁决仍回本页的 planp 面板同一条引擎 -->
    <PlanViewer :open="planViewer.open" :card="planViewer.card" :sid="planViewer.sid"
                :pkey="planViewer.pkey" :title="planViewer.title" :version="planViewer.version"
                :initial-tab="planViewer.tab" :msg="viewerMsgLive" :progress="viewerProgress"
                :adjusts="viewerAdjusts"
                @close="closePlanViewer" @approve="onViewerApprove"
                @revise="onViewerRevise" @supersede="onViewerSupersede" @stop="onViewerStop"
                @adjust="onViewerAdjust" @locate-source="onViewerLocateSource" />

    <!-- 批准后调整计划：与 PC 共用同一面板（≤720px 自动落底部 sheet） -->
    <PlanAdjustSheet :open="planAdjust.open" :running="planAdjust.running"
                     :done="planAdjust.done" :doing="planAdjust.doing" :total="planAdjust.total"
                     :failed="planAdjust.failed" :step-label="planAdjust.stepLabel"
                     :busy="planAdjust.busy" :error="planAdjust.error"
                     :suggest-replan="planAdjust.suggestReplan"
                     @close="closePlanAdjust" @submit="submitPlanAdjust" />

    <button v-if="!stickToBottom && messages.length" class="m-jump" type="button" title="回到最新" aria-label="回到最新" @click="scrollForce()">
      <arrow-down-outlined />
    </button>

    <!-- 手动 /compact 的进行中：只认手动那一路（与 PC 同一条状态、同一处落点）。
         轮内自动压缩的进度说在气泡那条状态行上，不在这再挂一条会反复弹出的线 -->
    <MsgDivider v-if="manualCompacting" touch class="m-cdiv-tail">
      <loading-outlined spin />
      <span>正在压缩上下文</span>
    </MsgDivider>
    <!-- 手动压缩当场那条（与 PC 同一份状态）：下一轮落库的摘要覆盖点会接上这件事，
         届时上面那条持久分隔线画在同一个缝上，不会重复出现 -->
    <MsgDivider v-else-if="compactNotice && compactNotice.sid === currentSessionId" touch class="m-cdiv-tail">
      <compress-outlined />
      <span>已压缩上下文</span>
      <button class="app-link-btn" type="button" @click="openCompactSummary">查看摘要</button>
    </MsgDivider>

    <MobileComposer />
    <MobileOverlays />
    <MobileTeamSheet :open="teamOpen" :sid="currentSessionId || ''" :session-title="currentSessionTitle"
                     :agent-name="currentAgentName || (currentAgent && currentAgent.name) || ''"
                     :agent="currentAgent || null" :agents="agentList || []" :msg="panelAi"
                     @close="teamOpen = false" />
    <TeamMemberDrawer :agents="agentList || []" :root-title="currentSessionTitle" />
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, provide, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import {
  MenuOutlined, PlusOutlined, CaretDownOutlined, ArrowUpOutlined, ArrowDownOutlined, PauseCircleOutlined,
  PlayCircleOutlined,
  ThunderboltOutlined, PlusCircleOutlined, CloseOutlined, GlobalOutlined, SearchOutlined, UpOutlined, DownOutlined,
  BellOutlined, ExclamationCircleOutlined, FileTextOutlined, CopyOutlined,
  CompressOutlined, EditOutlined, DeleteOutlined, LoadingOutlined, AimOutlined,
  StopOutlined, FundProjectionScreenOutlined,
  OrderedListOutlined, CaretRightOutlined
} from '@ant-design/icons-vue'
import { pasteTitle, pasteSub, spawnAnchorOf, openDispatchCard } from '../chat/projections'
import { useChatEngine } from '../chat/useChatEngine'
import { useChatSearch } from '../chat/useChatSearch'
import { useMobileGoalPlan } from './mobilechat/useMobileGoalPlan'
import { useMobileLightbox } from './mobilechat/useMobileLightbox'
import MobileComposer from './mobilechat/MobileComposer.vue'
import MobileOverlays from './mobilechat/MobileOverlays.vue'
import MobileTeamBar from './MobileTeamBar.vue'
import MobileTeamSheet from './MobileTeamSheet.vue'
import TeamMemberDrawer from '../components/team/TeamMemberDrawer.vue'
import { useNotifications } from '../chat/useNotifications'
import { submitFeedback as apiSubmitFeedback, getKnowledgeDetail } from '../api'
import { renderMd, prepKnowledgeContent, enhanceDiagrams } from '../utils/markdown'
import { fmtTokens } from '../utils/token'
import { copyText } from '../utils/clipboard'
import { preferMobileShell } from './mobile'
import { addSheet, removeSheet } from './sheetStack'
import { setDraftUser, readDraft, saveDraft, flushDraft, clearDraft } from './composerDraft'
import { updateReady as swUpdateReady, applyUpdate as applySwUpdate, dismissUpdate as dismissSwUpdate } from './pwa'
import { authUser } from '../utils/auth'
import { startSessionTabSync, stopSessionTabSync } from '../views/store'
import BottomSheet from './BottomSheet.vue'
import MobileMsgRow from './MobileMsgRow.vue'
// 目标过程抽屉与终态卡：与 PC 共用同一份
import GoalViewer from '../components/GoalViewer.vue'
// 交付面板：与 PC 抽屉同一份内容，这里放进底部 sheet
import DeliveryPanel from '../components/DeliveryPanel.vue'
import PlanViewer from '../components/PlanViewer.vue'
import PlanAdjustSheet from '../components/PlanAdjustSheet.vue'
// 顶栏/输入卡上方的「子智能体」药丸：与 PC 壳共用同一份组件（触屏形态点开走底部 sheet）
import SubagentPill from '../components/SubagentPill.vue'
import MobileSessionSheet from './MobileSessionSheet.vue'
import MobileModelSheet from './MobileModelSheet.vue'
import MobileAttachSheet from './MobileAttachSheet.vue'
import MobileRefSheet from './MobileRefSheet.vue'
import MobileNotifSheet from './MobileNotifSheet.vue'
import MobileRoundSheet from './MobileRoundSheet.vue'
import MobileEventsSheet from './MobileEventsSheet.vue'
import SkillContentModal from '../components/SkillContentModal.vue'
import BrandMark from '../components/BrandMark.vue'
import NetBanner from '../components/NetBanner.vue'
import SetupGuide from '../components/SetupGuide.vue'
import WelcomeCopy from '../components/WelcomeCopy.vue'
import MsgDivider from '../components/MsgDivider.vue'
import { chatDone, guideSnoozed, refreshSetupGuide, setupGuide } from '../utils/setupGuide'

const router = useRouter()
const teamOpen = ref(false)

// ==================== 滚动（引擎 hooks 的落点） ====================
const box = ref(null)
const stickToBottom = ref(true)
const AUTO_SCROLL_MARGIN = 80
// 子智能体药丸点一行：滚到回答里那张派遣卡并把它摊开（判据与 PC 壳共用 openDispatchCard）
function focusSpawn ({ run, msg }) {
  const t = run && run.t
  if (!t) return
  openDispatchCard(msg, t)
  // 人是奔着那张卡去的：先解开贴底，别让随后的流式帧把视口又拽回底部
  stickToBottom.value = false
  // 卡片在展开后的一拍才入 DOM，同步查会扑空
  nextTick(() => {
    const el = box.value && box.value.querySelector('[data-spawn="' + spawnAnchorOf(t) + '"]')
    if (el) el.scrollIntoView({ block: 'center', behavior: 'smooth' })
  })
}
const onScroll = () => {
  const el = box.value
  if (!el) return
  stickToBottom.value = el.scrollHeight - el.scrollTop - el.clientHeight < AUTO_SCROLL_MARGIN
}
const scroll = () => nextTick(() => {
  const el = box.value
  if (el && stickToBottom.value) el.scrollTop = el.scrollHeight
})
const scrollForce = () => nextTick(() => {
  const el = box.value
  if (el) { el.scrollTop = el.scrollHeight; stickToBottom.value = true }
})

const ta = ref(null)
// 输入框自适应高度（上限 132px 后内部滚动）
const autosize = () => {
  const el = ta.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = Math.min(el.scrollHeight, 132) + 'px'
}

// ==================== sheet 开关（send 时统一收起） ====================
const sessionsOpen = ref(false)
const modelOpen = ref(false)
const attachOpen = ref(false)
const refOpen = ref(false)
const notifOpen = ref(false)
const roundOpen = ref(false)
const roundIdx = ref(-1)
// 任务清单默认收起成一计数行：长任务的清单常有十行，摊开会常驻占掉输入区上方那一屏
const todoOpen = ref(false)
const closeSheets = () => {
  sessionsOpen.value = false; modelOpen.value = false; attachOpen.value = false
  refOpen.value = false; notifOpen.value = false; roundOpen.value = false
}

// ==================== 站内通知（铃铛角标 + 通知 sheet） ====================
// 取数口径与 PC 铃铛共用一份（chat/useNotifications.js）：本页持实例（顶栏角标要用未读数），
// 经 provide 给 MobileNotifSheet —— 各调一次会造出两份未读数，角标与列表会各说各话
const notif = useNotifications()
provide('wqNotif', notif)
const notifUnread = notif.unreadCount

// ==================== 工具审批（通知 → 会话） ====================
// 恢复/定位都在引擎里（与 PC 同一份 handleApprovalDeepLink）：通知只负责把对话滚到那张内联卡并闪一圈，
// 已处理/已失效只提示一句，不再在顶部画横幅。

// 注：智能体提问不走这层横幅（与 PC 壳同口径）——卡片已落库、等待期间断线不中止本轮，
// 恢复由引擎在会话加载时按待答记录重建底部答题面板（hydratePendingAsk）。

// ==================== 引擎（与 PC 同一份） ====================
// 刻意不传 focusInput：移动端挂载即弹软键盘是反模式（PC 传它是为了键盘用户开箱可打）。
const engine = useChatEngine({
  chatPath: '/m/chat',
  scrollFollow: scroll,
  scrollForce,
  scrollSoft: scroll,
  revealApproval: revealApprovalCard,
  closePanels: closeSheets,
  // 移动壳有计划卡了（底部 m-planp + 气泡 PlanCard），开关可以放行；分享页仍不给，
  // 那里没有裁决入口，开了只会发出一轮「没人能批准」的计划问答
  planModeEnabled: true
})
// sheet 族经 provide 取同一实例（useChatEngine 必须单例，不能各调一次）
provide('wqChat', engine)
const {
  text, canSend, send, stop, streamAnswer, messages, loading, currentSessionId, currentSessionTitle,
  panelAi, currentAgent, currentAgentName, agentList,
  // 运行中插话：发送键与 PC 同一个出口（引擎的 send 在生成中当场送进本轮），
  // 队列条目上那颗主按钮留作「没送达的再送一次」——触屏不引入长按之类的隐藏手势
  steerQueue, sendSteer, editSteer, dropSteer,
  deepThinkOn, effectiveModelLabel, debugDisplayVisible, showRelatedSuggestions, regenerate, switchBranch, variantSwitching,
  resolveApproval, askSubmitAll, createNewSession, pendingImages, pendingFiles, pickedSkills, pendingMentions,
  // 提问卡选择状态口径与 PC 同一份（单选/多选同一形状），面板只读不自己数
  pickAskOption, commitAskCustom, askOptionPicked, askCustomPicked, askQuestionAnswered,
  askAnsweredCount, askNextUnanswered, askAutoSubmittable, askHintText,
  pendingHistoryRefs, toggleSkill, removePendingImage, removePendingFile, removeMention, removeHistoryRef,
  skillDoc, loadSkills, skillList,
  takePastedFiles, takePastedText,
  ignoreAsk,
  // 计划模式（人在回路）：开关在「添加」sheet 的本轮模式区，开启态回显在输入框上方那颗 chip，
  // 确认栏在本页打字框原位，卡片本体共用 PlanCard
  planModeOn, setPlanMode, submitPlanApproval, revisePlanInPlace, continuePlanConversation,
  pendingPlan, curPlanCard, planExpired, planCountdownText,
  // 批准后调整（A/B）与执行进度/调整记录：与 PC 同一份引擎口径
  adjustPlanAfterApproval, planExecProgressOf, planAdjustsOfMsg,
  approvalNow,
  // 目标模式：摘要条常驻在输入卡上方，改原文开底部 sheet，目标卡在「状态与来源」sheet。
  // 词汇、显隐、动作可用性与编辑字段全在引擎侧（与 PC 共用一份），本页只画形状。
  // 没有待确认/验收/倒计时那一档——目标建好就直接跑，跑到头由助手自己停。
  sessionGoal, goalStateLabel, goalStateClass, startGoal,
  goalBarVisible, goalBarMeta, goalBarError, goalRoundLine, goalProgressPercent,
  goalCanPause, goalCanResume, goalCanEdit, goalCanCancel, goalCanClearRecord,
  goalTerminalCard, goalTerminalTitle, goalTerminalNote, goalVersionLabel, goalTurnStreaming, runGoalAction,
  // 交付包：目标跨轮一个包、普通回答按轮一个包（与 PC 同一份引擎口径）
  goalDelivery, deliveryPackages, deliveryCardOfMessage, downloadDeliveryZip,
  artifactPendingOf, freshDeliveryOf,
  goalEditing, goalEdit, goalEditBusy, goalEditSaveable,
  startGoalInlineEdit, saveGoalEdit,
  // 任务清单：快照与「何时露/怎么计数」全吃引擎那一份，本页只留折叠开关。
  sessionTodos, todoSummary, todoBarVisible,
  // 这一会话的历史有没有取回来（与「取回来了、就是空的」是两条判据，见引擎 historyError 注释）
  historyError, retryHistory,
  // 手动压缩上下文（入口在「模型与思考」sheet；分隔线与摘要 sheet 在本页。
  // 「压缩中」态由 compacting 一并表达；流尾那行进度只认手动那一路 manualCompacting）
  compacting, manualCompacting, compactNotice, compactContext, compactDividerAt, liveCompactAt,
  compactSummaryOpen, compactSummary, compactSummaryLoading, openCompactSummary, recompactWith,
  ready
} = engine

// ==================== 目标与计划（移动壳形状，逻辑在 h5/mobilechat/useMobileGoalPlan.js） ====================
const {
  goalActionsOpen, goalCancelAsk, goalViewerOpen, deliveryOpen, deliveryTarget,
  mGoalElapsedText, mGoalRounds, mGoalNextVersion,
  openDelivery, onRefDelivery, onRefEvents, openGoalActions, actFromGoalSheet, onGoalViewerAction,
  jumpToGoalTurn,
  planViewer, openPlanViewer, closePlanViewer, viewerMsgLive, viewerProgress, viewerAdjusts,
  onViewerStop, onViewerAdjust, onViewerLocateSource, locateReplanned, locatePlanSource,
  planAdjust, openPlanAdjust, closePlanAdjust, submitPlanAdjust,
  onViewerApprove, onViewerRevise, onViewerSupersede
} = useMobileGoalPlan({ engine, box, refOpen, openEvents: (...a) => openEvents(...a) })


// 空态引导用：本轮 @ 引用的资料名（欢迎副标题会说明「只在这些资料里找答案」）
const mentionNames = computed(() => pendingMentions.value.map(m => m.name || m.id))

// 插话入队时引擎会把正文清掉，而 textarea 高度只在 @input 那一路重算（程序改值不触发 input 事件）。
// 不补这一下，输入卡会顶着一大块空白继续占位——屏幕上看着像输入框坏了。
// 必须排在引擎解构之后：text 是那里的 const，提前引用会撞暂时性死区、整个 setup 直接抛错。
watch(text, () => nextTick(autosize))

// ==================== 输入草稿（本机持久化，见 h5/composerDraft.js） ====================
// 只在「人真的打了字」这一路落盘（@input），程序改值（引擎清框、插话取回、编辑重发）不是草稿。
// typedBySid 记每个会话最后一次键盘输入的内容：切会话时用它把引擎 settleSteerOnLeave 拼进
// 输入框的那句「上一会话没发出的插话」剥出来，不能让它跟着旧会话的草稿一起被换掉。
const typedBySid = new Map()
const draftSid = () => currentSessionId.value || ''
const draftUidOf = u => (u && (u.user || u.username)) || 'anon'
watch(authUser, u => setDraftUser(draftUidOf(u)), { immediate: true })

const onComposerInput = () => {
  autosize()
  const sid = draftSid()
  typedBySid.set(sid, text.value)
  saveDraft(sid, text.value)
}

// 文本变空＝发出去了/被清空：对应草稿删掉。非空的变化不在这里落盘（见 onComposerInput），
// 所以程序性恢复草稿不会被误记成「用户输入」。
watch(text, v => {
  if (v.trim()) return
  const sid = draftSid()
  typedBySid.set(sid, '')
  clearDraft(sid)
})

watch(currentSessionId, (sid, prev) => {
  // 先把防抖窗口里的最后一次输入写进旧会话，再换到目标会话的草稿
  flushDraft()
  const left = String(text.value || '')
  const typed = typedBySid.get(prev || '') || ''
  // left 里除了用户打的字，还可能有引擎刚拼进去的未发插话：按「输入框文本优先、队列条目不动」
  // 的规则，只把属于用户输入的那段扣掉，剩下的原样搬到新会话输入框
  let recovered = left
  if (typed) {
    if (left === typed) recovered = ''
    else if (left.startsWith(typed)) recovered = left.slice(typed.length).trim()
    else if (left.includes(typed)) recovered = left.replace(typed, '').trim()
  }
  const stored = readDraft(sid || '')
  const next = [recovered, stored].filter(Boolean).join('\n')
  typedBySid.set(sid || '', next)
  if (next !== text.value) text.value = next
  if (recovered) saveDraft(sid || '', next)
})

// ==================== 目标模式（移动壳） ====================
// 一句话创建：输入框有正文就直接建目标并开跑（PC 是按钮/命令取正文，同一条口径）。
// 建目标只有「这件事要做到什么」这一件事，没有验收标准草案要审——建完就往下跑。
const startGoalNowM = async () => {
  const obj = String(text.value || '').trim()
  if (!obj) { message.warning('先在输入框写一句这件事要做到什么'); return null }
  // 计划 × 目标互斥（每一轮只能一个模式提问）：定为目标这一句走目标模式，挂着的计划标记当场收掉（静默）
  if (planModeOn.value) setPlanMode(false)
  // 先清框、后建目标（与 PC 同口径）：建目标是一次异步请求（建行 + 框架同步 + 起首轮），
  // 等它回来再清，用户会盯着满框文字以为没发出去
  text.value = ''
  const g = await startGoal(obj)
  // 建失败就把那句还回来（这期间没打新字才还，不覆盖用户新写的东西）
  if (!g && !String(text.value || '').trim()) text.value = obj
  return g
}
/** 「+」→ 本轮模式里那颗「定为目标」：先把 sheet 收掉再走同一条创建口——
 *  接下来要看的是消息流和输入卡上方那条目标条，sheet 压在上面正好挡住。 */
const onGoalFromSheet = () => {
  attachOpen.value = false
  return startGoalNowM()
}
// 技能正文弹窗：按名字现取清单里的那条（存快照会让停用/恢复后的按钮停在旧状态）
const skillDocEntry = computed(() => skillList.value.find(s => s.name === skillDoc.value) || {})

// ==================== 智能体提问面板（替换输入卡） ====================
// 与 PC 壳同语义：存在挂起提问时输入卡整块换成提问面板，答复后回归、问答记录留在气泡原位。
// 触屏没有 Tab/↑↓ 键盘导航，直接点选即可。
const pendingAsk = computed(() => {
  const list = messages.value
  for (let i = list.length - 1; i >= 0; i--) {
    const m = list[i]
    if (m && m.role === 'ai' && m.ask) return m
  }
  return null
})
// 排在当前卡之后的待答卡（与 PC 同一份队列语义：并行调用能同一轮挂出两张提问卡）
const mAskQueueCount = computed(() => ((pendingAsk.value && pendingAsk.value.askQueue) || []).length)
// 一卡多问：当前翻页 + 当前题 + 超时倒计时（已答计数走引擎 askAnsweredCount，与 PC 同一份判据）
const mAskPage = ref(0)
const mCurAsk = computed(() => {
  const a = pendingAsk.value?.ask
  if (!a || !a.questions.length) return { topic: '', question: '', options: [], multi: false }
  return a.questions[Math.min(mAskPage.value, a.questions.length - 1)] || { topic: '', question: '', options: [], multi: false }
})
// 底部那句提示：措辞与判据都在引擎那一份（askHintText），与 PC 一字不差；「已提交」态是移动壳自己多带的一句
const mAskHint = computed(() => {
  const a = pendingAsk.value?.ask
  if (!a) return ''
  if (a.answered) return '已提交，模型继续中…'
  return askHintText(a, mAskPage.value)
})
const mAskNow = ref(Date.now())
let mAskTimer = null
const mAskRemaining = computed(() => {
  const a = pendingAsk.value?.ask
  if (!a || !a.deadline) return 0
  return Math.max(0, a.deadline - mAskNow.value)
})
const mAskExpired = computed(() => {
  const a = pendingAsk.value?.ask
  return !!(a && a.deadline && !a.answered && mAskRemaining.value <= 0)
})
const mAskCountdownText = computed(() => {
  const a = pendingAsk.value?.ask
  if (!a || !a.deadline || a.answered) return ''
  const s = Math.ceil(mAskRemaining.value / 1000)
  const mm = String(Math.floor(s / 60)).padStart(2, '0')
  const ss = String(s % 60).padStart(2, '0')
  return mm + ':' + ss
})
watch(() => pendingAsk.value?.ask, (a) => {
  mAskPage.value = 0
  // 挂卡先对表：后台标签页的 1s 心跳会被节流到分钟级，不校准则首屏倒计时按旧值算多出几分钟
  if (a && a.deadline) {
    mAskNow.value = Date.now()
    if (!mAskTimer) mAskTimer = setInterval(() => { mAskNow.value = Date.now() }, 1000)
  }
  else if (mAskTimer) { clearInterval(mAskTimer); mAskTimer = null }
}, { flush: 'post' })
watch(mAskExpired, (exp) => { if (exp && mAskTimer) { clearInterval(mAskTimer); mAskTimer = null } })
// 「关键词：说明」拆两段（关键词加粗、说明弱化）；无冒号时整句作关键词
const askOptionParts = (op) => {
  const s = String(op || '')
  const i = s.search(/[：:]/)
  return i > 0 ? { kw: s.slice(0, i), rest: s.slice(i + 1).replace(/^[：:]\s*/, '') } : { kw: s, rest: '' }
}
// 选完本题后跳到下一道未答题；都答完则停在末题（等待自动提交）。「答了没」只问引擎那一份判据
const advanceM = (page) => {
  const a = pendingAsk.value?.ask
  if (!a) return
  const next = askNextUnanswered(a, page)
  mAskPage.value = next >= 0 ? next : a.questions.length - 1
}
// 点一个候选：单选=记录并自动跳下一题；多选=就地勾上/取消、留在本题（触屏同样不跳题，
// 勾完一个就翻页会让用户以为本题已答完）
const onPickM = (oi) => {
  const m = pendingAsk.value
  if (!m || !m.ask || m.ask.busy || m.ask.answered || mAskExpired.value) return
  pickAskOption(m, mAskPage.value, oi)
  if (mCurAsk.value.multi) return
  advanceM(mAskPage.value)
}
// 确认某题自定义答案：回车确认并跳下一题；失焦只确认不跳题（避免打字后点选项时记错题）。
// 多选题不跳题——自定义那行在多选里只是其中一个勾选项
const commitCustomM = (page, doAdvance) => {
  const m = pendingAsk.value
  if (!m || !m.ask || m.ask.busy || m.ask.answered || mAskExpired.value) return
  commitAskCustom(m, page)
  const q = m.ask.questions[page]
  if (doAdvance && q && !q.multi && askQuestionAnswered(m.ask, page)) advanceM(page)
}
// 整卡都是单选且都答过 → 自动提交（提交后 busy/answered 置位，条件不再满足，只触发一次）；
// 含多选题的卡永不自动提交，等用户点提交
watch(() => {
  const a = pendingAsk.value?.ask
  return !!(a && !a.busy && !a.answered && !mAskExpired.value && askAutoSubmittable(a))
}, (done) => { if (done) askSubmitAll(pendingAsk.value) })

// ==================== 手动压缩上下文（/compact 的移动入口） ====================
// 移动壳没有 / 命令面板，入口落在「模型与思考」sheet 的上下文区；
// 压缩记录以分隔线留在对话流里（判据、摘要面板数据源都在引擎，与 PC 同一份）
const csumInstrOpen = ref(false)
const csumInstr = ref('')
const applyRecompact = async () => {
  // 压完了才收起输入行：没得压/失败的原因引擎已就地提示，输入留着方便改一句再试
  if (await recompactWith(csumInstr.value.trim())) csumInstrOpen.value = false
}

// 工具条那颗模型名不再在 JS 里硬截：过去截到 10 字让药丸宽度恒定，也把 CSS 那颗省略号
// 变成从不生效的死代码（缩不动的是药丸本身，见 .m-tool 的 min-width）。宽度交给 CSS 收。
const hasChips = computed(() => planModeOn.value || pendingImages.value.length || pendingFiles.value.length
  || pickedSkills.value.length || pendingMentions.value.length || pendingHistoryRefs.value.length)

const ask = q => { text.value = q; nextTick(send) }

// ==================== 交互细节 ====================
const activeIdx = ref(null)
const preview = reactive({ list: [], idx: 0 })
const openPreview = (list, idx) => { preview.list = list || []; preview.idx = idx || 0 }
const closePreview = () => { preview.list = []; preview.idx = 0 }

// ==================== 图片查看手势（逻辑在 h5/mobilechat/useMobileLightbox.js） ====================
// 手机上要能看清截图/表格：双指缩放 1–4x、双击 1x↔2x、放大后单指拖动、1x 左右滑切换、下滑关闭。
const lbStack = useMobileLightbox({ preview, closePreview })
const {
  lbImgEl, lbScale, lbDragging, lbImgStyle,
  lbDown, lbMove, lbUp, lbNav, onLightboxClick, lbBack, unbind: unbindLightbox
} = lbStack


// 输入框粘贴：文件与图片挂成待发送附件，整段长文本转成「粘贴的文本」附件（短粘贴照常内联，可继续编辑）
const onComposerPaste = e => { if (takePastedFiles(e)) return; takePastedText(e) }
// 粘贴卡片点开看全文：正文只在内存里（随问答落库的是名称/体积），
// 刷新后的历史卡片没有它 —— 明确说明，而不是点一下没反应
const pasteView = reactive({ open: false, name: '', text: '' })
const openPasteView = a => {
  if (!a) return
  if (!a.text) { message.info('这条粘贴文本的正文未随历史记录保留，无法回看'); return }
  pasteView.name = a.name
  pasteView.text = a.text
  pasteView.open = true
}

const copyAnswer = m => copyText((m?.content || '').trim())
const copyUserMessage = m => copyText((m?.content || '').trim())

// 会话切换：引擎的 switchSession 会同步 URL 与历史（含流式中会话的活流接回）
const onSelectSession = async sid => {
  sessionsOpen.value = false
  if (sid !== currentSessionId.value) await engine.switchSession(sid)
}
const onNewChat = async () => { sessionsOpen.value = false; await createNewSession() }

// 壳外页面跳转（个人设置/帮助中心）：这些页面本就在窄屏白名单里（DesktopOnlyGuard），
// 移动壳过去只需给入口——落在 AppLayout 的 H5 外壳形态（顶栏标题随路由，左上角菜单仍是
// 这张会话 sheet，见 AppLayout 的 mobileShell 分支），不会掉回 PC 抽屉
const onGoPage = path => { closeSheets(); router.push(path).catch(() => {}) }

// 单轮操作（消息操作行的「⋯」）：先标选中（操作行保持可见，看得出在操作哪一条），再开 sheet。
// 目标下标记在 roundIdx 上、sheet 只读它——不读 activeIdx：sheet 关掉后用户上翻，选中态变化不该影响已关闭的 sheet
const openRound = i => { activeIdx.value = i; roundIdx.value = i; roundOpen.value = true }

// ==================== 过程回放（事件账本） ====================
// 顶栏入口=这个会话最近几轮跑了什么；单轮 sheet 的入口=只看那一轮（带消息的 turnId）。
// 从单轮过来先收掉操作 sheet：两层面板叠着没有意义，用户此刻要看的是过程不是操作项
const eventsOpen = ref(false)
const eventsTurnId = ref('')
// 对照视图的那一半：从单轮 sheet 进来时带上了那条回答与它的问题
const eventsMsg = ref(null)
const eventsQuestion = ref('')
const openEvents = (turnId, msg, question) => {
  eventsTurnId.value = typeof turnId === 'string' ? turnId : ''
  eventsMsg.value = eventsTurnId.value ? (msg || null) : null
  eventsQuestion.value = eventsTurnId.value ? (question || '') : ''
  eventsOpen.value = true
}
const openRoundEvents = turnId => {
  roundOpen.value = false
  const mi = roundIdx.value
  const ai = messages.value[mi]
  let q = ''
  for (let i = mi - 1; i >= 0; i--) {
    const r = messages.value[i]?.role
    if (r === 'user') { q = messages.value[i].content || ''; break }
    if (r === 'assistant' || r === 'ai') break
  }
  openEvents(turnId, ai, q)
}

// ==================== 会话内查找 ====================
// 与 PC 的 Ctrl/⌘+F 是同一份实现（src/chat/useChatSearch.js）：行契约统一为 [data-row-index]
// （MobileMsgRow 已带），高亮共用全局 app.css 的 ::highlight(chat-search)。
// 差异只在入口——手机没有组合键，顶栏给一个按钮。
const {
  searchOpen, searchQuery, searchPos, searchInputRef, matchedIdxs, searchPosShown,
  openSearch, closeSearch, gotoMatch
} = useChatSearch({
  boxRef: box,
  messages: () => messages.value
})

// ==================== 新问题置顶（移动等价实现） ====================
// 桌面版靠「尾随留白」把贴底落点抬到最后一条问题的顶部（ChatPage.vue 的 updateTailSpacer）。
// 移动端刻意不做留白：一屏只放得下 1-2 条，补足往往需要近一屏的空白，用户上翻回看历史时
// 会在内容尾拖着一大块空白，观感像"消息丢了"；且那套算法每次重渲染都要 getBoundingClientRect
// 反推一次，手机上更容易掉帧。
// 等价做法：用户消息出现的那一刻直接把它送到容器顶端 —— 效果一致，且不依赖测量。
let lastPinnedIdx = -1
const pinLatestQuestion = async () => {
  const list = messages.value
  const idx = list.length - 1
  const m = list[idx]
  if (!m || m.role !== 'user' || idx === lastPinnedIdx) return
  lastPinnedIdx = idx
  await nextTick()
  box.value?.querySelector(`[data-row-index="${idx}"]`)?.scrollIntoView({ block: 'start' })
  // 发新问题即宣告"我要看这一轮"：答案流出后继续跟随（否则上翻过的用户会看不到半截回答）
  stickToBottom.value = true
}
watch(() => messages.value.length, pinLatestQuestion)

// 切走会话/清空选中：操作行回到「最新一条可见」的默认态，滚动恢复跟随
watch(currentSessionId, () => {
  activeIdx.value = null
  stickToBottom.value = true
  lastPinnedIdx = -1
  searchPos.value = 0   // 换会话后查找从头开始，避免停在上一个会话的偏移上
})

// 来源详情（移动端用 sheet 展示，替代 PC 的弹窗）
const src = reactive({ visible: false, title: '', snippet: '', content: '', images: [], url: '', loading: false })
// 「状态与来源」里点「等你作答 / 等你批准」那一行：先关掉这层 sheet（底下就是裁决区），
// 审批卡长在气泡里的那一种再滚到那张卡。落点找不到就不动，不假装跳转。
function focusHitlM (kind) {
  refOpen.value = false
  if (kind !== 'approval') return
  nextTick(() => {
    const el = box.value && box.value.querySelector('.approval')
    if (el) el.scrollIntoView({ block: 'center', behavior: 'smooth' })
  })
}

// 通知深链落到审批卡：引擎挂好卡后回调这里，滚到那一张并闪一圈（不新增常驻 UI）
function revealApprovalCard (id) {
  nextTick(() => {
    const key = String(id || '')
    const safe = (typeof CSS !== 'undefined' && CSS.escape) ? CSS.escape(key) : key
    const el = box.value && box.value.querySelector('.approval[data-approval-id="' + safe + '"]')
    if (!el) return
    el.scrollIntoView({ block: 'center', behavior: 'smooth' })
    el.classList.remove('flash')
    void el.offsetWidth
    el.classList.add('flash')
    setTimeout(() => el.classList.remove('flash'), 1800)
  })
}

/** 外部来源（联网 / MCP）：只展示摘要与原网页，不去拉知识块原文 */
function fillExternalSource(s) {
  src.title = (s.siteName || (s.origin === 'MCP' ? 'MCP 来源' : '联网来源')) + (s.title ? ' §' + s.title : '')
  src.snippet = s.snippet || '（该来源未提供摘要）'
  src.url = s.url || ''
}

/** 站内知识块来源：先给标题与片段，再拉原文（失败就停在片段上） */
async function fillKnowledgeSource(s) {
  src.title = (s.fileName || (s.docId ? '来源文档不可用' : '手动补充的知识')) + (s.title ? ' §' + s.title : '')
  src.snippet = s.snippet || '（无原文片段）'
  src.images = Array.isArray(s.images) ? s.images : []
  src.loading = true
  try {
    const r = await getKnowledgeDetail(s.knowledgeId)
    if (r.success && r.data) {
      src.content = r.data.content || ''
      if (Array.isArray(r.data.images)) src.images = r.data.images
      if (r.data.title) src.title = (s.fileName || '来源') + ' §' + r.data.title
    }
  } catch (e) { /* 接口失败回退 snippet */ } finally { src.loading = false }
}

const openSourceDetail = async s => {
  if (!s) return
  src.visible = true
  src.url = ''
  src.images = []
  src.content = ''
  src.loading = false
  if (s.origin === 'WEB' || s.origin === 'MCP') { fillExternalSource(s); return }
  await fillKnowledgeSource(s)
}

// 反馈：移动端用 sheet（可选补充说明）
const fb = reactive({ open: false, rating: 1, text: '', busy: false, msg: null })
const submitFeedback = (m, rating) => {
  if (m.fb != null) { message.warning('同一回答只能评价一次'); return }
  fb.msg = m; fb.rating = rating; fb.text = ''; fb.open = true
}
const doFeedback = async () => {
  const m = fb.msg
  if (!m || !m.messageId) { message.warning('该回答不可反馈'); return }
  fb.busy = true
  try {
    const r = await apiSubmitFeedback(m.messageId, fb.rating, fb.text.trim())
    if (r.success) { m.fb = fb.rating; message.success('感谢反馈'); fb.open = false }
    else message.error(r.msg || '提交失败')
  } catch (e) { message.error(e.message || '提交失败') } finally { fb.busy = false }
}

// 编辑重发（全屏编辑，正文可改；随行的技能/@/历史/深度思考沿用原轮）
const edit = reactive({ open: false, idx: null, mid: '', text: '' })
const startEdit = mi => {
  const m = messages.value[mi]
  if (!m || m.role !== 'user') return
  if (loading.value) { message.warning('当前正在回答，请先停止或稍候'); return }
  if (!m.messageId) { message.warning('该消息尚未落库，暂不能编辑重发'); return }
  edit.idx = mi; edit.mid = m.messageId; edit.text = m.content || ''; edit.open = true
}
const closeEdit = () => { edit.open = false; edit.idx = null; edit.mid = ''; edit.text = '' }
// 编辑态按下标定位，而切会话/新建/切分支/删当前会话都会整体替换消息列表。不绑回原消息
// 就会让全屏编辑开在另一个会话的第 N 条上，确认时把新分支建在错的会话里
watch(messages, () => {
  if (edit.idx == null) return
  if ((messages.value[edit.idx] || {}).messageId !== edit.mid) closeEdit()
})

// ==================== 两个全屏覆盖层接进 sheet 栈 ====================
// 图片查看与全屏编辑不是 BottomSheet（整屏、无抓手，形状不同），但同样得吃系统返回键，
// 所以按同一套 API 各登记一层。baseZ 与它们各自的 CSS 对齐（1300 / 1250），
// 保证「后开的在上面」与「后开的先关」是同一个顺序——事件 sheet 里点图就是这种叠法。
// 图片查看层接进 sheet 栈（返回键先复位缩放再关闭）
lbStack.bindSheetStack(addSheet, removeSheet)
let editToken = 0
watch(() => edit.open, v => {
  if (v && !editToken) editToken = addSheet(closeEdit, 1250)
  else if (!v && editToken) { removeSheet(editToken); editToken = 0 }
})
const confirmEdit = () => {
  const mi = edit.idx
  const old = mi != null ? messages.value[mi] : null
  const txt = edit.text.trim()
  if (!old || old.role !== 'user') { closeEdit(); return }
  if (!txt) { message.warning('内容不能为空'); return }
  if (txt === old.content) { closeEdit(); return }   // 无改动：不产生新分支
  if (loading.value) { message.warning('当前正在回答，请先停止或稍候'); return }
  const editMessageId = old.messageId
  if (!editMessageId) { message.warning('该消息尚未落库，暂不能编辑重发'); return }
  closeEdit()
  const skills = Array.isArray(old.skills) ? old.skills : []
  const historyRefs = Array.isArray(old.historyRefs) ? old.historyRefs : []
  const deep = !!old.deepThink
  const atts = Array.isArray(old.attachData) ? old.attachData : []
  const attsMeta = Array.isArray(old.attachments) ? old.attachments : []
  const mentionsNew = Array.isArray(old.mentions) ? old.mentions : []
  const imgsAll = old.images || []
  const imgs = imgsAll.filter(u => String(u).startsWith('data:'))
  messages.value = messages.value.slice(0, mi)
  const verN = (old.variantCount || 1) + 1
  const nu = reactive({
    role: 'user', content: txt, images: imgsAll, attachments: attsMeta, attachData: atts,
    skills, mentions: mentionsNew, historyRefs, deepThink: deep,
    time: Date.now(), messageId: null, variantCount: verN, variantIndex: verN
  })
  messages.value.push(nu)
  streamAnswer(txt, imgs, null, false, 1, deep, atts, skills, mentionsNew, null, historyRefs, editMessageId, nu)
}

// 流式结束后补画 mermaid（v-html 之后；流式期间围栏是半截代码，画必然失败）
watch([messages, loading], async () => {
  if (loading.value) return
  await nextTick()
  if (box.value) enhanceDiagrams(box.value).catch(() => {})
})

// 设备形态自检：从移动壳被拖大到桌面宽度（或触屏变鼠标）时回到 PC 布局。
// 只在 Android/iPad 分屏等真实场景兜底；桌面用户永远不会进到这里（守卫已拦）。
const onViewportChange = () => { if (!preferMobileShell()) router.replace({ path: '/chat' }).catch(() => {}) }

onMounted(async () => {
  window.addEventListener('resize', onViewportChange, { passive: true })
  // 移动壳不挂 AppLayout 工作台外壳，跨页签订阅得自己挂一份（幂等）：
  // 不挂的话同一个浏览器里 PC 页签改了列表，手机形态这一栏要刷新才跟得上
  startSessionTabSync()
  refreshSetupGuide()   // 空态引导卡状态（TTL 15s 去重；PC 由 AppLayout/ChatPage 触发，移动壳不经那边）
  await ready()
  autosize()
})
onUnmounted(() => {
  window.removeEventListener('resize', onViewportChange)
  stopSessionTabSync()
  // 提问卡秒表只由 watcher 摘除，而 watcher 随组件卸载停止——卸载后没人能停它，
  // 1s 心跳永续空转（写已死的 ref）直到整页刷新
  if (mAskTimer) { clearInterval(mAskTimer); mAskTimer = null }
  // 全屏层随页面走：栈里不能留死条目，否则下一次返回会去关一个已经不存在的界面
  unbindLightbox()
  if (editToken) { removeSheet(editToken); editToken = 0 }
})

// ==================== 子视图的开关收口 ====================
// 子组件不直接给注入的 ref 赋值：所有开关都经这里的方法，模板里写 closeXxx()/toggleXxx()。
const closeSheet = key => {
  if (key === 'sessions') sessionsOpen.value = false
  else if (key === 'model') modelOpen.value = false
  else if (key === 'attach') attachOpen.value = false
  else if (key === 'ref') refOpen.value = false
  else if (key === 'notif') notifOpen.value = false
  else if (key === 'round') roundOpen.value = false
  else if (key === 'events') eventsOpen.value = false
}
const closeSource = () => { src.visible = false }
const closeCompactSummary = () => { compactSummaryOpen.value = false }
const toggleCsumInstr = () => { csumInstrOpen.value = !csumInstrOpen.value }
const closeCsumInstr = () => { csumInstrOpen.value = false }
const closePasteView = () => { pasteView.open = false }
const closeFeedback = () => { fb.open = false }
const closeGoalEdit = () => { goalEditing.value = false }
const closeGoalActions = () => { goalActionsOpen.value = false }
const askGoalCancel = () => { goalCancelAsk.value = true }
const unaskGoalCancel = () => { goalCancelAsk.value = false }
const closeGoalViewer = () => { goalViewerOpen.value = false }
const closeDelivery = () => { deliveryOpen.value = false }
const toggleTodo = () => { todoOpen.value = !todoOpen.value }
const openModel = () => { modelOpen.value = true }
const openAttach = () => { attachOpen.value = true }
const askPagePrev = () => { if (mAskPage.value > 0) mAskPage.value-- }
const askPageNext = () => {
  const qs = (pendingAsk.value && pendingAsk.value.ask && pendingAsk.value.ask.questions) || []
  if (mAskPage.value < qs.length - 1) mAskPage.value++
}

const pageCtx = {
  // 引擎态（输入区与覆盖层都要）
  text, canSend, send, stop, messages, loading, currentSessionId, currentSessionTitle, panelAi,
  steerQueue, sendSteer, editSteer, dropSteer,
  deepThinkOn, effectiveModelLabel, showRelatedSuggestions, regenerate, switchBranch, variantSwitching,
  resolveApproval, askSubmitAll, createNewSession, pendingImages, pendingFiles, pickedSkills, pendingMentions,
  pickAskOption, commitAskCustom, askOptionPicked, askCustomPicked, askQuestionAnswered,
  askAnsweredCount, askNextUnanswered, askAutoSubmittable, askHintText,
  pendingHistoryRefs, toggleSkill, removePendingImage, removePendingFile, removeMention, removeHistoryRef,
  skillDoc, loadSkills, skillList, takePastedFiles, takePastedText, ignoreAsk,
  planModeOn, setPlanMode, submitPlanApproval, revisePlanInPlace, continuePlanConversation,
  pendingPlan, curPlanCard, planExpired, planCountdownText,
  approvalNow,
  sessionGoal, goalStateLabel, goalStateClass, startGoal,
  goalBarVisible, goalBarMeta, goalBarError, goalRoundLine, goalProgressPercent,
  goalCanPause, goalCanResume, goalCanEdit, goalCanCancel, goalCanClearRecord,
  goalTerminalCard, goalTerminalTitle, goalTerminalNote, goalVersionLabel, goalTurnStreaming, runGoalAction,
  goalDelivery, deliveryPackages, deliveryCardOfMessage, downloadDeliveryZip,
  artifactPendingOf, freshDeliveryOf,
  goalEditing, goalEdit, goalEditBusy, goalEditSaveable, startGoalInlineEdit, saveGoalEdit,
  sessionTodos, todoSummary, todoBarVisible,
  historyError, retryHistory,
  compacting, manualCompacting, compactNotice, compactContext, compactDividerAt, liveCompactAt,
  compactSummaryOpen, compactSummary, compactSummaryLoading, openCompactSummary, recompactWith,
  // 页内局部态
  sessionsOpen, modelOpen, attachOpen, refOpen, notifOpen, roundOpen, roundIdx, eventsOpen,
  eventsTurnId, eventsMsg, eventsQuestion, src, csumInstr, csumInstrOpen, pasteView, fb, edit,
  preview, todoOpen, mAskPage, mAskQueueCount, mCurAsk, mAskHint, mAskExpired, mAskCountdownText,
  mGoalElapsedText,
  // 目标与计划域
  goalActionsOpen, goalCancelAsk, goalViewerOpen, deliveryOpen, deliveryTarget,
  mGoalRounds, mGoalNextVersion,
  openDelivery, onRefDelivery, onRefEvents, openGoalActions, actFromGoalSheet, onGoalViewerAction,
  jumpToGoalTurn,
  planViewer, openPlanViewer, closePlanViewer, viewerMsgLive, viewerProgress, viewerAdjusts,
  onViewerStop, onViewerAdjust, onViewerLocateSource, locateReplanned, locatePlanSource,
  planAdjust, openPlanAdjust, closePlanAdjust, submitPlanAdjust,
  onViewerApprove, onViewerRevise, onViewerSupersede,
  // 灯箱域
  lbDown, lbMove, lbUp, lbNav, onLightboxClick, lbDragging, lbImgStyle, lbScale,
  // 页内动作
  onComposerInput, onComposerPaste, openPasteView, openPreview, closePreview,
  onSelectSession, onNewChat, onGoPage, openSourceDetail, openRoundEvents, applyRecompact,
  doFeedback, confirmEdit, closeEdit, focusSpawn, focusHitlM, onPickM, commitCustomM,
  // 子视图开关收口
  closeSheet, closeSource, closeCompactSummary, toggleCsumInstr, closeCsumInstr,
  closePasteView, closeFeedback, closeGoalEdit, closeGoalActions, askGoalCancel, unaskGoalCancel,
  closeGoalViewer, closeDelivery, toggleTodo, openModel, openAttach, askPagePrev, askPageNext,
  // 纯函数
  pasteTitle, pasteSub, fmtTokens, renderMd, prepKnowledgeContent, copyText
}
provide('mcPageCtx', pageCtx)
</script>

<style scoped src="./mobilechat/MobileChatPage.css"></style>
