// @ts-check
// 移动壳浮层逻辑（从 MobileChatPage.vue 抽出）：来源详情 sheet、反馈 sheet、编辑重发全屏层。
import { nextTick, onUnmounted, reactive, ref, watch } from 'vue'

export function useMobileOverlays (deps) {
  const { box, refOpen, messages, loading, streamAnswer, message, getKnowledgeDetail, apiSubmitFeedback,
    addSheet, removeSheet, roundOpen, roundIdx } = deps

  // 来源详情（移动端用 sheet 展示，替代 PC 的弹窗）
  const src = reactive({ visible: false, title: '', snippet: '', content: '', images: [], url: '', loading: false })

  function focusHitlM (kind) {
    refOpen.value = false
    if (kind !== 'approval') return
    nextTick(() => {
      const el = box.value && box.value.querySelector('.approval')
      if (el) el.scrollIntoView({ block: 'center', behavior: 'smooth' })
    })
  }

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

  function fillExternalSource (s) {
    src.title = (s.siteName || (s.origin === 'MCP' ? 'MCP 来源' : '联网来源')) + (s.title ? ' §' + s.title : '')
    src.snippet = s.snippet || '（该来源未提供摘要）'
    src.url = s.url || ''
  }

  async function fillKnowledgeSource (s) {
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
  const closeSource = () => { src.visible = false }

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
  const closeFeedback = () => { fb.open = false }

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

  watch(messages, () => {
    if (edit.idx == null) return
    if ((messages.value[edit.idx] || {}).messageId !== edit.mid) closeEdit()
  })

  let editToken = 0
  watch(() => edit.open, v => {
    if (v && !editToken) editToken = addSheet(closeEdit, 1250)
    else if (!v && editToken) { removeSheet(editToken); editToken = 0 }
  })
  onUnmounted(() => { if (editToken) { removeSheet(editToken); editToken = 0 } })

  const confirmEdit = () => {
    const mi = edit.idx
    const old = mi != null ? messages.value[mi] : null
    const txt = edit.text.trim()
    if (!old || old.role !== 'user') { closeEdit(); return }
    if (!txt) { message.warning('内容不能为空'); return }
    if (txt === old.content) { closeEdit(); return }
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

  // 过程回放（事件账本）
  const eventsOpen = ref(false)
  const eventsTurnId = ref('')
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

  return {
    src, focusHitlM, revealApprovalCard, openSourceDetail, closeSource,
    eventsOpen, eventsTurnId, eventsMsg, eventsQuestion, openEvents, openRoundEvents,
    fb, submitFeedback, doFeedback, closeFeedback,
    edit, startEdit, closeEdit, confirmEdit,
  }
}
