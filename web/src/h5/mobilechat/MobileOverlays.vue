<template>
  <!-- ==================== sheet 族 ==================== -->
  <MobileSessionSheet :open="sessionsOpen" :current-id="currentSessionId || ''"
                      @close="closeSheet('sessions')"
                      @select="onSelectSession"
                      @new-chat="onNewChat"
                      @profile="() => onGoPage('/profile')"
                      @help="() => onGoPage('/help')"
                      @artifacts="() => onGoPage('/artifacts')"
                      @knowledge="() => onGoPage('/knowledge')" />
  <MobileModelSheet :open="modelOpen" @close="closeSheet('model')" />
  <MobileAttachSheet :open="attachOpen" @close="closeSheet('attach')" @goal="onGoalFromSheet" />

  <!-- 技能正文查看：与 PC 端同一个组件（sheet 关掉也留着，读正文不该被「+」面板的生命周期带走） -->
  <SkillContentModal :open="!!skillDoc" :name="skillDoc" :entry="skillDocEntry"
                     :session-id="currentSessionId || ''"
                     @update:open="v => { if (!v) skillDoc = '' }" />
  <MobileRefSheet :open="refOpen" :packages="deliveryPackages" @close="closeSheet('ref')"
                  @source="openSourceDetail" @open-hitl="focusHitlM" @delivery-view="onRefDelivery"
                  @events="onRefEvents" />
  <MobileNotifSheet :open="notifOpen" @close="closeSheet('notif')" />
  <MobileRoundSheet :open="roundOpen" :index="roundIdx" @close="closeSheet('round')" @events="openRoundEvents" />
  <!-- 过程回放（事件账本）：顶栏入口看整个会话，单轮 sheet 里的那一项只看那一轮。
       取数与渲染与 PC 共用 SessionEventsPanel，两端不许各写一遍 -->
  <MobileEventsSheet :open="eventsOpen" :session-id="currentSessionId || ''" :turn-id="eventsTurnId"
                     :message="eventsMsg" :question="eventsQuestion" @close="closeSheet('events')"
                     @citation="openSourceDetail" @preview="openPreview" />

  <!-- ==================== 来源详情 ==================== -->
  <BottomSheet :open="src.visible" :title="src.title" max-height="72dvh" @close="closeSource()">
    <div class="m-src">
      <a v-if="src.url" class="m-src-url" :href="src.url" target="_blank" rel="noopener">
        <global-outlined /> 打开原网页
      </a>
      <div v-if="src.loading" class="m-src-tip">正在读取原文…</div>
      <div v-if="src.snippet" class="m-src-snippet">{{ src.snippet }}</div>
      <!-- 原文配图按 PC 同口径内联回正文：先给无编号的 [图片] 补上序号，再让 renderMd 按下标还原，
           让配图与正文里的编号对得上。 -->
      <!-- eslint-disable-next-line vue/no-v-html -- 内容经 sanitize 的受控 Markdown/公告 HTML -->
      <div v-if="src.content" class="md m-src-content" v-html="renderMd(prepKnowledgeContent(src.content, src.images), src.images)" />
      <div v-if="!src.loading && !src.content && !src.snippet" class="m-src-tip">该来源没有可展示的内容</div>
    </div>
  </BottomSheet>

  <!-- ==================== 图片查看 ==================== -->
  <!-- 手势挂在整层上（含黑边）：双指缩放 1–4x、双击 1x↔2x、放大后拖动、1x 左右滑切换、下滑关闭。
       pointerdown 时排掉按钮，否则左右那两颗切图钮会被当成滑动起点 -->
  <Teleport to="body">
    <div v-if="preview.list.length" class="m-lightbox" @click="onLightboxClick"
         @pointerdown="lbDown" @pointermove="lbMove" @pointerup="lbUp" @pointercancel="lbUp">
      <img ref="lbImgEl" :src="preview.list[preview.idx]" class="m-lightbox-img"
           :class="{ dragging: lbDragging }" :style="lbImgStyle" alt="图片" @click.stop />
      <div v-if="lbScale > 1.01" class="m-lb-zoom">{{ lbScale.toFixed(1) }}×</div>
      <button v-if="preview.list.length > 1" class="m-lb-nav prev" type="button" @click.stop="lbNav(-1)">‹</button>
      <button v-if="preview.list.length > 1" class="m-lb-nav next" type="button" @click.stop="lbNav(1)">›</button>
      <button class="m-lb-close" type="button" title="关闭" @click="closePreview">×</button>
      <div v-if="preview.list.length > 1" class="m-lb-count">{{ preview.idx + 1 }} / {{ preview.list.length }}</div>
    </div>
  </Teleport>

  <!-- ==================== 编辑重发（全屏编辑） ==================== -->
  <Teleport to="body">
    <div v-if="edit.open" class="m-edit">
      <header class="m-edit-bar">
        <button class="m-bar-btn" type="button" title="取消" aria-label="取消" @click="closeEdit"><close-outlined /></button>
        <div class="m-edit-title">编辑后从这一轮重新生成</div>
        <button class="m-edit-ok" type="button" :disabled="!edit.text.trim()" @click="confirmEdit">重新生成</button>
      </header>
      <textarea ref="editTa" v-model="edit.text" class="m-edit-ta" placeholder="修改你的问题…"></textarea>
    </div>
  </Teleport>

  <!-- ==================== 早期对话摘要（分隔线「查看摘要」，与 PC 弹窗同一份数据源） ==================== -->
  <BottomSheet :open="compactSummaryOpen" title="早期对话摘要"
               subtitle="后续回答里的「更早的对话」就按这一份带入"
               max-height="76dvh" @close="closeCompactSummary()">
    <div class="m-csum-stats">
      <div v-if="compactSummary && compactSummary.freed > 0" class="m-csum-stat">
        <span>本次腾出</span><b>约 {{ fmtTokens(compactSummary.freed) }} tokens</b>
      </div>
      <div v-if="compactSummary" class="m-csum-stat">
        <span>摘要规模</span><b>{{ fmtTokens(compactSummary.tokens) }} tokens</b>
      </div>
      <div v-if="compactSummary && compactSummary.keepTurns > 0" class="m-csum-stat">
        <span>逐字保留</span><b>最近 {{ compactSummary.keepTurns }} 次问答</b>
      </div>
    </div>
    <!-- 摘要正文本身是模型给的条目化 Markdown：按 Markdown 渲染，别用 pre 把 - 和 # 原样摊出来 -->
    <!-- eslint-disable-next-line vue/no-v-html -- 内容经 sanitize 的受控 Markdown/公告 HTML -->
    <div class="md m-csum-md" v-html="renderMd(compactSummary ? compactSummary.text : '')"></div>
    <div class="m-csum-tip">完整问答仍保留，可往上回看</div>
    <div class="m-csum-acts">
      <button class="app-btn ghost small" type="button" @click="toggleCsumInstr()">
        <edit-outlined /> 带要求重新压缩
      </button>
      <button class="app-btn small" type="button"
              @click="copyText(compactSummary ? compactSummary.text : '', '已复制摘要')">
        <copy-outlined /> 复制摘要
      </button>
    </div>
    <div v-if="csumInstrOpen" class="m-csum-instr">
      <input v-model="csumInstr" class="m-csum-instr-input" maxlength="200" enterkeyhint="done"
             placeholder="这次摘要要保留什么、忽略什么" @keyup.enter="applyRecompact" />
      <button class="app-btn small" type="button" :disabled="compacting" @click="applyRecompact">
        {{ compacting ? '压缩中…' : '重新压缩' }}
      </button>
      <button class="app-btn ghost small" type="button" @click="closeCsumInstr()">取消</button>
    </div>
  </BottomSheet>

  <!-- ==================== 粘贴文本全文（点粘贴卡片打开） ==================== -->
  <BottomSheet :open="pasteView.open" :title="pasteTitle(pasteView.name)"
               :subtitle="pasteView.text.length + ' 字'" max-height="70dvh" @close="closePasteView()">
    <pre class="mc-sum-body">{{ pasteView.text }}</pre>
    <button class="m-paste-copy" type="button" @click="copyText(pasteView.text, '已复制全文')">
      <copy-outlined /> 复制全文
    </button>
  </BottomSheet>

  <!-- ==================== 反馈 ==================== -->
  <BottomSheet :open="fb.open" :title="fb.rating === 1 ? '这条回答有帮助' : '这条回答没帮助'" max-height="60dvh" @close="closeFeedback()">
    <textarea v-model="fb.text" class="m-fb-ta" rows="3" placeholder="补充说明（选填）：哪里好 / 哪里不对？"></textarea>
    <button class="m-fb-ok" type="button" :disabled="fb.busy" @click="doFeedback">提交反馈</button>
  </BottomSheet>

  <!-- ==================== 目标改订（与 PC 条子里的就地编辑同一批字段、同一个保存出口） ====================
       只改「这件事要做到什么」：目标没有验收标准那套东西要维护，也不提供另起一条的口径
       ——换一句就地把原文改掉，保存后从下一轮起按新的继续跑。 -->
  <BottomSheet :open="goalEditing" title="改任务" max-height="78dvh" @close="closeGoalEdit()">
    <div class="m-goale">
      <div class="m-goale-label">这件事要做到什么</div>
      <textarea v-model="goalEdit.objective" class="m-goale-ta" rows="4" maxlength="4000"
                placeholder="写清楚要达成什么；助手会自己一轮轮往下推进"></textarea>
      <div class="m-goale-hint">
        <span class="m-vrail"><span>{{ goalVersionLabel }}</span><span class="arr">→</span><span class="on">{{ mGoalNextVersion }}</span></span>
        <span>下一轮起按新任务执行 · 已跑的 <b>{{ mGoalRounds }} 轮</b> 保留</span>
        <span class="warn">正在跑的这一轮不受影响</span>
      </div>
      <div class="m-goale-foot">
        <button class="m-rec-btn ghost" type="button" :disabled="goalEditBusy" @click="closeGoalEdit()">取消</button>
        <button class="m-rec-btn primary" type="button" :disabled="goalEditBusy || !goalEditSaveable"
                @click="saveGoalEdit">保存为新版</button>
      </div>
    </div>
  </BottomSheet>
  <!-- 目标操作：第一行只留主行动，其余动作收在这里（触屏点不开 hover，也不能把四颗图标挤在一行） -->
  <BottomSheet :open="goalActionsOpen" title="深度执行操作" max-height="60dvh" @close="closeGoalActions()">
    <div class="m-goalact">
      <button v-if="goalDelivery" type="button" class="m-goalact-row" @click="actFromGoalSheet('delivery')">
        <folder-open-outlined class="m-goalact-ic" />
        <span class="m-goalact-t">查看交付</span>
        <span class="m-goalact-s">{{ goalDelivery.fileCount }} 件 · 入口与全部文件</span>
      </button>
      <button v-if="goalCanEdit" type="button" class="m-goalact-row" @click="actFromGoalSheet('edit')">
        <edit-outlined class="m-goalact-ic" />
        <span class="m-goalact-t">修改任务</span>
        <span class="m-goalact-s">从下一轮生效 · 已跑的 {{ mGoalRounds }} 轮保留</span>
      </button>
      <button type="button" class="m-goalact-row" @click="actFromGoalSheet('view')">
        <fund-projection-screen-outlined class="m-goalact-ic" />
        <span class="m-goalact-t">查看过程</span>
        <span class="m-goalact-s">版本、用量与每一轮都在这儿</span>
      </button>
      <button v-if="!goalCancelAsk && goalCanCancel" type="button" class="m-goalact-row danger" @click="askGoalCancel()">
        <stop-outlined class="m-goalact-ic" />
        <span class="m-goalact-t">取消执行</span>
        <span class="m-goalact-s">结束并留痕：历史与过程都保留</span>
      </button>
      <div v-if="goalCancelAsk" class="m-goalact-confirm">
        <div class="m-goalact-ct">取消这次深度执行？</div>
        <div class="m-goalact-cs">停止自动推进，已经跑出的 <b>{{ mGoalRounds }} 轮</b>、正文与过程都会保留；以后想看，终态卡还在这儿。</div>
        <div class="m-goalact-ca">
          <button type="button" class="m-rec-btn ghost" @click="unaskGoalCancel()">继续推进</button>
          <button type="button" class="m-rec-btn danger" @click="actFromGoalSheet('cancel')">取消执行</button>
        </div>
      </div>
      <button v-if="goalCanClearRecord" type="button" class="m-goalact-row danger" @click="actFromGoalSheet('delete')">
        <delete-outlined class="m-goalact-ic" />
        <span class="m-goalact-t">删除记录</span>
        <span class="m-goalact-s">只从界面撤下，会话里的历史不动</span>
      </button>
    </div>
  </BottomSheet>
  <!-- 目标过程：与 PC 同款抽屉，移动端组件自身切全屏 -->
  <GoalViewer :open="goalViewerOpen" :session-id="currentSessionId || ''" :goal="sessionGoal" device="h5"
              @close="closeGoalViewer()"
              @action="onGoalViewerAction" @jump="jumpToGoalTurn" />
  <!-- 交付包：卡片/目标条/终态卡/「状态与来源」四处入口共用这一个 sheet（内容与 PC 抽屉同一份） -->
  <BottomSheet :open="deliveryOpen" :title="deliveryTarget ? deliveryTarget.name : '交付包'"
               max-height="78dvh" @close="closeDelivery()">
    <DeliveryPanel :delivery="deliveryTarget" @zip="downloadDeliveryZip" />
  </BottomSheet>
