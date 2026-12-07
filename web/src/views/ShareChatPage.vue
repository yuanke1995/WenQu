<template>
  <div class="sc-page" :class="pageClass" :style="embedStyle">
    <header class="sc-head" :class="{ mini: isEmbed }">
      <template v-if="!isEmbed">
        <div class="sc-avatar"><AgentAvatar :agent="info" :size="36" /></div>
        <div class="sc-head-t">
          <div class="sc-name">{{ info.name || '智能体对话' }}</div>
          <div v-if="info.description" class="sc-desc">{{ info.description }}</div>
        </div>
      </template>
      <!-- 会话工具：游客一份链接下可以有多段对话（后端 sessionId 传空即建新会话）。
           embed 紧凑模式没有头部，这里同样渲染，靠 .mini 收成一行小条 -->
      <div class="sc-tools">
        <a-popover v-model:open="histOpen" trigger="click" placement="bottomRight" :width="280">
          <template #content>
            <div class="sc-hist">
              <div v-if="histErr" class="sc-hist-err">
                <span>{{ histErr }}</span>
                <button class="sc-hist-retry" type="button" @click="loadSessions">重试</button>
              </div>
              <div v-else-if="histLoading && !sessions.length" class="sc-hist-empty">加载中…</div>
              <div v-else-if="!sessions.length" class="sc-hist-empty">还没有历史对话</div>
              <button v-for="s in sessions" :key="s.id" type="button"
                      class="sc-hist-item" :class="{ cur: s.id === sessionId }"
                      :disabled="sending" @click="openSession(s.id)">
                <span class="sc-hist-title">{{ s.title || '新对话' }}</span>
                <span class="sc-hist-meta">{{ timeText(s.updateTime) }}<template v-if="s.messageCount"> · {{ s.messageCount }} 条</template></span>
              </button>
              <!-- 公用电脑上的收尾动作：问完把自己的记录抹掉。删的是服务端的数据，文案不许写成"仅清本机缓存"。
                   二次确认就地换掉这一行，不用 a-popconfirm——它会把触发元素包进一层 span，在浮层里铺不满。 -->
              <div v-if="sessions.length && !histErr" class="sc-hist-foot">
                <button v-if="!askClear" class="sc-hist-clear" type="button" :disabled="sending" @click="askClear = true">
                  清除我的对话记录
                </button>
                <template v-else>
                  <span class="sc-hist-ask">清除后这些对话就找不回了</span>
                  <button class="sc-hist-yes" type="button" @click="clearSessions">清除</button>
                  <button class="sc-hist-no" type="button" @click="askClear = false">取消</button>
                </template>
              </div>
            </div>
          </template>
          <button class="sc-tool sc-tool-hist" type="button" title="历史对话" :disabled="sending" @click="loadSessions">
            <history-outlined /><span class="sc-tool-t">历史对话</span>
          </button>
        </a-popover>
        <!-- 当前这段还没说过话就不必再开一段（避免点一下把进行中的对话清空） -->
        <button class="sc-tool sc-tool-new" type="button" title="开始一段新对话"
                :disabled="sending || !messages.length" @click="newSession">
          <plus-outlined /><span class="sc-tool-t">新对话</span>
        </button>
      </div>
      <a v-if="!isEmbed" href="/" target="_blank" rel="noopener" class="sc-brand" title="由问渠 WenQu 提供">
        <BrandMark :size="18" />
        <span>问渠 WenQu</span>
      </a>
    </header>

    <div ref="listEl" class="sc-list">
      <!-- 空态：与 ChatPage 的 .welcome 同一套（靠上 + 智能体头像 + 名称 + 描述），
           此前自创了"垂直居中 + 就绪胶囊"那套，与主聊天页观感不一致。 -->
      <div v-if="!messages.length && !loading" class="sc-welcome">
        <AgentAvatar :agent="info" :size="44" class="sc-welcome-mark" />
        <h2>{{ info.name || '智能体对话' }}</h2>
        <!-- 描述为空时按能力给一句能照着做的引导：发布者没写描述是常态，
             「在下方输入你的问题」在能发图的链接上等于把最重要的用法藏了起来 -->
        <p>{{ info.description || welcomeHint }}</p>
      </div>
      <!-- 消息列表与主对话页共用 chat/ChatThread.vue：行/块/气泡布局、四个叶子的次第
           （正文 → 降级 → 引用来源 → 动作行）都由它定。分享页没有登录态那些附加物，
           所以一个插槽都不填——#body 用兜底（等待态 → 正文 → 阶段脚注），
           #sources 用兜底（不带检索词与片段），只有"重新生成只给最后一轮"这一条要传进去。 -->
      <ChatThread :messages="messages" :can-regenerate="(m, i) => i === messages.length - 1"
                  @feedback="(m, i, r) => fb(m, r)" @regenerate="(m, i) => regenerate(i)" />
    </div>

    <!-- 输入区与主对话页同一个组件（chat/ChatInput.vue）：卡片、正文与附件/图片 chip 同流、
         工具条、拖拽落点、发送/停止键都是一份实现，所以这页不再自己拼一套。
         分享页没有 + 面板/@ 引用/技能，那些插槽一个都不填——「只填自己有的」。
         页脚放进 #below：它得跟卡片同一个内边距列才居中对齐，包在外面就对不上了。 -->
    <!-- 待裁决计划卡与待答提问卡都整块顶替打字框：模型正卡在工具线程上等答案，
         此时打字框发出去也没人接。裁决后面板撤下、输入框回归，记录以工具卡形态留在气泡原位。
         外层 sc-panel-wrap 复用输入区 .ci 的左右留白，卡片自身按 --chat-col 居中——
         不包这一层，卡片就是 .sc-page 的整宽 flex 子项，宽屏下会铺满整页（比正文宽出一大截）。 -->
    <div v-if="pendingAsk || pendingPlan" class="sc-panel-wrap">
      <SharePlanPanel v-if="pendingPlan" ref="planPanelRef" :plan="pendingPlan" @resolve="resolvePlan" />
      <ShareAskPanel v-if="pendingAsk" ref="askPanelRef" :ask="pendingAsk"
                     @submit="submitAsk" @ignore="ignoreAsk" />
    </div>
    <ChatInput
      v-if="!pendingAsk && !pendingPlan"
      ref="inputRef" v-model="draft" :resolve="chipOf" :placeholder="placeholder"
      :sending="sending" :can-send="canSend" :can-attach="canAttach"
      :accept="acceptAttr"
      @attach="openPicker" @send="send" @stop="stop" @files="onDropFiles"
      @paste="onComposerPaste" @keydown="onInputKeydown" @update:keys="onKeys"
      @chip-click="onChipClick" @ready="syncChips">
      <template #below>
        <div class="sc-foot">
          <span>内容由 AI 生成，请注意甄别</span>
          <span v-if="!isEmbed" class="sc-foot-hint">Enter 发送 · Shift + Enter 换行</span>
        </div>
      </template>
    </ChatInput>

    <!-- 正文浮层（图片灯箱 / 引用来源弹窗 / 角标悬浮卡）：与主聊天页共用一份实现。
         不传 sessionId ⇒ 来源弹窗里的代码块不给「在云端沙盒运行」（游客链路本就不暴露沙盒）。 -->
    <AnswerViewerHost />
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import { useRoute, useRouter } from 'vue-router'
// 只留本页自己画的两个图标：发送/停止、引用箭头、复制/评价/重生成、降级感叹号、附件图标
// 都已随对应叶子进各自组件（这里留着就成了「看着像在用」的死导入）
import { HistoryOutlined, PlusOutlined } from '@ant-design/icons-vue'
import { getShareInfo, getShareHistory, listShareSessions, clearShareSessions, sendShareMessage, getShareRunStatus,
         resumeShareTurn, stopShareTurn, uploadShareAttachment, submitShareFeedback,
         answerShareAsk, listSharePendingAsks, answerSharePlan, listSharePendingPlans } from '../api'
