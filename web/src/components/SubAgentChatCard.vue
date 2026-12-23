<template>
  <!-- 一次咨询在聊天区的那份「子对话」：我们问它什么、它干了什么、答了什么、据哪些资料。
       刻意不带自己的折叠头——外层工具卡已经写了「委派助手执行 · 谁 · 多久」，再叠一个标题就是两句同样的话。
       两种形态同一个组件：subChat 到位后是终态卡（问/干/答/据/交付）；只有 _steps 时是执行中的
       直播卡（时间线逐步追加），跑完 subChat 接管，刷新后也不丢——两份时间线同源（转发帧/落库帧）。 -->
  <div class="sa-chat" :class="{ failed: v.failed }">
    <div v-if="v.question" class="sac-line">
      <div class="sac-label">问它</div>
      <div class="sac-q">{{ v.question }}</div>
    </div>

    <!-- 执行过程（干活视角）：直播时逐步追加，终态后取落库那份；digest 支没有工具步，这段自然不渲染。
         「完整过程」开关：展开看关键帧全量——直播吃引擎侧 _frames，终态从账本事件懒取回放；
         迷你时间线（≤20 步摘要）在展开时让位。老消息既没有 turnId 也没有直播帧，开关不出现，行为零变化 -->
    <div v-if="stepsView.length" class="sac-line">
      <div class="sac-label">
        {{ live ? '执行中' : '执行过程' }}
        <span class="sac-meta">{{ stepsView.length }} 步</span>
        <button v-if="canShowFull" class="app-link-btn sac-full-btn" type="button" @click="toggleFull">
          {{ fullOpen ? '收起完整过程' : '完整过程' }}
          <caret-right-outlined class="sac-full-caret" :class="{ open: fullOpen }" />
        </button>
        <span v-if="canShowFull" class="sac-newtag">新增</span>
      </div>
      <div v-show="!fullOpen" class="sac-steps">
        <div v-for="(s, i) in stepsView" :key="i"
             class="sac-step" :class="{ err: s.st === 'error', denied: s.denied }">
          <span class="sac-step-dot">{{ s.st === 'error' ? '✕' : '✓' }}</span>
          <span class="sac-step-name" :title="s.name">{{ toolLabel(s.name, s.label) }}</span>
          <span v-if="s.denied" class="sac-step-tag">被挡下</span>
          <span v-if="s.ms" class="sac-step-ms">{{ stepMs(s.ms) }}</span>
        </div>
      </div>
      <SubAgentRunFrames v-if="fullOpen" :frames="fullFrames" :live="live" style="margin-top:4px" />
    </div>

    <!-- 执行中它正在写什么：子轮正文（token）实时长出来。此前这一支的正文从不上翻，
         父轮只能等它跑完才看到整段回答——这正是「派遣像单线、过程只停在步数」的观感来源。
         终态答案到达后由下面的正式回答段接管，这里自动退场。 -->
    <div v-if="live && (t._liveThinking || t._liveText)" class="sac-line">
      <div class="sac-label">
        <span>{{ t._liveText ? '它正在写' : '它在想' }}</span>
        <span class="sac-meta sac-live-dot" title="实时">●</span>
      </div>
      <div v-if="t._liveThinking && !t._liveText" class="sac-live-think">{{ liveThinkTail }}</div>
      <div v-if="t._liveText" class="sac-live-text">{{ liveTextTail }}<span class="sac-caret-blink">▍</span></div>
    </div>

    <div v-if="!live" class="sac-line">
      <div class="sac-label">
        <AgentAvatar :agent="agent" :size="14" />
        <span class="sac-who">{{ v.name || '另一位助手' }}</span>
        <span v-if="v.steps" class="sac-meta">跑了 {{ v.steps }} 步工具</span>
        <span v-if="v.dur" class="sac-meta">{{ v.dur }}</span>
      </div>
      <!-- 没跑成的那一次同样占一行：这一位从聊天区悄悄消失，用户会以为没问过它 -->
      <div v-if="v.failed" class="sac-err">
        {{ v.timeout ? '这一支跑到超时被叫停' : '这一支没跑成' }}<template v-if="v.error">：{{ v.error }}</template>
      </div>
      <template v-else>
        <AnswerBody class="sac-md" :class="{ clipped: clip && !full }" :content="v.answer"
                    :sources="sources" :viewer="viewer" @citation="e => $emit('citation', e)"
                    @preview="e => $emit('preview', e)" />
        <button v-if="clip" class="sac-more" type="button" @click="full = !full">
          {{ full ? '收起它的回答' : '展开它的完整回答' }}
        </button>
      </template>
    </div>

    <!-- 资料用**父轮**编号（后端登记时已换成这一套号），所以点角标开的就是右侧那份来源详情 -->
    <div v-if="v.sources.length" class="sac-line">
      <div class="sac-label">它据的资料</div>
      <AnswerBody class="sac-refs" :content="refLine" :sources="sources" :viewer="viewer"
                  @citation="e => $emit('citation', e)" @preview="e => $emit('preview', e)" />
    </div>
    <!-- 产物：与主对话产物同一入口，点开预览/下载 -->
    <div v-if="v.artifacts.length" class="sac-line">
      <div class="sac-label">它交付的产物</div>
      <div class="sac-arts">
        <div v-for="(a, i) in v.artifacts" :key="i" class="sac-art-item">
          <a class="sac-art-link" :href="resolveImg(a.url)" target="_blank" rel="noopener">{{ a.name }}</a>
          <span v-if="a.size" class="sac-art-size">{{ fmtSize(a.size) }}</span>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
