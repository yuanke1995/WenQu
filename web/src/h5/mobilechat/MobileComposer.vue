<template>
  <!-- ==================== 输入区 ==================== -->
  <footer class="m-composer">
    <!-- 本轮随行内容 chips -->
    <div v-if="hasChips" class="m-chips">
      <!-- 计划模式开启态：工具条上不再有那颗药丸，这一排就是唯一会说「下一轮先出计划」的地方。
           名字与 PC 正文里那颗 chip 同一个词（「计划」），× 即关闭。发送即消费，chip 与这一排
           其它本轮内容一起退场（见引擎 send）。 -->
      <span v-if="teamEnabled" class="m-chip m-chip-team">
        智能体团队<button class="m-chip-del" type="button" title="关闭智能体团队" @click="closeTeam()">×</button>
      </span>
      <span v-if="planModeOn" class="m-chip m-chip-plan">
        计划<button class="m-chip-del" type="button" title="关闭计划模式" @click="setPlanMode(false)">×</button>
      </span>
      <span v-for="(p, i) in pendingImages" :key="'img' + i" class="m-chip m-chip-img">
        <img :src="p.dataUrl" alt="" @click="openPreview(pendingImages.map(x => x.dataUrl), i)" />
        <button class="m-chip-del" type="button" title="移除" @click="removePendingImage(i)">×</button>
      </span>
      <template v-for="(f, i) in pendingFiles" :key="'f' + i">
        <span v-if="f.paste" class="m-paste" @click="openPasteView(f)">
          <file-text-outlined class="m-paste-ic" />
          <span class="m-paste-txt">
            <span class="m-paste-name">{{ pasteTitle(f.name) }}</span>
            <span class="m-paste-sub">{{ pasteSub(f) }}</span>
          </span>
          <button class="m-chip-del" type="button" title="移除" @click.stop="removePendingFile(i)">×</button>
        </span>
        <span v-else class="m-chip">
          {{ f.uploading ? '上传中…' : f.name }}<button class="m-chip-del" type="button" title="移除" @click="removePendingFile(i)">×</button>
        </span>
      </template>
      <span v-for="s in pickedSkills" :key="'s' + s" class="m-chip m-chip-skill">
        技能 · {{ s }}<button class="m-chip-del" type="button" title="移除" @click="toggleSkill(s)">×</button>
      </span>
      <span v-for="(mm, i) in pendingMentions" :key="'m' + i" class="m-chip m-chip-mention">
        {{ mm.name || mm.id }}<button class="m-chip-del" type="button" title="移除" @click="removeMention(i)">×</button>
      </span>
      <span v-for="(h, i) in pendingHistoryRefs" :key="'h' + i" class="m-chip">
        历史 · {{ (h.digest || h.messageId).slice(0, 8) }}<button class="m-chip-del" type="button" title="移除" @click="removeHistoryRef(i)">×</button>
      </span>
    </div>

    <!-- 子智能体药丸（与 PC 标题栏那一颗同一份组件，触屏形态点开走底部 sheet）：
         放在输入卡正上方而不是顶栏——顶栏那六个图标已经挤满，而这一条只在跑轮的那几分钟里出现，
         是「此刻正在发生什么」，与目标条同一族（目标条也常驻在这儿）。 -->
    <SubagentPill mobile :msg="panelAi" @focus="focusSpawn" />

    <!-- 深度执行条（常驻摘要条，与 PC 那一条同一套词汇与判据）：横跨多轮的目标不属于哪一颗气泡，
         所以常驻在输入卡正上方。第一行只留身份 + 主行动（暂停/继续）+「更多」，
         轮次与提示落到第二行——触屏没有 hover，PC 收在悬浮里的东西在这儿必须落在地上。
         「更多」进底部 sheet：修改原文、看过程、取消（结束并留痕）、删除记录（仅终态）。 -->
    <div v-if="goalBarVisible" class="m-goalbar" data-goal-bar>
      <div class="m-gb-row">
        <!-- 状态药丸读的就是引擎那一份词（只读，不可点）：在跑还是停住/让位，一眼分得开 -->
        <span class="m-gb-pill" :class="'st-' + goalStateClass" :title="goalBarMeta">
          <aim-outlined class="m-gb-ic" />{{ goalStateLabel }}
        </span>
        <span class="m-gb-objective">{{ sessionGoal.objective }}</span>
        <span class="m-gb-ver">{{ goalVersionLabel }}</span>
        <button v-if="goalCanPause" type="button" class="m-gb-btn" :disabled="sessionGoal.busy"
                title="暂停执行（可以再继续）" aria-label="暂停执行（可以再继续）" @click="runGoalAction('pause')"><pause-circle-outlined /></button>
        <button v-else-if="goalCanResume" type="button" class="m-gb-btn" :disabled="sessionGoal.busy"
                title="继续执行" aria-label="继续执行" @click="runGoalAction('resume')"><play-circle-outlined /></button>
      </div>
      <div class="m-gb-progress">
        <span class="m-gb-round">{{ goalRoundLine }}</span>
        <span v-if="mGoalElapsedText" class="m-gb-extra">{{ mGoalElapsedText }}</span>
        <span v-if="goalProgressPercent != null" class="m-gb-budget">
          <span class="m-gb-track" :title="'预算已用 ' + goalProgressPercent + '%'"><i :style="{ width: goalProgressPercent + '%' }" /></span>
          <span>{{ goalProgressPercent }}%</span>
        </span>
        <button v-if="goalDelivery" type="button" class="m-gb-dlv"
                :title="'打开交付包：' + goalDelivery.fileCount + ' 件'"
                @click="openDelivery(goalDelivery)">产出 {{ goalDelivery.fileCount }} 件</button>
        <span v-if="goalBarError" class="m-gb-error" role="alert">{{ goalBarError }}</span>
        <span v-else-if="goalBarMeta" class="m-gb-meta">{{ goalBarMeta }}</span>
        <!-- 第二行只留元信息 + 「更多」；修改/过程/取消/删除记录全进底部 sheet -->
        <button type="button" class="m-gb-more" title="更多执行操作" aria-label="更多执行操作"
                @click="openGoalActions">更多</button>
      </div>
    </div>

    <!-- 任务清单：本会话最近一次 writeTodo 的整表快照，坐在输入卡正上方，与 PC 同一列同一顺序
         （先看还差几步，再看整件事推到哪；插话队列仍排在它下面——那是「还没发出去的话」，离输入框最近）。
         默认收成一行计数：触屏没有 hover，PC 藏进悬浮的东西在这儿必须落在地上，
         而清单摊开常有十行，会常驻吃掉输入区上方那一屏。显隐与计数判据吃引擎那一份。 -->
    <div v-if="todoBarVisible" class="m-todo" :class="{ open: todoOpen }">
      <button class="mt-head" type="button" :title="todoOpen ? '收起任务清单' : '展开任务清单'"
              @click="toggleTodo()">
        <ordered-list-outlined class="mt-ico" />
        <span class="mt-label">任务清单</span>
        <span class="mt-count">{{ todoSummary }}</span>
        <caret-right-outlined class="mt-caret" :class="{ open: todoOpen }" />
      </button>
      <div v-show="todoOpen" class="mt-list">
        <div v-for="(t, ti) in sessionTodos.items" :key="ti" class="mt-item" :class="t.status">
          <!-- 进行中且本轮还在跑：框里换成转圈 + 整行底色 + 「执行中」文字（与 PC 同一套判据）。
               转圈仍要坐在这个框里：这一列其余行都是方框，裸图标会在框的位置留一个洞。
               本轮已停时不给转圈——清单是快照，停掉的那一项再转下去就是撒谎。 -->
          <span class="mt-box" :class="{ run: t.status === 'doing' && loading }">
            <loading-outlined v-if="t.status === 'doing' && loading" spin />
            <template v-else>{{ t.status === 'done' ? '✓' : (t.status === 'failed' ? '✕' : '') }}</template>
          </span>
          <span class="mt-txt">{{ t.content }}</span>
          <span v-if="t.status === 'doing' && loading" class="mt-run-tag">执行中</span>
        </div>
      </div>
    </div>

    <!-- 插话队列：跑着的这一轮里发出去的话先落在这里排队，<b>没点「立即发送」就是还没发出去</b>。
         吃的是引擎那份 steerQueue（与 PC 同一状态、同一组动作），条目里的状态文字也同词。
         刻意不搬 PC 的拖动排序：触屏没有可靠的 HTML5 拖拽，而顺序只影响收尾结算的发出次序，
         入队序已经是对的，做不出「排得更快」就别加一颗拖不动的把手。
         版式是文字一行、动作一行：360px 屏上把三颗 44px 热区挤到文字同一侧会吞掉整句话。 -->
    <div v-if="steerQueue.length" class="m-steer">
      <div v-for="(it, qi) in steerQueue" :key="qi" class="ms-item"
           :class="{ sending: it.sending, deferred: it.deferred, awaiting: it.awaiting, queued: it.queued }">
        <div class="ms-txt">{{ it.text }}</div>
        <div class="ms-foot">
          <span v-if="it.deferred" class="ms-state">本轮结束后自动发出</span>
          <span v-else-if="it.sending" class="ms-state">发送中…</span>
          <span v-else-if="it.awaiting" class="ms-state">已送出，等这一轮听到</span>
          <span v-else-if="it.queued" class="ms-state">{{ it.lastError || '排队中：等待送达' }}</span>
          <template v-if="!it.deferred && !it.sending && !it.awaiting">
            <button class="ms-act ghost" type="button" title="丢弃这条" aria-label="丢弃这条" @click="dropSteer(it)"><delete-outlined /></button>
            <button class="ms-act" type="button" title="取回输入框改" aria-label="取回输入框改" @click="editSteer(it)"><edit-outlined /></button>
            <button class="ms-go" type="button" @click="sendSteer(it)">立即发送</button>
          </template>
        </div>
      </div>
    </div>

    <!-- 智能体提问面板（一卡多问）：当前会话有挂起提问时整块替换输入卡。
         触屏直接点选；逐题翻页、底部一次提交；答复后面板撤下、输入卡回归，问答记录留在气泡原位 -->
    <div v-if="pendingAsk" class="m-input-card m-askp">
      <div class="m-askp-head">
        <span class="m-askp-tag">{{ mCurAsk.topic || '向用户提问' }}</span>
        <span v-if="mAskQueueCount" class="m-askp-state">还有 {{ mAskQueueCount }} 张待答</span>
        <span class="m-askp-q">{{ mCurAsk.question }}</span>
        <span v-if="mCurAsk.multi" class="m-askp-multi">可多选</span>
        <span v-if="pendingAsk.ask.continued" class="m-askp-state">本轮已先继续 · 答完作为用户消息送达</span>
        <span v-else-if="mAskExpired" class="m-askp-state warn">已超时</span>
        <span v-if="mAskCountdownText" class="m-askp-timer" :class="{ warn: mAskExpired }">{{ mAskCountdownText }}</span>
        <span v-if="pendingAsk.ask.questions.length > 1" class="m-askp-pager">
          <button class="m-askp-page-btn" type="button" :disabled="mAskPage <= 0 || pendingAsk.ask.busy" @click="askPagePrev()">‹</button>
          <span class="m-askp-page-num">{{ mAskPage + 1 }} / {{ pendingAsk.ask.questions.length }}</span>
          <button class="m-askp-page-btn" type="button" :disabled="mAskPage >= pendingAsk.ask.questions.length - 1 || pendingAsk.ask.busy" @click="askPageNext()">›</button>
        </span>
      </div>
      <div class="m-askp-opts">
        <button v-for="(op, oi) in mCurAsk.options" :key="oi" class="m-askp-opt" type="button"
                :class="{ sel: askOptionPicked(pendingAsk.ask, mAskPage, oi) }"
                :disabled="pendingAsk.ask.busy || pendingAsk.ask.answered || mAskExpired" @click="onPickM(oi)">
          <!-- 与 PC 同一条规则：多选行前方块=勾选框，单选行不画圈（一行只可能留一项，画两遍没意义） -->
          <span v-if="mCurAsk.multi" class="m-askp-tick" :class="{ on: askOptionPicked(pendingAsk.ask, mAskPage, oi) }"></span>
          <span class="m-askp-no">{{ oi + 1 }}.</span>
          <span class="m-askp-kw">{{ askOptionParts(op).kw }}<span v-if="oi === 0" class="m-askp-rec">（推荐）</span></span>
          <span v-if="askOptionParts(op).rest" class="m-askp-rest">{{ askOptionParts(op).rest }}</span>
        </button>
        <div class="m-askp-opt m-askp-custom" :class="{ sel: askCustomPicked(pendingAsk.ask, mAskPage) }">
          <span v-if="mCurAsk.multi" class="m-askp-tick" :class="{ on: askCustomPicked(pendingAsk.ask, mAskPage) }"></span>
          <span class="m-askp-no">{{ mCurAsk.options.length + 1 }}.</span>
          <input v-model="pendingAsk.ask.customs[mAskPage]" class="m-askp-input" :maxlength="2000" enterkeyhint="done"
                 :disabled="pendingAsk.ask.busy || pendingAsk.ask.answered || mAskExpired"
                 placeholder="输入你的回答…" @blur="commitCustomM(mAskPage, false)"
                 @keydown.enter.prevent="commitCustomM(mAskPage, true)" />
        </div>
      </div>
      <div class="m-askp-foot">
        <span class="m-askp-hint">{{ mAskHint }}</span>
        <span class="m-askp-actions">
          <button v-if="!pendingAsk.ask.continued" class="m-rec-btn ghost" type="button" :disabled="pendingAsk.ask.busy || pendingAsk.ask.answered || mAskExpired" @click="ignoreAsk(pendingAsk)">忽略</button>
          <button class="m-rec-btn primary" type="button" :disabled="pendingAsk.ask.busy || pendingAsk.ask.answered || mAskExpired" @click="askSubmitAll(pendingAsk)">提交（{{ askAnsweredCount(pendingAsk.ask) }} / {{ pendingAsk.ask.questions.length }}）</button>
        </span>
      </div>
    </div>

    <!-- 计划确认栏（人在回路）：待批准期间整块顶替输入卡，与 PC 的 planp-* 同一套引擎状态
        （pendingPlan / curPlanCard / planExpired / planCountdownText 都在 useChatEngine 里，不在此重算）。
         计划正文不在这里重复一份——它随气泡里的执行计划卡呈现（共用 chat/PlanCard.vue）。
         触屏没有 Enter 提交这回事：写完意见点「继续对话」。 -->
    <div v-else-if="pendingPlan" class="m-input-card m-planp">
      <div class="m-planp-head">
        <span class="m-planp-tag">执行计划</span>
        <span class="m-planp-ver">v{{ ((curPlanCard.versions || []).length) + 1 }}</span>
        <span v-if="planExpired" class="m-planp-state warn">已超时，本轮将停止</span>
        <span v-else class="m-planp-state">{{ curPlanCard.revising ? '修改中…' : '待确认' }}</span>
        <span v-if="planCountdownText" class="m-planp-timer" :class="{ warn: planExpired }">{{ planCountdownText }}</span>
      </div>
      <textarea v-model="curPlanCard.editText" class="m-planp-ta" rows="2" :maxlength="8000"
                :disabled="curPlanCard.busy || planExpired"
                :placeholder="curPlanCard.restored ? '这张卡是恢复的，修改意见会作为新消息发出…' : '不满意？写下要改什么…'"></textarea>
      <div class="m-planp-acts">
        <template v-if="!curPlanCard.restored">
          <button class="m-rec-btn warn" type="button"
                  :disabled="curPlanCard.busy || planExpired || !(curPlanCard.editText || '').trim()"
                  @click="revisePlanInPlace(pendingPlan, curPlanCard.editText)">提修改意见</button>
          <button class="m-rec-btn primary" type="button" :disabled="curPlanCard.busy || planExpired"
                  @click="submitPlanApproval(pendingPlan, 'approve')">确认执行</button>
        </template>
        <button v-else class="m-rec-btn primary" type="button"
                :disabled="curPlanCard.busy || planExpired || !(curPlanCard.editText || '').trim()"
                @click="continuePlanConversation(pendingPlan, curPlanCard.editText)">转到对话修改</button>
      </div>
      <div class="m-planp-foot">
        <span class="m-planp-hint">修改会在同一轮生成新版本；确认后才开始动手</span>
        <span class="m-planp-actions">
          <button v-if="!curPlanCard.restored" class="m-planp-link" type="button"
                  :disabled="curPlanCard.busy || planExpired || !(curPlanCard.editText || '').trim()"
                  @click="continuePlanConversation(pendingPlan, curPlanCard.editText)">转到对话修改</button>
          <button class="m-planp-link" type="button" :disabled="curPlanCard.busy || planExpired"
                  @click="submitPlanApproval(pendingPlan, 'cancel')">退出计划</button>
          <button class="m-planp-link quiet" type="button" :disabled="curPlanCard.busy"
                  @click="stop()">停止本轮</button>
        </span>
      </div>
    </div>

    <div v-else class="m-input-card m-compose-card">
      <textarea
        ref="ta"
        v-model="text"
        class="m-ta"
        rows="1"
        :placeholder="goalTurnStreaming ? '插话：先回答你这句，目标随后自动继续' : '问点什么？'"
        enterkeyhint="enter"
        @paste="onComposerPaste"
        @input="onComposerInput"
      ></textarea>
      <div class="m-tools">
        <button class="m-tool m-tool-model" type="button" title="模型与思考" @click="openModel()">
          <thunderbolt-outlined :class="{ 'm-tool-on': deepThinkOn }" />
          <span class="m-tool-text">{{ effectiveModelLabel }}</span>
        </button>
        <!-- 工具条只留这两颗：模型名要占位，「+」是唯一的收口入口。计划/目标收进「+」的
             「本轮模式」区，开启态由输入框上方那颗 chip 提示，避免窄屏把送出键挤出卡外。 -->
        <button class="m-tool" type="button" title="添加：模式 / 技能 / 引用 / 历史 / 附件" aria-label="添加：模式 / 技能 / 引用 / 历史 / 附件" @click="openAttach()">
          <plus-circle-outlined />
        </button>
        <span class="m-tools-sp" />
        <!-- 生成中且框里有字 → 这一点是「插话」；目标轮在跑时它是真正的插话（不排队，先答你这句），
             普通本轮生成中仍是排进队列（不发请求）；没字才是停止本轮。 -->
        <button v-if="loading && canSend" class="m-send" type="button"
                :title="goalTurnStreaming ? '插话：先回答你这句，目标随后自动继续' : '插话：发送后立刻插进本轮'"
                :aria-label="goalTurnStreaming ? '插话：先回答你这句，目标随后自动继续' : '插话：发送后立刻插进本轮'"
                :class="{ interject: goalTurnStreaming }" @click="send()">
          <arrow-up-outlined />
        </button>
        <button v-else-if="loading" class="m-send stop" type="button" title="停止生成" aria-label="停止生成" @click="stop()">
          <pause-circle-outlined />
        </button>
        <button v-else class="m-send" type="button" title="发送" aria-label="发送" :disabled="!canSend" @click="send()">
          <arrow-up-outlined />
        </button>
      </div>
    </div>
  </footer>