import AgentAvatar from '../components/AgentAvatar.vue'
import BrandMark from '../components/BrandMark.vue'
// 正文与浮层与主聊天页同源：图片、引用角标、来源弹窗、灯箱都走同一套，不再各写一份
import AnswerViewerHost from '../components/AnswerViewerHost.vue'
// 输入区与主对话页共用一份壳（卡片/正文与 chip 同流/工具条/拖拽落点/发送停止键）
import ChatInput from '../chat/ChatInput.vue'
// 消息列表外壳（与主对话页同一份）：行/块/气泡布局 + 提问随行材料 + 降级条 + 引用来源 + 动作行
import ChatThread from '../chat/ChatThread.vue'
// 提问卡（人在回路）：智能体一发 ask_user，服务端就挂着这一轮等答案，
// 分享页此前没接这个事件，用户读到的是「莫名其妙不动了」。待答时整块顶替打字框。
import ShareAskPanel from '../components/ShareAskPanel.vue'
// 计划卡：模型进了计划模式就要等人裁决才继续，分享页此前同样没接，死锁形状与提问卡一致
import SharePlanPanel from '../components/SharePlanPanel.vue'
import { alignTick, applyBlocks } from '../chat/projections'
// 起表/配图/done 公共合并语义单源（与主聊天页共用，分叉史见 streamMerge 头注释）
import { applyTurnStart, applyImageFrame, applyDoneCore } from '../chat/streamMerge'
// 取材判定层与主聊天页同源（白名单/限额/被拒文案只有一份，改一处两页同时生效）
import { MAX_IMAGES, MAX_FILES, MAX_FILE_MB } from '../chat/intake'
import { useShareIntake } from './sharechat/useShareIntake'
import { resolveImg } from '../utils/markdown'

const route = useRoute()
const router = useRouter()
const token = computed(() => String(route.params.token || ''))
const isEmbed = computed(() => route.query.embed === '1')