// 数据来自后端随工具卡落库的 subChat（见 SubAgentConsultService.render）：实时、刷新、换设备同构。
// 老消息没这份 ⇒ 父级按 consultChatView 返回 null 直接不渲染本组件，退回普通工具卡，不空块不报错。
// 直播期（subChat 未到）父级按 _steps 有值也挂本组件：执行中形态只渲染时间线，问/答/资料段空着不占位。
import { computed, ref } from 'vue'
import { CaretRightOutlined } from '@ant-design/icons-vue'
import AgentAvatar from './AgentAvatar.vue'
import AnswerBody from './AnswerBody.vue'
import SubAgentRunFrames from './SubAgentRunFrames.vue'
import { consultChatView, toolLabel } from '../chat/projections'
import { getSessionEvents } from '../api'
import { resolveImg } from '../utils/markdown'

const props = defineProps({
  /** 工具卡记录（派遣助手那一条：agent_spawn，或历史消息里的 consultAgent） */
  t: { type: Object, required: true },
  /** 被咨询那位的头像素材（拿不到就默认机器人：移动壳没有助手清单） */
  agent: { type: Object, default: null },
  /** 本轮引用表：子对话里的角标与主管线共用这一份编号 */
  sources: { type: Array, default: () => [] },
  /** true=点角标走共用浮层；false=外发给页面（移动壳用底部抽屉） */
  viewer: { type: Boolean, default: true },
  /** 所属会话与轮身份：终态后「完整过程」从账本懒取回放的两把钥匙（老消息没有就不出开关） */
  sessionId: { type: String, default: '' },
  turnId: { type: String, default: '' }
})
defineEmits(['citation', 'preview'])

/** 直播形态：终态 subChat 还没来，卡上只有引擎侧逐步累积的 _steps */
const live = computed(() => !props.t?.subChat)
const v = computed(() => consultChatView(props.t) || {
  question: '', name: '', answer: '', steps: 0, stepList: [], dur: '', sources: [], artifacts: [],
  failed: false, error: ''
})
/** 直播正文只留尾部一段：观众要看的是「它此刻在写什么」，前面那截等终态答案接手 */
const LIVE_TAIL = 600
const liveTextTail = computed(() => {
  const s = String(props.t?._liveText || '')
  return s.length > LIVE_TAIL ? '…' + s.slice(-LIVE_TAIL) : s
})
const liveThinkTail = computed(() => {
  const s = String(props.t?._liveThinking || '')
  return s.length > 300 ? '…' + s.slice(-300) : s
})

