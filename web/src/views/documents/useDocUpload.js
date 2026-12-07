// @ts-check
// 文档页「上传与网页导入」域（从 DocumentsPage.vue 抽出）：上传限制、逐文件进度队列、
// 文档级视觉模型覆盖摘要、拖拽/粘贴直传、URL 抓取入库。
//
// 抽出理由：这一族只服务「往当前库写文档」一条链路，与列表筛选、知识块、回收站无关；
// 摊在 1700 行 SFC 里时，改一条视觉模型摘要口径要在模板与十几个 computed 之间翻找。
//
// 分成三个状态工厂：上传限制与逐文件队列、上传弹窗（含视觉模型摘要）、网页导入。
// 外层只做装配。

import { ref, computed } from 'vue'

/** 上传限制（启动时从 /config/public 动态获取） */
function createUploadCfg({ api }) {
  const MAX_SIZE = 200 * 1024 * 1024
  const uploadCfg = ref({ maxFileSize: MAX_SIZE, maxFileSizeLabel: '200MB', allowedExts: ['csv', 'docx', 'markdown', 'md', 'pdf', 'ppt', 'pptx', 'txt', 'xlsx'] })
  const loadUploadCfg = async () => {
    try {
      const r = await api.getRuntimeConfig()
      if (r.success && r.data?.upload) {
        const u = r.data.upload
        if (Number(u.maxFileSize) > 0) uploadCfg.value.maxFileSize = Number(u.maxFileSize)
        if (u.maxFileSizeLabel) uploadCfg.value.maxFileSizeLabel = u.maxFileSizeLabel
        if (Array.isArray(u.allowedExts) && u.allowedExts.length) uploadCfg.value.allowedExts = u.allowedExts
      }
    } catch (e) { /* 保持默认 */ }
  }
  return { uploadCfg, loadUploadCfg }
}

/**
 * 同名文档疑似新版本的覆盖确认：返回是否覆盖（旧版本保留快照）。
 * 抽成独立函数：submitFiles 里的 for → try → if → new Promise 已到 max-depth 上限。
 */
function confirmOverwrite({ Modal }, f) {
  return new Promise((resolve) => {
    Modal.confirm({
      title: '疑似新版本',
      content: `${f.name} 与库中同名文档内容不同，确认覆盖并重新解析吗？旧版本会保留快照。`,
      okText: '确认覆盖', cancelText: '取消',
      onOk: () => resolve(true), onCancel: () => resolve(false)
    })
  })
}