/**
 * 嵌入参数（只在 embed=1 时生效，普通分享链接不受影响）：
 * 宿主页面通过 query 控制外观，不需要问渠侧为每个接入方改代码。
 * - no-tool=1   隐藏输入区工具条（附件/图片入口），适合纯问答挂件
 * - compact=1   更紧的内边距（小尺寸挂件）
 * - color=#hex  品牌色覆盖（只接受合法 hex，脏值直接忽略——CSS 变量注入是 XSS 面）
 * - placeholder=… 输入框占位提示（≤50 字，超长截断）
 * - autoOpen=1  加载后自动聚焦输入框
 */
const embedParam = name => isEmbed.value ? String(route.query[name] ?? '') : ''
const embedNoTool = computed(() => embedParam('no-tool') === '1')
const embedCompact = computed(() => embedParam('compact') === '1')
const embedAutoOpen = computed(() => embedParam('autoOpen') === '1')
const embedColor = computed(() => {
  const c = embedParam('color')
  return /^#[0-9a-fA-F]{3,8}$/.test(c) ? c : ''
})
const embedPlaceholder = computed(() => embedParam('placeholder').slice(0, 50))
const pageClass = computed(() => ({
  embed: isEmbed.value,
  'embed-notool': embedNoTool.value,
  'embed-compact': embedCompact.value,
}))
const embedStyle = computed(() => embedColor.value
  ? { '--app-accent': embedColor.value, '--app-accent-weak': embedColor.value + '1a', '--app-accent-border': embedColor.value + '66' }
  : {})

/** 待答提问卡（人在回路）。非空时整块顶替打字框——模型正卡在那根工具线程上等答案。 */
const pendingAsk = ref(null)
const askPanelRef = ref(null)
/** 待批计划卡（人在回路）。与提问卡同形：待裁决时整块顶替打字框。 */
const pendingPlan = ref(null)
const planPanelRef = ref(null)

const info = ref({ name: '', description: '', icon: '', isBuiltin: false })
/**
 * 游客能力位与限额（来自 /share/{token}/info）。
 * 默认全关：拿不到 info 时页面也不该先给一个"能发图"的假入口——能力位是发布者授的权，
 * 猜错的方向只能是更保守的那一侧。
 */
const cap = ref({ guestImages: false, guestFiles: false, maxImages: MAX_IMAGES, maxImageMb: 10,
                  maxAttachments: MAX_FILES, maxAttachmentMb: MAX_FILE_MB, maxQuestionChars: 8000 })
const messages = ref([])
const draft = ref('')
const sending = ref(false)
// 历史消息加载中（首屏恢复与切换会话共用）：空态必须在它结束后才渲染，否则加载过程看起来像"没聊过"
const loading = ref(false)
const listEl = ref(null)
const sessionId = ref('')
const sessions = ref([])
const histOpen = ref(false)
const histLoading = ref(false)
const histErr = ref('')
const askClear = ref(false)
let controller = null

/** 输入区组件的句柄：开系统选择器、以及 Composer 的 sync/repaint 都走它 */
const inputRef = ref(null)

const visitorId = () => {
  try {
    let v = localStorage.getItem('share_visitor_id')
    if (!v) {
      v = (crypto.randomUUID ? crypto.randomUUID() : 'v' + Date.now() + Math.random().toString(36).slice(2)).replace(/-/g, '')
      localStorage.setItem('share_visitor_id', v)
    }
    return v
  } catch (e) { return 'v' + Date.now() }
}

/** 取材域（选择/拖入/粘贴/上传/chip 对账）：send 用可变转发避免与下方的 send 形成循环依赖 */
let sendNow = () => {}
const intake = useShareIntake({
  cap, token, visitorId, sending, inputRef, send: (...a) => sendNow(...a)
})
const {
  pendingImages, pendingFiles, canAttach, acceptAttr, hasUploading,
  openPicker, onDropFiles, onComposerPaste,
  clearPending, chipOf, syncChips, onKeys, onChipClick, onInputKeydown, currentPayload
} = intake

const placeholder = computed(() => embedPlaceholder.value
  || (canAttach.value ? '输入你的问题，或加上图片/文件…' : '输入你的问题…'))
const welcomeHint = computed(() => canAttach.value
  ? '在下方输入你的问题；图片和文件可以直接拖进来、粘贴进来，或者点左侧的加号添加。'
  : '在下方输入你的问题，我会基于所配置的资料与能力回答。')
const canSend = computed(() => !!draft.value.trim() && !sending.value && !hasUploading())

/** 当前这段会话的指针（只存这一个，其余靠后端按访客 uid + 智能体列出）；传空=不落盘并清掉 */
function rememberSession (id) {
  sessionId.value = id || ''
  try {
    if (id) localStorage.setItem('share_session_' + token.value, id)
    else localStorage.removeItem('share_session_' + token.value)
  } catch (e) { /* 隐私模式下 localStorage 不可用，只是刷新后不记忆，不影响对话 */ }
}