/** 终态优先落库那份（steps 字段）；直播退回 _steps——两者同源同形，切换无跳变 */
const stepsView = computed(() => v.value.stepList.length
  ? v.value.stepList
  : (Array.isArray(props.t._steps) ? props.t._steps : []))

// —— 完整过程：直播帧 + 账本回放 ——
const fullOpen = ref(false)
const replayFrames = ref(null)
/** 直播帧：引擎侧 onSubagentStep 累积的 _frames（关键帧全量，≤240 条） */
const liveFrames = computed(() => (Array.isArray(props.t._frames) && props.t._frames.length) ? props.t._frames : [])
const canShowFull = computed(() => liveFrames.value.length > 0
  || (!!props.turnId && !!props.sessionId && !!props.t.subChat))
const fullFrames = computed(() => live.value ? liveFrames.value : (replayFrames.value || []))
async function toggleFull () {
  fullOpen.value = !fullOpen.value
  // 终态回放取数是懒的：第一次展开才去账本拿（大多数时候用户根本不点，不白花这一次请求）
  if (fullOpen.value && !live.value && replayFrames.value == null && props.turnId && props.sessionId) {
    replayFrames.value = []
    try {
      const r = await getSessionEvents(props.sessionId, 1, props.turnId)
      const turns = (r && r.data && Array.isArray(r.data.turns)) ? r.data.turns : []
      const mine = turns.flatMap(t => (t.events || []).filter(e => e.type === 'subagent'))
        .map(e => { try { return typeof e.payload === 'string' ? JSON.parse(e.payload) : e.payload } catch { return null } })
        .filter(Boolean)
      // 同一轮可以派多位（或同一位失败重派过）：先按 助手+任务 对上号，退而取最近一条
      const wantId = v.value.agentId || ''
      const wantQ = v.value.question || ''
      const pick = mine.find(p => p.agentId === wantId && (!wantQ || p.question === wantQ)) || mine[mine.length - 1] || null
      replayFrames.value = (pick && Array.isArray(pick.frames)) ? pick.frames : []
    } catch { replayFrames.value = [] }
  }
}
// 长回答不把它撑成一堵墙：超过这个字数先夹高，想看全文点一下展开
const CLIP_CHARS = 600
const full = ref(false)
const clip = computed(() => v.value.answer.length > CLIP_CHARS)
const refLine = computed(() => v.value.sources
  .map(s => `[${s.ref}]《${s.title || '资料'}》`).join('、'))
const stepMs = ms => ms < 1000 ? `${ms}ms` : `${(ms / 1000).toFixed(1)}s`
const fmtSize = n => n >= 1048576 ? `${(n / 1048576).toFixed(1)}MB`
  : n >= 1024 ? `${Math.round(n / 1024)}KB` : `${n}B`
</script>

<style scoped>
/* 不设 max-width：气泡内卡片跟随消息列宽（与气泡内其它卡片同一条口径），
   限宽会让长回答在宽屏上挤成一窄条 */
/* 内边距随所在壳走：PC 工具卡头是 4px 9px、移动端是 10px 12px，由宿主用 :deep 覆盖这个变量，
   否则卡里的正文会与卡片头左右错位（与 AskRecordCard 同一手法） */