/** 逐文件上传：进度队列 + 冲突覆盖 + 结果提示 */
function createUploadQueue({ api, message, Modal, route, uploadCfg, fetchList }) {
  const uploading = ref(false)
  const uploadPercent = ref(0)
  const uploadQueue = ref(/** @type {any[]} */ ([]))
  /** 队列收起态：收起只折叠卡片，右下角保留悬浮入口；新一轮上传自动展开 */
  const queueCollapsed = ref(false)

  /** 单个文件上传（含疑似新版本的覆盖确认），返回 {success,msg} */
  async function uploadOne(f, desc, visionRef, onProgress) {
    const r = await api.uploadDocumentsBatch([f], onProgress, desc, route.params.kbId, visionRef)
    let one = (r.data && r.data[0]) || { success: r.success !== false, msg: r.msg }
    if (one.conflict === 'newVersion') {
      const ok = await confirmOverwrite({ Modal }, f)
      if (ok) {
        const r2 = await api.uploadDocumentsBatch([f], undefined, desc, route.params.kbId, visionRef, true)
        one = (r2.data && r2.data[0]) || { success: r2.success !== false, msg: r2.msg }
      } else {
        one = { success: false, msg: '已取消覆盖' }
      }
    }
    return one
  }

  /** 上传提交共用：文件校验 + 批量提交 + 结果提示，返回是否全部提交成功。desc 为 undefined 表示无描述（拖拽/粘贴直传）；visionRef 为 undefined 表示跟随知识库（直传无弹窗，无覆盖入口） */
  async function submitFiles(files, desc, visionRef) {
    const bad = files.find((f) => {
      const ext = (f.name.split('.').pop() || '').toLowerCase()
      return !uploadCfg.value.allowedExts.includes(ext) || f.size > uploadCfg.value.maxFileSize
    })
    if (bad) {
      message.error(`${bad.name} 不支持或超过 ${uploadCfg.value.maxFileSizeLabel}（支持 ${uploadCfg.value.allowedExts.join('/')}）`)
      return false
    }
    uploading.value = true
    uploadPercent.value = 0
    uploadQueue.value = files.map((f) => ({ name: f.name, size: f.size, status: 'uploading', progress: 0 }))
    queueCollapsed.value = false   // 新一轮上传自动展开，否则用户只看到进度百分比却找不到明细
    const rows = []
    try {
      // 逐文件上传：现有批量接口一次只回一个总进度，拆成单文件请求才能给出真实的逐文件进度
      for (let i = 0; i < files.length; i++) {
        const f = files[i]
        try {
          const onProgress = (pct) => {
            uploadQueue.value[i].progress = pct
            const sum = uploadQueue.value.reduce((n, x) => n + (x.progress || 0), 0)
            uploadPercent.value = Math.round(sum / files.length)
          }
          const one = await uploadOne(f, desc, visionRef, onProgress)
          rows.push(one)
          uploadQueue.value[i].status = one.success === false ? 'error' : 'done'
          uploadQueue.value[i].progress = 100
        } catch (e) {
          rows.push({ success: false, msg: e.message || '上传失败' })
          uploadQueue.value[i].status = 'error'
        }
      }
      const failed = rows.filter((x) => !x.success)
      uploadPercent.value = 100
      if (failed.length) message.warning(`${files.length - failed.length} 个提交成功，${failed.length} 个失败: ${failed[0].msg || ''}`)
      else message.success(`已提交 ${files.length} 个文档解析`)
      fetchList()
      setTimeout(() => { if (!uploading.value) { uploadQueue.value = []; queueCollapsed.value = false } }, 3200)
      return failed.length === 0
    } catch (e) {
      uploadQueue.value = uploadQueue.value.map((f) => ({ ...f, status: 'error' }))
      queueCollapsed.value = false
      message.error(e.message || '上传失败')
      return false
    } finally { uploading.value = false }
  }

  const beforeUpload = (fileList) => {
    submitFiles(Array.isArray(fileList) ? fileList : [fileList], undefined)
    return false   // 拦下 ant Upload 的自动上传，提交由 submitFiles 接管
  }

  return { uploading, uploadPercent, uploadQueue, queueCollapsed, beforeUpload, submitFiles }
}