</template>
<script setup>
// @ts-check
// 移动壳覆盖层（从 h5/MobileChatPage.vue 抽出）：sheet 族、来源详情、图片查看、编辑重发、
// 早期对话摘要、粘贴全文、反馈、目标改订/操作、过程抽屉、交付包。
//
// 抽出理由：约 190 行模板，全是「叠在聊天主线上的层」；状态与动作由页面 provide 的 mcPageCtx 下发，
// 开关一律走 closeXxx()/toggleXxx() 方法，避免子组件直接给注入的 ref 赋值。

import { inject } from 'vue'
import {
  CloseOutlined, CopyOutlined, DeleteOutlined, EditOutlined, FolderOpenOutlined,
  FundProjectionScreenOutlined, GlobalOutlined, StopOutlined
} from '@ant-design/icons-vue'
import BottomSheet from '../BottomSheet.vue'
import MobileSessionSheet from '../MobileSessionSheet.vue'
import MobileModelSheet from '../MobileModelSheet.vue'
import MobileAttachSheet from '../MobileAttachSheet.vue'
import MobileRefSheet from '../MobileRefSheet.vue'
import MobileNotifSheet from '../MobileNotifSheet.vue'
import MobileRoundSheet from '../MobileRoundSheet.vue'
import MobileEventsSheet from '../MobileEventsSheet.vue'
import SkillContentModal from '../../components/SkillContentModal.vue'
import GoalViewer from '../../components/GoalViewer.vue'
import DeliveryPanel from '../../components/DeliveryPanel.vue'
import { renderMd, prepKnowledgeContent } from '../../utils/markdown'
import { fmtTokens } from '../../utils/token'