/** 首轮就先生成 sessionId 随请求带上：服务端 ensureSession 会按这个 id 落会话并归属当前访客。
 *  若等 done 帧才回传 id，流死在 done 之前时前端永远不知道 sessionId——
 *  停止（POST /chat/stop 缺参被挡）、续聊全都点不到名。 */
function mintSessionId () {
  if (sessionId.value) return sessionId.value
  const sid = (crypto.randomUUID ? crypto.randomUUID() : 's' + Date.now() + Math.random().toString(36).slice(2)).replace(/-/g, '')
  rememberSession(sid)
  return sid
}

/** 历史消息 → 页面消息（首屏恢复与切换会话同一份口径）。
 *  <p>messageId / degradations 都取自后端**已经在下发**的字段（SessionService.toMessageMap）：
 *  若只留 role/content/images/sources，降级提示就看不见、评价也没有落点。 */
const mapHistory = rows => (Array.isArray(rows) ? rows : [])
  .filter(m => m && m.content)
  .map(m => applyBlocks({
    role: m.role === 'user' ? 'user' : 'ai', content: m.content,
    messageId: m.messageId || '',
    // 图片与引用随消息一起落库（后端 toMessageMap 同源输出），刷新后不必重问一遍才有图
    images: Array.isArray(m.images) ? m.images : [],
    sources: Array.isArray(m.sources) ? m.sources : [],
    // 附件（含 fileId）：attachments 给气泡展示、attachData 给重新生成带走凭据——
    // 两个字段名与主对话页一致（共享的 ChatThread/UserBubble 按 attachments 取展示列表）
    attachments: Array.isArray(m.attachments) ? m.attachments : [],
    attachData: Array.isArray(m.attachments) ? m.attachments : [],
    degradations: Array.isArray(m.degradations) ? m.degradations : [],
    // 既有评价（后端按 messageId 回填，与登录态同口径）：不回填的话刷新后按钮显示成没评过，
    // 游客会以为反馈丢了再点一次
    fb: (m.fb === 0 || m.fb === 1) ? m.fb : null,
    // 整轮用时随 tokens 落库：不带上它，分享页刷新后「用时」整条消失（主对话页早就带着）
    tokens: (m.tokens && typeof m.tokens === 'object') ? m.tokens : null,
    srcOpen: true
  }, m.blocks))

/** 会话行的时间标签：今天带时分（一天内多段对话靠时间区分），更早给相对/日期标签 */
function timeText (v) {
  const d = Array.isArray(v) ? new Date(v[0], (v[1] || 1) - 1, v[2] || 1, v[3] || 0, v[4] || 0)
    : (v ? new Date(v) : null)
  if (!d || isNaN(d.getTime())) return ''
  const now = new Date()
  const t0 = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const t = d.getTime()
  if (t >= t0) return '今天 ' + d.toTimeString().slice(0, 5)
  if (t >= t0 - 86400000) return '昨天'
  if (t >= t0 - 6 * 86400000) return '本周'
  return `${d.getMonth() + 1}/${d.getDate()}`
}

/** 拉自己的历史会话列表。失败必须显式报错并可重试——显示成空列表会被读成"之前那段没保存" */
async function loadSessions () {
  if (histLoading.value) return
  histLoading.value = true
  histErr.value = ''
  askClear.value = false
  try {
    const r = await listShareSessions(token.value, visitorId())
    sessions.value = (r.data && r.data.items) || []
  } catch (e) {
    histErr.value = e.message || '历史对话加载失败'
  } finally {
    histLoading.value = false
  }
}

async function openSession (id) {
  if (sending.value || id === sessionId.value) { histOpen.value = false; return }
  histOpen.value = false
  rememberSession(id)
  messages.value = []
  loading.value = true
  try {
    const r = await getShareHistory(token.value, id, visitorId())
    messages.value = mapHistory(r.data)
  } catch (e) {
    message.error(e.message || '这段对话加载失败')
  } finally {
    loading.value = false
    scrollBottom()
  }
  // 提问/计划卡是页面级单例，换会话必须先撤下旧会话的那张，再按新会话取回自己的——
  // 不撤就是 X 的待答面板顶在 Y 的会话上，答题目标完全错位
  pendingAsk.value = null
  pendingPlan.value = null
  restorePendingAsk()
  restorePendingPlan()
  attachRunning()
}

/** 开一段新对话：只清指针与页面，会话仍由后端在首条消息时创建（不会攒出空会话） */
function newSession () {
  if (sending.value || !messages.value.length) return
  clearPending()
  rememberSession('')
  messages.value = []
}

/** 清除自己在该链接下的全部对话（服务端删数据，不是只清本机缓存）；成功后当前线程一并清空 */
async function clearSessions () {
  if (sending.value) return
  try {
    const r = await clearShareSessions(token.value, visitorId())
    const n = (r.data && r.data.deleted) || 0
    sessions.value = []
    askClear.value = false
    clearPending()
    rememberSession('')
    messages.value = []
    histOpen.value = false
    message.success(n ? '已清除 ' + n + ' 段对话' : '已清除')
  } catch (e) {
    message.error(e.message || '清除失败，请重试')
  }
}