/** 文档级视觉模型覆盖的摘要口径（跟随知识库双槽位 / 本文档覆盖 / 未配置） */
function createVisionSummary({ api, currentKb, uploadVisionRef }) {
  /** 当前库 parse_params 的双槽位引用（visionRef=图片描述模型、ocrRef=扫描件 OCR 模型；
   *  parseParams 为 JSON 字符串，未配/解析失败返回空） */
  const currentKbParseRefs = computed(() => {
    const kb = currentKb.value
    if (!kb || !kb.parseParams) return { visionRef: '', ocrRef: '' }
    try {
      const p = JSON.parse(kb.parseParams) || {}
      return { visionRef: p.visionRef || '', ocrRef: p.ocrRef || '' }
    } catch { return { visionRef: '', ocrRef: '' } }
  })
  const currentKbVisionRef = computed(() => currentKbParseRefs.value.visionRef)
  /** 可用模型 ref → displayName（摘要文案解析用；打开弹窗时懒加载，拉不到只影响展示不影响上传） */
  const visionModelNames = ref(/** @type {any} */ ({}))
  const loadVisionModelNames = async () => {
    if (Object.keys(visionModelNames.value).length) return
    const map = {}
    try {
      const groups = await api.listAvailableModels()
      for (const g of groups || []) for (const m of (g.models || [])) if (m.ref) map[m.ref] = m.displayName || ''
    } catch (e) { /* 静默：摘要里退化为不显示/截取模型 id */ }
    visionModelNames.value = map
  }
  /** 引用 → 展示名（清单里没有时退化为 ref 的模型 id 部分，与 ModelSelect 的兜底一致） */
  const visionRefName = r => visionModelNames.value[r] || (r.includes('/') ? r.slice(r.indexOf('/') + 1) : r)
  /** 跟随知识库时实际生效的两个槽位（OCR 未单独指定=回落图片描述，与后端解析期双槽位同口径） */
  const kbInheritSlots = computed(() => {
    const desc = currentKbVisionRef.value ? visionRefName(currentKbVisionRef.value) : ''
    const ocr = currentKbParseRefs.value.ocrRef ? visionRefName(currentKbParseRefs.value.ocrRef) : ''
    return { desc, ocr }
  })
  /** 跟随态一行式文案：两槽位同名只报一个名字，确实分开了才点名两条，免得用户以为只有一个模型 */
  const kbInheritModels = computed(() => {
    const { desc, ocr } = kbInheritSlots.value
    if (!ocr || ocr === desc) return desc
    return `图片描述 ${desc || '不处理'}、OCR ${ocr}`
  })
  /** 折叠摘要：本文档覆盖 > 跟随库（带模型名）> 未配置 */
  const visionSummary = computed(() => {
    const chosen = (uploadVisionRef.value || '').trim()
    if (chosen && chosen !== currentKbVisionRef.value) return '本文档指定：' + visionRefName(chosen)
    const models = kbInheritModels.value
    return models ? `跟随知识库配置（${models}）` : '未配置'
  })
  /** 空值选项文案：库已配=跟随并点名模型；未配=不处理图片（与后端「空=跳过图片描述」语义一致） */
  const visionInheritLabel = computed(() => {
    const models = kbInheritModels.value
    return models ? `跟随知识库配置（${models}）` : '不处理图片'
  })
  /** 展开后的提示行：跟随态点名两个槽位各用哪个模型（选框宽度不够会被省略号截断，这里是完整口径） */
  const visionHint = computed(() => {
    const chosen = (uploadVisionRef.value || '').trim()
    if (chosen && chosen !== currentKbVisionRef.value) return '本文档所有图片理解（插图描述、扫描页文字识别）都用该模型'
    const { desc, ocr } = kbInheritSlots.value
    if (!desc && !ocr) return '知识库暂未配置图片理解模型；如需让扫描件、图片内容可被检索，可在此指定模型'
    let slots
    if (!ocr || ocr === desc) slots = `插图描述与扫描页文字识别都用 ${desc}`
    else if (!desc) slots = `扫描页文字识别用 ${ocr}，插图描述不处理`
    else slots = `插图描述用 ${desc}、扫描页文字识别用 ${ocr}`
    return `当前跟随知识库：${slots}。通常无需修改，改选则本文档两类图片理解都改用它`
  })
  return {
    currentKbVisionRef, loadVisionModelNames,
    visionSummary, visionInheritLabel, visionHint
  }
}

/** 上传弹窗 + 拖拽/粘贴直传 */
function createUploadModal({ message, uploadCfg, uploadQueue, canManageCurrentKb, vision, uploadVisionRef }) {
  const { beforeUpload, submitFiles } = uploadQueue
  const { currentKbVisionRef, loadVisionModelNames, visionSummary, visionInheritLabel, visionHint } = vision
  const uploadVisible = ref(false)
  const uploadDesc = ref('')
  /** 选择器是否展开（高级项默认收起，主流程只剩"拖文件 → 开始上传"） */
  const visionEditing = ref(false)
  const pendingFiles = ref(/** @type {any[]} */ ([]))

  /** 打开上传弹窗：视觉模型恢复折叠且不预选（提交非空才落文档级覆盖），摘要所需模型名懒加载 */
  function openUpload() {
    uploadVisionRef.value = ''
    visionEditing.value = false
    loadVisionModelNames()
    uploadVisible.value = true
  }
  /** 弹窗内选择/拖入文件：只收集不提交（确定时统一提交），校验不过直接拦下 */
  function collectPendingFile(file) {
    const ext = (file.name.split('.').pop() || '').toLowerCase()
    if (!uploadCfg.value.allowedExts.includes(ext) || file.size > uploadCfg.value.maxFileSize) {
      message.error(`${file.name} 不支持或超过 ${uploadCfg.value.maxFileSizeLabel}（支持 ${uploadCfg.value.allowedExts.join('/')}）`)
      return false
    }
    if (!pendingFiles.value.some((f) => f.name === file.name && f.size === file.size)) pendingFiles.value.push(file)
    return false
  }
  async function submitUpload() {
    if (!pendingFiles.value.length) { message.warning('请先选择要上传的文件'); return }
    const chosen = uploadVisionRef.value?.trim() || ''
    // 与库级配置相同=跟随知识库（不落文档级快照，库后续调整仍对本文档生效）；不同才是文档级覆盖
    const visionRef = chosen && chosen !== currentKbVisionRef.value ? chosen : undefined
    const ok = await submitFiles([...pendingFiles.value], uploadDesc.value?.trim() || undefined, visionRef)
    if (!ok) return   // 失败保留弹窗内容便于重试
    pendingFiles.value = []
    uploadDesc.value = ''
    uploadVisionRef.value = ''
    uploadVisible.value = false
  }
  const onDrop = e => {
    const files = Array.from(e.dataTransfer?.files || [])
    if (!files.length) return
    const ok = files.filter((f) => uploadCfg.value.allowedExts.includes((f.name.split('.').pop() || '').toLowerCase()))
    const skipped = files.length - ok.length
    if (skipped > 0) message.warning(`跳过 ${skipped} 个不支持的文件`)
    if (ok.length) beforeUpload(ok)
  }
  const onPaste = e => {
    if (!canManageCurrentKb.value) return   // 无当前库管理权时不响应粘贴上传
    const files = Array.from(e.clipboardData?.files || [])
      .filter((f) => uploadCfg.value.allowedExts.includes((f.name.split('.').pop() || '').toLowerCase()))
    if (files.length) beforeUpload(files)
  }

  return {
    uploadVisible, uploadDesc, uploadVisionRef, visionEditing, pendingFiles,
    visionSummary, visionInheritLabel, visionHint,
    openUpload, collectPendingFile, submitUpload, onDrop, onPaste
  }
}