</template>
<script setup>
// @ts-check
// 移动壳输入区（从 h5/MobileChatPage.vue 抽出）：本轮随行 chips、子智能体药丸、深度执行条、
// 任务清单、插话队列、提问面板、计划确认栏、输入卡与发送键。
//
// 抽出理由：约 250 行模板，是移动壳里最厚的一块；状态与动作全部由页面 provide 的 mcPageCtx 下发。

import { inject } from 'vue'
import {
  ArrowUpOutlined, PauseCircleOutlined, PlayCircleOutlined, ThunderboltOutlined, PlusCircleOutlined,
  FileTextOutlined, AimOutlined, OrderedListOutlined, CaretRightOutlined, LoadingOutlined,
  DeleteOutlined, EditOutlined
} from '@ant-design/icons-vue'
import SubagentPill from '../../components/SubagentPill.vue'

const ctx = inject('mcPageCtx')
const {
  text, hasChips, goalBarVisible, todoBarVisible, steerQueue,
  teamEnabled, closeTeam,
  approve, askAnsweredCount, askCustomPicked, askOptionParts, askOptionPicked, askPageNext,
  askPagePrev, askSubmitAll, awaiting, canSend, cancel, commitCustomM,
  continuePlanConversation, curPlanCard, deepThinkOn, deferred, doing, done,
  dropSteer, editSteer, effectiveModelLabel, failed, focusSpawn, goalBarError,
  goalBarMeta, goalCanPause, goalCanResume, goalDelivery, goalProgressPercent, goalRoundLine, goalStateClass, goalStateLabel,
  goalTurnStreaming, goalVersionLabel, ignoreAsk, interject, loading,
  m, mAskCountdownText, mAskExpired, mAskHint, mAskPage, mAskQueueCount,
  mCurAsk, mGoalElapsedText, on, onComposerInput, onComposerPaste, onPickM,
  open, openAttach, openDelivery, openGoalActions, openModel, openPasteView,
  openPreview, panelAi, pasteSub, pasteTitle, pause, pendingAsk,
  pendingFiles, pendingHistoryRefs, pendingImages, pendingMentions, pendingPlan, pickedSkills, planCountdownText, planExpired, planModeOn, queued, removeHistoryRef,
  removeMention, removePendingFile, removePendingImage, resume, revisePlanInPlace, run,
  runGoalAction, sel, send, sendSteer, sending, sessionGoal, sessionTodos,
  setPlanMode, st, stop, submitPlanApproval, todoOpen, todoSummary,
  toggleSkill, toggleTodo, warn
} = ctx
</script>

<style scoped src="./MobileChatPage.css"></style>