const scrollBottom = () => nextTick(() => {
  if (listEl.value) listEl.value.scrollTop = listEl.value.scrollHeight
})

onMounted(async () => {
  // 访客会话绑定到 token（不同分享互不串会话）
  try { sessionId.value = localStorage.getItem('share_session_' + token.value) || '' } catch (e) { sessionId.value = '' }
  try {
    const r = await getShareInfo(token.value)
    if (r && r.success !== false) {
      const d = r.data || {}
      info.value = d
      // 能力位与限额：只认后端下发的，缺失一律按"没开"（保守侧）
      cap.value = {
        guestImages: !!d.guestImages,
        guestFiles: !!d.guestFiles,
        maxImages: d.maxImages || MAX_IMAGES,
        maxImageMb: d.maxImageMb || 10,
        maxAttachments: d.maxAttachments || MAX_FILES,
        maxAttachmentMb: d.maxAttachmentMb || MAX_FILE_MB,
        maxQuestionChars: d.maxQuestionChars || 8000
      }
    }
  } catch (e) {
    // 分享不存在/已停用：不留在本页弹 toast（游客面对的是半空的对话壳），
    // 整页跳独立 401 页，后端给的具体原因带过去展示
    router.replace({ path: '/error', query: { code: '401', msg: e.message || '分享链接无效或已停止访问' } })
    return
  }
  // 刷新恢复：有会话则拉最近历史（只能取到自己的会话，后端按访客 uid 校验）
  if (sessionId.value) {
    loading.value = true
    try {
      const r = await getShareHistory(token.value, sessionId.value, visitorId())
      messages.value = mapHistory(r.data)
      // 取不到消息说明这个指针不属于当前访客（换浏览器/访客标识被清）——留着它每次提问都会被
      // 后端按归属判 403，且此时页面是空态、没有入口可清，必须就地放弃、当新对话开。
      if (!messages.value.length) rememberSession('')
      scrollBottom()
    } catch (e) { /* 历史失败不阻塞对话 */ } finally { loading.value = false }
    attachRunning()   // 刷新时这一轮可能还在跑（关掉页面它照旧继续），接回来给它长完
    restorePendingAsk() // 更要紧的是这一轮可能正卡在提问上——不取回卡片就是「看不见、后端一直等」
    restorePendingPlan() // 计划卡同理
  }
  // 嵌入挂件：autoOpen=1 时加载完即聚焦输入框（挂件嵌在业务页里，用户点到达标即想打字）
  if (embedAutoOpen.value) {
    await nextTick()
    inputRef.value?.focus?.()
  }
})
onUnmounted(() => {
  if (controller) controller.abort()
})

function send () {
  const text = draft.value.trim()
  if (sending.value) return
  if (!text) { message.warning('请输入问题'); return }
  if (text.length > cap.value.maxQuestionChars) {
    message.warning(`单条内容过长（最多 ${cap.value.maxQuestionChars} 字）`)
    return
  }
  if (hasUploading()) { message.warning('还有附件在上传中，请稍候再发'); return }
  const { images, attachments } = currentPayload()
  draft.value = ''
  clearPending()
  messages.value.push({ role: 'user', content: text, images, attachments, attachData: attachments })
  // 必须用 reactive 包一条消息：直接 push 普通对象再回头改 `ai.content` 是**绕过代理**的写入，
  // 不触发重渲染（症状：正文永远不出现，页面只显示空气泡 + 停止键）。
  const ai = newAiMessage()
  messages.value.push(ai)
  sending.value = true
  scrollBottom()
  controller = new AbortController()
  sendShareMessage(token.value, {
    sessionId: mintSessionId(), visitorId: visitorId(), message: text, images, attachments
  }, {
    signal: controller.signal,
    ...shareStreamHandlers(ai)
  })
}

sendNow = send

/** 一条等待中的回答（发起与接流共用同一形状） */
const newAiMessage = () => reactive({
  role: 'ai', content: '', images: [], sources: [], degradations: [],
  messageId: '', fb: null, srcOpen: true, time: Date.now(), turnClockFromServer: false,
  turnMs: 0, humanWaitMs: 0, failed: false, loading: true
})

/** 开一轮要把「整轮用时」那三条数复位：TurnBar 跑着时读 time 当起点，答完读 done 带回的
 *  墙钟。重新生成复用同一个消息对象，漏一下就是上一轮的秒数接着往这轮上加。 */
function resetAiTurn (ai) {
  ai.time = Date.now()
  ai.turnClockFromServer = false
  ai.turnMs = 0
  ai.turnPrepMs = 0
  ai.humanWaitMs = 0
  ai.failed = false
  ai.loading = true
}

/**
 * 一轮问答的回调（发起与断线接流共用一份）：逐字正文、图片、收尾汇总。
 * 抽出来是为了「接回来的这一轮」和「一直看着的这一轮」在屏幕上长得一样。
 */