.sa-chat { padding: var(--sa-chat-pad, 0 9px 6px); }
/* 子轮实时正文：与终态答案同一档字号行高，只是略淡——它在长，还不是定稿 */
.sac-live-text { white-space: pre-wrap; word-break: break-word; font-size: 13px; line-height: 1.7;
  color: var(--app-text-2, #5f6570); max-height: 220px; overflow: auto; }
.sac-live-think { white-space: pre-wrap; word-break: break-word; font-size: 12px; line-height: 1.65;
  color: var(--app-text-3, #8a9099); max-height: 120px; overflow: auto; border-left: 2px solid var(--app-border, #e6e9ed);
  padding-left: 8px; }
.sac-live-dot { color: var(--app-accent, #4f6ef7); animation: sac-blink 1.2s ease-in-out infinite; }
.sac-caret-blink { display: inline-block; margin-left: 1px; animation: sac-blink 1s step-end infinite; color: var(--app-accent, #4f6ef7); }
@keyframes sac-blink { 0%, 100% { opacity: 1; } 50% { opacity: .25; } }
.sac-line { margin: 6px 0; }
.sac-label {
  display: flex; align-items: center; gap: 5px; margin-bottom: 3px;
  font-size: 11px; color: var(--app-text3);
}
.sac-who { color: var(--app-text2); font-weight: 500; }
.sac-meta { color: var(--app-text3); }
.sac-meta::before { content: '·'; margin-right: 5px; }
/* 完整过程开关与「新增」徽标：与卡上 11px 标签同一档 */
.sac-full-btn { font-size: 11.5px; display: inline-flex; align-items: center; gap: 2px; }
.sac-full-caret { font-size: 10px; transition: transform .15s; }
.sac-full-caret.open { transform: rotate(90deg); }
.sac-newtag {
  flex: none; font-size: 10px; line-height: 16px; padding: 0 7px; border-radius: 999px;
  background: var(--app-accent-weak); color: var(--app-accent); font-weight: 500;
}
.sac-q {
  font-size: 12.5px; line-height: 1.7; color: var(--app-text2);
  padding: 6px 9px; background: var(--app-panel-2); border-left: 2px solid var(--app-border);
  border-radius: 0 6px 6px 0; white-space: pre-wrap; word-break: break-word;
}
.sac-err { font-size: 12.5px; line-height: 1.7; color: var(--app-danger); word-break: break-word; }
/* 执行过程时间线：轻行距逐行排，超长（>6 行）内部滚动，不把卡撑成一面墙 */
.sac-steps {
  max-height: 168px; overflow-y: auto; font-size: 12px; line-height: 1.6;
  padding: 4px 9px; background: var(--app-panel-2); border-radius: 6px;
}
.sac-step { display: flex; align-items: center; gap: 6px; padding: 1px 0; color: var(--app-text2); }
.sac-step-dot { flex: none; font-size: 10px; color: var(--app-success, #52c41a); }
.sac-step.err .sac-step-dot { color: var(--app-danger); }
.sac-step-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sac-step.err .sac-step-name { color: var(--app-danger); }
.sac-step-tag {
  flex: none; font-size: 10px; padding: 0 4px; border-radius: 3px;
  color: var(--app-text3); border: 1px solid var(--app-border);
}
.sac-step-ms { flex: none; font-size: 11px; color: var(--app-text3); }
.sac-arts { display: flex; flex-direction: column; gap: 2px; }
.sac-art-item { display: flex; align-items: baseline; gap: 6px; font-size: 12.5px; }
.sac-art-link { color: var(--app-accent); word-break: break-all; }
.sac-art-size { flex: none; font-size: 11px; color: var(--app-text3); }
/* 夹高只夹这一份正文：资料行与提问本来就短，不需要 */
.sac-md.clipped { max-height: 260px; overflow: hidden; mask-image: linear-gradient(180deg, #000 72%, transparent); }
.sac-more {
  margin-top: 2px; padding: 2px 0; background: none; border: 0; cursor: pointer;
  font-size: 11.5px; color: var(--app-accent);
}
.sac-refs { font-size: 12.5px; line-height: 1.8; word-break: break-word; }
</style>
