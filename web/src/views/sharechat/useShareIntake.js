// @ts-check
// 分享页「取材」域（从 ShareChatPage.vue 抽出）：选择/拖入/粘贴/长文本转附件、上传、
// chip 与数组的对账、发送载荷组装。
//
// 抽出理由：约 230 行，只关心「用户把哪些材料挂进了输入区」；与问答流、历史会话、
// 计划/提问卡都无关。chip 契约（数组→DOM 的 syncChips、DOM→数组的 onKeys）在这里成对出现，
// 拆开读就容易只改一边。

import { computed, reactive, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { uploadShareAttachment } from '../../api'
import { openImages } from '../../chat/answerViewer'
import { fmtSize } from '../../chat/projections'
import {
  MAX_IMAGES, MAX_FILES, MAX_FILE_MB, SUPPORTED_EXTS, REJECT,
  classifyIntake, rejectText, compressImage, pasteFilesOf, isLongPaste, pasteNameOf, isImageFile
} from '../../chat/intake'

/**
 * chip 契约（从 useShareIntake 再拆）：数组→DOM 的 syncChips 与 DOM→数组的 onKeys 成对出现，
 * 单独成一个工厂，读的时候不会只改一边。
 */
function useShareChips({ pendingImages, pendingFiles, inputRef }) {
  /* ==================== chip 契约（与主对话页同一套：见 chat/Composer.vue 的三条边界）==================== */
  /** 已挂进编辑区的 chip key（按 DOM 顺序）。Composer 只在「父级改了值」与「我们打了字」之间做区分，
   *  删除动作要靠它反推是哪一条被删了 */
  const inlineKeys = ref([])
  /** key → 画成什么样。名称/体积/上传进度/失败态都取自**数组**（DOM 只是呈现） */
  function chipOf(key) {
    if (!key) return null
    if (/^f\d+$/.test(key)) {
      const f = pendingFiles.value.find(x => x.chipKey === key)
      if (!f) return null
      return {
        kind: 'file', icon: 'file',
        name: f.name,
        sub: f.uploading ? '上传中…' : (f.error ? '上传失败' : fmtSize(f.size)),
        state: f.uploading ? 'uploading' : (f.error ? 'err' : ''),
        title: f.error || f.name, delTitle: '移除该附件',
        fileId: f.fileId || '', mime: f.mime || '', size: f.size || 0
      }
    }
    if (/^p\d+$/.test(key)) {
      const p = pendingImages.value.find(x => x.chipKey === key)
      if (!p) return null
      return { kind: 'img', icon: 'img', name: '', thumb: p.dataUrl,
               title: '待发送图片（悬浮可看大图）', delTitle: '移除该图片' }
    }
    return null
  }
  /** 数组 → 编辑区：增的插到光标处、减的摘掉节点，顺带重画（上传进度/体积/失败态都在 chip 上） */
  function syncChips() {
    const cp = inputRef.value
    if (!cp) return
    cp.sync(desiredKeys())
    cp.repaint()
    inlineKeys.value = cp.domKeys()
  }
  const desiredKeys = () => [...pendingImages.value.map(p => p.chipKey), ...pendingFiles.value.map(f => f.chipKey)]
  /** DOM → 数组：Backspace 删掉一颗 chip 等于取消那条材料（不剪枝的话引用还在生效、卡片却没了） */
  function onKeys(keys) {
    const keep = new Set(keys)
    const gone = new Set(inlineKeys.value.filter(k => !keep.has(k)))
    inlineKeys.value = keys
    if (!gone.size) return
    if (pendingImages.value.some(p => gone.has(p.chipKey))) {
      pendingImages.value = pendingImages.value.filter(p => !gone.has(p.chipKey))
    }
    if (pendingFiles.value.some(f => gone.has(f.chipKey))) {
      pendingFiles.value = pendingFiles.value.filter(f => !gone.has(f.chipKey))
    }
  }
  /** 点图片 chip：开灯箱看大图（附件没有可点开的全文，全名已在悬浮提示里） */
  function onChipClick(key) {
    const d = chipOf(key)
    if (d && d.kind === 'img') {
      const i = pendingImages.value.findIndex(p => p.chipKey === key)
      if (i >= 0) openImages(pendingImages.value.map(x => x.dataUrl), i)
    }
  }
  return { chipOf, syncChips, onKeys, onChipClick }
}

/**
 * @param {object} deps
 * @param {any} deps.cap 能力位与限额（ref）
 * @param {any} deps.token 分享令牌（ref）
 * @param {() => string} deps.visitorId 访客标识
 * @param {any} deps.sending 发送中（ref）
 * @param {any} deps.inputRef 输入区组件句柄（ref）
 * @param {() => void} deps.send 发送动作（回车触发）
 */
export function useShareIntake({ cap, token, visitorId, sending, inputRef, send }) {
  /** 待发送的图片与附件。它们是**数据**，编辑区里的 chip 是**呈现**——
   *  两边靠 syncChips（数组→DOM）与 onKeys（DOM→数组剪枝）对账，与主对话页同一套契约 */
  const pendingImages = ref([])
  const pendingFiles = ref([])
  /** 待发送 chip 的编号源：fileId 要等上传响应回来才有，之前总得有个稳定身份，
   *  否则"这颗 chip 对应数组里哪一条"只能靠文件名猜，重名就串号 */
  let chipSeq = 0
  const canAttach = computed(() => cap.value.guestImages || cap.value.guestFiles)
  /** 前端预检取「前端默认」与「服务端下发」的较严一档：服务端才是权威，前端不能比它宽松
   *  （否则用户白传一趟才被拒），也不该比它更严（否则功能看起来莫名少了一截） */
  const limits = computed(() => ({
    maxImages: Math.max(1, Math.min(MAX_IMAGES, cap.value.maxImages || MAX_IMAGES)),
    maxFiles: Math.max(1, Math.min(MAX_FILES, cap.value.maxAttachments || MAX_FILES)),
    maxFileMb: Math.max(1, Math.min(MAX_FILE_MB, cap.value.maxAttachmentMb || MAX_FILE_MB))
  }))
  /** 选择器的接收类型：只收能力位允许的那几类，让系统选择器自己就灰掉不支持的格式 */
  const acceptAttr = computed(() => {
    const parts = []
    if (cap.value.guestImages) parts.push('image/*')
    if (cap.value.guestFiles) parts.push(...SUPPORTED_EXTS.map(e => '.' + e))
    return parts.join(',') || undefined
  })
  const hasUploading = () => pendingFiles.value.some(f => f.uploading)

  /* ==================== 取材：选择 / 拖入 / 粘贴 / 长文本 ==================== */
  /** 点「+」：分享页没有 + 面板，直接开系统选择器（主对话页那侧是展开面板，各取所需） */
  function openPicker() {
    if (sending.value) return
    inputRef.value?.openPicker()
  }
  /** 选择器收下来的文件 */
  function onPickedFiles(files) {
    if (sending.value) return
    addFiles(files)
  }
  // 拖拽的进出场与「只有真拖着文件才亮提示」的判据都在 ChatInput 里（它自己数 dragDepth），
  // 这里只接文件数组；生成中不收（本页没有插话能力，收了也发不出去）
  function onDropFiles(files) {
    if (sending.value) return
    addFiles(files)
  }
  /** 粘贴：带文件的交给附件管线（Composer 已 preventDefault，不会把文件名当文本插进正文）；
   *  超长文本转成附件（问题正文有长度上限，整篇文档塞进去只会被拒）。
   *  返回 true 表示这次粘贴已被本页消费——Composer 据此决定还要不要把纯文本插进光标处 */
  function onComposerPaste(e) {
    if (!canAttach.value || sending.value) return
    const files = pasteFilesOf(e.clipboardData)
    if (files.length) { addFiles(files); return }
    if (isLongPaste(e.clipboardData)) {
      addFiles([new File([e.clipboardData.getData('text/plain')], pasteNameOf(pendingFiles.value), { type: 'text/plain' })])
      message.info('粘贴的长文本已转为附件')
    }
  }
  /**
   * 取材统一入口：判定在 intake.js（与主聊天页共用同一份白名单/限额/文案），
   * 这里只落副作用——图片去压缩、附件去上传、越界就提示。
   * <p>先按能力位拦一道：能力没开时**不收**（而不是收下再让服务端拒），
   * 用户当场就知道这条链接不支持，不用等发送。
   */
  function addFiles(files) {
    let imgAccepted = 0
    let fileMaxWarned = false
    for (const f of files) {
      if (isImageFile(f) && !cap.value.guestImages) { message.warning('该分享未开放图片输入'); continue }
      if (!isImageFile(f) && !cap.value.guestFiles) { message.warning('该分享未开放附件上传'); continue }
      // 本批已接受的张数自己累加：compressImage 是异步的，列表长度在循环里不会变
      const verdict = classifyIntake(f, pendingImages.value.length + imgAccepted, pendingFiles.value.length, limits.value)
      if (verdict.kind === 'reject') {
        if (verdict.reason !== REJECT.FILE_MAX || !fileMaxWarned) {
          message.warning(rejectText(verdict))
          if (verdict.reason === REJECT.FILE_MAX) fileMaxWarned = true
        }
        continue
      }
      if (verdict.kind === 'image') {
        imgAccepted++
        compressImage(f)
          .then(dataUrl => pendingImages.value.push({ chipKey: 'p' + (++chipSeq), dataUrl }))
          .catch(() => message.error(`图片处理失败：${verdict.label}`))
        continue
      }
      uploadOne(f)
    }
  }
  /** 上传单个附件换 fileId（上传中就挂进卡片，用户能看到进度与失败态，而不是点发送后才知道没传上去） */
  async function uploadOne(f) {
    const item = reactive({ chipKey: 'f' + (++chipSeq), name: f.name, size: f.size, mime: f.type || '',
                            fileId: '', uploading: true, error: '' })
    pendingFiles.value.push(item)
    try {
      const r = await uploadShareAttachment(token.value, visitorId(), f)
      const d = (r && r.data) || {}
      if (!d.fileId) throw new Error('上传未返回文件标识')
      item.fileId = d.fileId
      item.name = d.name || item.name
      item.mime = d.mime || item.mime
      if (d.size) item.size = d.size
      item.uploading = false
    } catch (e) {
      item.uploading = false
      item.error = (e && e.message) || '上传失败'
      message.error(`附件上传失败：${f.name} — ${item.error}`)
    }
  }
  function clearPending() {
    pendingImages.value = []
    pendingFiles.value = []
  }

  const chips = useShareChips({ pendingImages, pendingFiles, inputRef })
  const { chipOf, syncChips, onKeys, onChipClick } = chips
  watch([pendingImages, pendingFiles], syncChips, { deep: true })

  /** 回车发送 / Shift+回车换行由 Composer 自己插换行，这里只管「回车=发送」这一件事 */
  function onInputKeydown(e) {
    if (e.isComposing || e.keyCode === 229) return   // 输入法组合中（中文候选未上屏）一律放行
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault()
      send()
    }
  }

  /** 发送载荷：图片走 data URL 内联、附件只带 fileId（与登录态同一形状，服务端共用一套校验）。
   *  上传失败或还没传完的一律不带——带上去会被后端整轮拒掉，用户看到的就成了"点了没反应"。
   *  <p>附件顺带带上 name/size 只为本轮气泡显示"我发了哪个文件"：服务端会用自己落盘的元信息
   *  覆盖这两项，客户端传什么它都不信（见 ShareController.parseGuestAttachments）。 */
  function currentPayload() {
    return {
      images: pendingImages.value.map(p => p.dataUrl),
      attachments: pendingFiles.value
        .filter(f => f.fileId && !f.error && !f.uploading)
        .map(f => ({ fileId: f.fileId, name: f.name, mime: f.mime, size: f.size }))
    }
  }

  return {
    pendingImages, pendingFiles, canAttach, acceptAttr, hasUploading,
    openPicker, onPickedFiles, onDropFiles, onComposerPaste,
    clearPending, chipOf, syncChips, onKeys, onChipClick, onInputKeydown, currentPayload
  }
}