function shareStreamHandlers (ai) {
  return {
    // 服务端起表基准（开流第一帧）：合并语义在 streamMerge.applyTurnStart 单源，与主聊天页共用
    onTurnStart: payload => {
      applyTurnStart(ai, payload, alignTick)
    },
    onToken: t => {
      ai.content += t
      scrollBottom()
    },
    // 图片按到达顺序整组下发（[图片N] 的 N 就是这个数组的下标）：合并语义在 streamMerge 单源，
    // 非法帧不动已下发的图（此前这里用的是「清空」旧语义，与主页面早已分叉，现收敛）
    onImage: payload => {
      applyImageFrame(ai, payload)
    },
    onDone: d => {
      sending.value = false
      ai.loading = false
      // done.content 是本轮落库版汇总：公共字段（正文/配图/来源/模型/思考/用时/消息 ID）
      // 由 streamMerge.applyDoneCore 一次合并，与主聊天页同一份实现
      try {
        const p = JSON.parse(d.content || '{}')
        applyDoneCore(ai, p)
        // 终态显示块：与主对话页同源，分享页仍只渲染答案通道
        if (p.blocks && typeof p.blocks === 'object') applyBlocks(ai, p.blocks)
        if (Array.isArray(p.degradations)) ai.degradations = p.degradations
      } catch (e) { /* 汇总解析失败：正文已在流式里累积完，不影响可读 */ }
      // 首轮由服务端建会话：done 带回 sessionId，持久化供刷新恢复
      if (d && d.sessionId) rememberSession(d.sessionId)
      scrollBottom()
    },
    onError: msg => {
      sending.value = false
      ai.loading = false
      ai.failed = true
      if (!ai.content) ai.content = '⚠️ ' + (msg || '回答失败')
      else message.warning(msg || '本轮中断')
      scrollBottom()
    },
    // 提问卡：payload 是 {askId,questions,timeoutMs}。这一帧到达时 SSE 还开着、
    // 服务端正阻塞等答案，所以这里**不能**收尾 sending —— 答案送出后同一条流会继续吐字。
    onAskUser: payload => {
      try {
        const p = JSON.parse(payload)
        if (!p || !p.askId || !Array.isArray(p.questions) || !p.questions.length) return
        pendingAsk.value = { ...p, expired: false, live: true }
        scrollBottom()
      } catch (e) { /* 形状不对就当没收到，不能让一张坏卡把整页打挂 */ }
    },
    onDeepPlanApproval: payload => {
      try {
        const p = typeof payload === 'string' ? JSON.parse(payload) : payload
        if (!p || !p.planApprovalId) return
        pendingPlan.value = { ...p, expired: false, live: true }
        scrollBottom()
      } catch (e) { /* 同上 */ }
    }
  }
}

/** 裁决计划：四种出口都走同一个端点，语义与登录态一致 */
async function resolvePlan (payload) {
  const card = pendingPlan.value
  if (!card) return
  try {
    const r = await answerSharePlan(token.value, card.planApprovalId, visitorId(), payload)
    if (r && r.success === false) throw new Error(r.msg || '裁决没送达')
    planPanelRef.value?.settle(true)
    setTimeout(() => { pendingPlan.value = null }, 700)
  } catch (e) {
    planPanelRef.value?.settle(false)
    message.error(e?.message || '这一轮的计划已失效，请重新提问')
    pendingPlan.value = null
  }
}

/** 提交/忽略提问：走游客作答端点，归属按「提问行 → 会话 → 访客」两跳认 */
async function submitAsk (answers) {
  const ask = pendingAsk.value
  if (!ask) return
  try {
    const r = await answerShareAsk(token.value, ask.askId, visitorId(), { answers })
    if (r && r.success === false) throw new Error(r.msg || '作答没送达')
    askPanelRef.value?.settle(true)
    // 面板撤下要等一小会儿，让「已提交」这个态被看见
    setTimeout(() => { pendingAsk.value = null }, 700)
  } catch (e) {
    askPanelRef.value?.settle(false)
    message.error(e?.message || '这一轮的提问已失效，请重新提问')
    pendingAsk.value = null
  }
}

async function ignoreAsk () {
  const ask = pendingAsk.value
  if (!ask) return
  try {
    await answerShareAsk(token.value, ask.askId, visitorId(), { ignore: true })
  } catch (e) { /* 忽略失败不拦用户：超时路径自己会把这一轮收掉 */ }
  pendingAsk.value = null
}

/** 刷新/换设备后把还挂着的提问卡取回来，否则「卡片看不见、后端一直等」这半条死锁还在 */
async function restorePendingAsk () {
  if (!sessionId.value) return
  try {
    const r = await listSharePendingAsks(token.value, sessionId.value, visitorId())
    const items = r?.data?.items || []
    // live=false=服务重启后唤醒句柄已失，挂出来用户填完提交必吃「已失效」——不挂（引擎侧同口径）
    const live = items.filter(i => !i.expired && i.live !== false)
    if (live.length) pendingAsk.value = { ...live[0], expired: false, live: !!live[0].live }
  } catch (e) { /* 取不回卡片不影响正常聊天 */ }
}