/** 网页导入（URL 抓取入库，与上传共用解析链路） */
function createUrlImport({ api, message, Modal, h, route, fetchList }) {
  const urlVisible = ref(false)
  const urlText = ref('')
  const urlDesc = ref('')
  const importing = ref(false)
  async function submitImportUrl() {
    const urls = [...new Set(urlText.value.split(/\s+/).map((s) => s.trim()).filter(Boolean))]
    if (!urls.length) { message.warning('请输入至少一个 URL'); return }
    if (urls.length > 20) { message.warning('一次最多导入 20 个 URL'); return }
    importing.value = true
    const ok = []
    const fail = []
    try {
      for (const u of urls) {
        try {
          const r = await api.importDocumentFromUrl(u, urlDesc.value?.trim() || undefined, route.params.kbId)
          if (r && r.success !== false) ok.push(u)
          else fail.push(u + '：' + (r?.msg || '失败'))
        } catch (e) { fail.push(u + '：' + (e.message || '失败')) }
      }
      if (fail.length) {
        Modal.warning({ title: `导入完成：${ok.length} 成功 / ${fail.length} 失败`,
          content: h('div', { style: 'white-space:pre-wrap;max-height:300px;overflow:auto' }, fail.join('\n')) })
      } else {
        message.success(`已提交 ${ok.length} 个网页解析`)
      }
      if (ok.length) { urlText.value = ''; urlDesc.value = ''; urlVisible.value = false; fetchList() }
    } finally { importing.value = false }
  }
  return { urlVisible, urlText, urlDesc, importing, submitImportUrl }
}

/**
 * @param {object} deps
 * @param {any} deps.api 文档接口集合
 * @param {any} deps.message antd message
 * @param {any} deps.Modal antd Modal
 * @param {any} deps.h vue h
 * @param {any} deps.route vue-router 当前路由
 * @param {any} deps.currentKb 当前知识库行 computed
 * @param {any} deps.canManageCurrentKb 当前库管理权 computed
 * @param {() => void} deps.fetchList 重拉列表
 */
export function useDocUpload({ api, message, Modal, h, route, currentKb, canManageCurrentKb, fetchList }) {
  const { uploadCfg, loadUploadCfg } = createUploadCfg({ api })
  const queue = createUploadQueue({ api, message, Modal, route, uploadCfg, fetchList })
  const visionRef = ref('')
  const vision = createVisionSummary({ api, currentKb, uploadVisionRef: visionRef })
  const modal = createUploadModal({ message, uploadCfg, uploadQueue: queue, canManageCurrentKb, vision, uploadVisionRef: visionRef })
  // 弹窗内的上传模型选框与摘要口径共用同一个 ref（visionRef 传进 createVisionSummary）
  const url = createUrlImport({ api, message, Modal, h, route, fetchList })
  return {
    uploadCfg, loadUploadCfg,
    uploading: queue.uploading, uploadPercent: queue.uploadPercent, uploadQueue: queue.uploadQueue,
    queueCollapsed: queue.queueCollapsed, beforeUpload: queue.beforeUpload, submitFiles: queue.submitFiles,
    ...modal, ...url
  }
}