const ctx = inject('mcPageCtx')
const {
  currentSessionId, skillDoc, skillDocEntry, deliveryPackages, focusHitlM,
  sessionsOpen, modelOpen, attachOpen, refOpen, notifOpen, roundOpen, roundIdx, eventsOpen,
  eventsTurnId, eventsMsg, eventsQuestion, src, compactSummaryOpen, compactSummary,
  compactSummaryLoading, compacting, csumInstr, csumInstrOpen, pasteView, fb, edit, goalEditing,
  goalEdit, goalEditBusy, goalEditSaveable, goalActionsOpen, goalCancelAsk, goalViewerOpen,
  deliveryOpen, deliveryTarget, downloadDeliveryZip, sessionGoal, goalVersionLabel, goalDelivery,
  goalCanEdit, goalCanCancel, goalCanClearRecord, preview,
  mGoalRounds, mGoalNextVersion,
  closeSheet, closeSource, closeCompactSummary, toggleCsumInstr, closeCsumInstr,
  closePasteView, closeFeedback, closeGoalEdit, closeGoalActions, askGoalCancel, unaskGoalCancel,
  closeGoalViewer, closeDelivery,
  onSelectSession, onNewChat, onGoPage, onGoalFromSheet, onRefDelivery, onRefEvents,
  openSourceDetail, openRoundEvents, openPreview, closePreview, onLightboxClick,
  lbDown, lbMove, lbUp, lbNav, lbDragging, lbImgStyle, lbScale,
  applyRecompact, doFeedback, saveGoalEdit, confirmEdit, closeEdit,
  openDelivery, jumpToGoalTurn, onGoalViewerAction, actFromGoalSheet,
  pasteTitle, copyText
} = ctx
</script>

<style scoped src="./MobileChatPage.css"></style>