/** 计划卡同理：刷新后不取回来，就是「卡片看不见、后端一直等」的那半条死锁 */
async function restorePendingPlan () {
  if (!sessionId.value) return
  try {
    const r = await listSharePendingPlans(token.value, sessionId.value, visitorId())
    const items = r?.data?.items || []
    const live = items.filter(i => !i.expired && i.live !== false)
    if (live.length) pendingPlan.value = { ...live[0], expired: false, live: !!live[0].live }
  } catch (e) { /* 同上 */ }
}

/**
 * 刷新/切会话后接回正在跑的这一轮：先探测（没有就不开通道），有才挂一条新通道。
 * <p>分享页若只按「按历史回显」恢复——正在生成的那一轮要等它落库后才看得见，
 * 用户刷新后面对的是一个不动的界面，读成「卡住了」。
 */
const attaching = ref(false)
async function attachRunning () {
  const sid = sessionId.value
  if (!sid || sending.value || attaching.value) return
  attaching.value = true
  let running = false
  let snap = null
  try {
    const r = await getShareRunStatus(token.value, sid, visitorId())
    running = !!(r && r.data && r.data.running)
  } catch (e) { /* 探测失败不打扰：分享页首要还是能用，实在在跑的话下一次刷新再接 */ } finally { attaching.value = false }
  if (!running) return
  // 探测这一跳的窗口里页面可能已变（游客点了另一段历史、或已发了新问题在途）：
  // 气泡要 push 进的线程、要锁的输入框、要覆盖的 controller 都已换主——不作废就串台/停不掉
  if (sessionId.value !== sid || sending.value) return
  const ai = newAiMessage()
  messages.value.push(ai)
  sending.value = true
  scrollBottom()
  controller = new AbortController()
  resumeShareTurn(token.value, sid, visitorId(), {
    signal: controller.signal,
    ...shareStreamHandlers(ai),
    // 快照：此刻为止的正文/图片/引用一次给全，之后只收快照之后的增量（序号去重在 api 内核里）
    onSnapshot: payload => {
      try {
        snap = typeof payload === 'string' ? JSON.parse(payload) : payload
      } catch (e) { snap = null }
      if (!snap || snap.running === false) {
        // 探测与接流之间那一轮正好收尾：按历史回显，别留一颗空转的气泡
        sending.value = false
        ai.loading = false
        if (!ai.content) ai.content = ''
        reloadHistoryQuietly()
        return
      }
      if (typeof snap.content === 'string') ai.content = snap.content
      if (Array.isArray(snap.images)) ai.images = snap.images
      if (Array.isArray(snap.sources)) ai.sources = snap.sources
      // 游客快照只带 answer 块：接流时按它把正文收敛为答案
      if (snap.blocks && typeof snap.blocks === 'object') applyBlocks(ai, snap.blocks)
      // 同主对话页：接上的这一轮按服务端已跑时长续表，不从 0 重新起跳。按墙钟接
      //（含开轮前准备）；基准只认第一份，重锚会让秒表往回跳。
      if (!ai.turnClockFromServer) {
        ai.time = Date.now() - snap.wallMs
        ai.turnClockFromServer = true
        alignTick(ai.time)
      }
      if (typeof snap.prepMs === 'number') ai.turnPrepMs = snap.prepMs
      scrollBottom()
    }
  })
}

/** 静默重载历史（接流落空时用：这一轮已经落库，按历史显示最准） */
async function reloadHistoryQuietly () {
  const sid = sessionId.value
  if (!sid) return
  try {
    const r = await getShareHistory(token.value, sid, visitorId())
    const list = mapHistory(r.data)
    if (list.length) messages.value = list
  } catch (e) { /* 历史拉不动就保持现状，别把已有内容清成空白 */ }
}

function stop () {
  // 先叫停服务端那一轮：本轮已挂到运行总线上（为了刷新能接回来），
  // 只 abort 前端这条通道会让它继续在后台跑满宽限期——用户按了停止却还在烧额度
  if (sessionId.value) {
    stopShareTurn(token.value, sessionId.value, visitorId()).catch(() => { /* 停不掉不算失败：那一轮可能刚结束 */ })
  }
  if (controller) controller.abort()
  sending.value = false
  // 中断要把这一轮**整条撤掉**，不能只置 sending=false——那样「正在溯源」那一行会永久
  // 卡在页面上（后续新消息也压不掉它）。补一句「已停止生成」占位气泡，
  // 但那是空的回答，留在对话里比不留更碍眼；用户点了停止，要的就是"没这条"。
  // 判据必须是 'ai'：这页从历史回显到本地气泡都用 'ai'/'user'，写成别的名义上是撤气泡、
  // 实际上是两条分支都不执行（空泡留着呼吸、已出正文的那条永远停在流式态）
  const cur = messages.value[messages.value.length - 1]
  if (cur && cur.role === 'ai' && !cur.content) messages.value.pop()
  // 已出正文的那条要撤掉 loading：否则这一轮永远停在流式态，正文里的图表不会被补画
  else if (cur && cur.role === 'ai') cur.loading = false
  scrollBottom()
}

// ==================== 回答动作：复制 / 评价 / 重新生成 ====================
/** 服务端图片 URL → data URL：重新生成要把原图原样带走，而历史回放的图只剩带签名的 URL，
 *  直接发出去会被服务端的 data:image/ 前缀校验拒掉。签名有效期内 fetch 得到，过期就放弃这张 */
const fetchToDataUrl = async url => {
  const r = await fetch(url)
  if (!r.ok) throw new Error('HTTP ' + r.status)
  const b = await r.blob()
  return new Promise((resolve, reject) => {
    const fr = new FileReader()
    fr.onload = () => resolve(fr.result)
    fr.onerror = () => reject(new Error('读取失败'))
    fr.readAsDataURL(b)
  })
}


/**
 * 提交评价（一击完成，不弹输入框）。
 * <p>登录态那边点👎会弹一个可选的意见框；公开链接上刻意省掉这一步——访客是路人，
 * 多一步就少一大截反馈量，而"这一条被踩了"本身已经是最有价值的那条信号。
 */
async function fb (m, rating) {
  if (m.fb != null || !m.messageId || sending.value) return
  // 乐观置位：按钮立即变灰，避免连点产生两条反馈请求（服务端按 messageId 唯一，重复写只会覆盖）
  m.fb = rating
  try {
    const r = await submitShareFeedback(token.value, {
      messageId: m.messageId, visitorId: visitorId(), rating
    })
    if (r && r.success === false) throw new Error(r.msg || '反馈失败')
    message.success(rating === 1 ? '谢谢，已记为有帮助' : '谢谢，已记为没帮助')
  } catch (e) {
    m.fb = null   // 失败要退回可评状态，否则用户以为评上了、其实没落库
    message.error(e.message || '反馈失败，请稍后再试')
  }
}

/**
 * 重新生成这一条回答：找到它对应的提问，按原样（含图片/附件）重发一轮。
 * <p>与登录态同一套语义：{@code regenerate=true} 让服务端跳过用户消息的重复落库，
 * 并带上 {@code replaceMessageId}（工作流驱动的智能体据此软删旧回答）。
 * <p>只在最后一条回答上提供入口：中间那轮重跑会与后面几轮的历史错位。
 */
async function regenerate (aiIndex) {
  if (sending.value) return
  const ai = messages.value[aiIndex]
  if (!ai || ai.role !== 'ai') return
  let ui = -1
  for (let i = aiIndex - 1; i >= 0; i--) {
    if (messages.value[i].role === 'user') { ui = i; break }
  }
  if (ui < 0) { message.warning('找不到这一轮对应的问题'); return }
  const q = messages.value[ui]
  // 图片：本会话刚发的是 data URL，历史回放的是签名 URL——后者抓回字节才能重发。
  // 抓不回来（签名过期/文件已清）就只重生成文字部分，并且说出来，不然用户以为图也带上了
  const images = []
  if (cap.value.guestImages) {
    let dropped = 0
    for (const u of (q.images || [])) {
      if (String(u).startsWith('data:')) { images.push(u); continue }
      try { images.push(await fetchToDataUrl(resolveImg(u))) } catch (e) { dropped++ }
    }
    if (dropped) message.warning(`有 ${dropped} 张图片已无法重新发送，本次只按文字重新生成`)
  }
  // 附件：只带仍然有效的 fileId（后端会按访客目录再复核一次归属与是否过期）
  const attachments = cap.value.guestFiles
    ? (q.attachData || []).filter(a => a && a.fileId).map(a => ({ fileId: a.fileId }))
    : []
  if (cap.value.guestFiles && (q.attachData || []).length > attachments.length) {
    message.warning('部分附件已失效，本次重新生成不带它们')
  }
  // 视图上把这一条换掉：新回答接管同一条气泡，旧内容不再占位。
  // replaceMessageId 必须**先取下来**再清 ai.messageId——顺序反过来就是把自己刚清空的空串发上去，
  // 旧回答不会被替换，刷新后同一问会挂着两条回答
  const replaceId = ai.messageId || undefined
  ai.content = ''
  ai.images = []
  ai.sources = []
  ai.degradations = []
  ai.fb = null
  ai.messageId = ''
  resetAiTurn(ai)
  sending.value = true
  scrollBottom()
  controller = new AbortController()
  sendShareMessage(token.value, {
    sessionId: mintSessionId(), visitorId: visitorId(), message: q.content,
    images, attachments, regenerate: true, replaceMessageId: replaceId
  }, {
    signal: controller.signal,
    ...shareStreamHandlers(ai)
  })
}
</script>

<style scoped src="./sharechat/ShareChatPage.css"></style>
