// @ts-check
// 工作区页「目录内容与文件预览」域（从 ProjectPage.vue 抽出）：列目录、搜索、面包屑、
// 选中文件后读原文、内嵌预览、编辑保存、下载。
//
// 抽出理由：约 280 行，是这一页最重的一块；与执行器绑定、事项、记忆无关。
// 内部再拆两个小工厂：createFileList（列目录）、createPreview（选中/预览/编辑/下载）。

import { computed, nextTick, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  listProjectFiles, projectFileContent, saveProjectFileContent, downloadProjectFile
} from '../../api'
import { resolveImg, renderMd } from '../../utils/markdown'
import { previewKindOf, PV } from '../../utils/artifactView'
import { crumbsOf, codeLangOf, highlightText } from './projectFormat'

/**
 * 列目录：当前目录、关键字过滤、面包屑、序号防串。
 * @param {object} deps
 * @param {any} deps.id 工作区 id computed
 * @param {any} deps.form 工作区表单 ref（要判断有没有根目录）
 * @param {() => boolean} deps.isEditing 正在编辑时禁止切目录
 * @param {() => void} deps.clearPreview 切目录要清掉预览
 */
function createFileList({ id, form, isEditing, clearPreview }) {
  const fileDir = ref('')
  const fileEntries = ref([])
  const fileTotal = ref(0)
  const fileTruncated = ref(false)
  const fileError = ref('')
  const fileKw = ref('')
  const fileLoading = ref(false)
  let filesSeq = 0

  const crumbs = computed(() => crumbsOf(fileDir.value))
  const visibleFiles = computed(() => {
    const q = fileKw.value.trim().toLowerCase()
    if (!q) return fileEntries.value
    return fileEntries.value.filter(e => String(e.name || '').toLowerCase().includes(q))
  })

  async function loadFiles() {
    const seq = ++filesSeq
    if (!form.value.roots.length || !fileDir.value) {
      fileEntries.value = []
      fileTotal.value = 0
      fileTruncated.value = false
      fileError.value = ''
      return
    }
    fileLoading.value = true
    try {
      const r = await listProjectFiles(id.value, fileDir.value)
      if (seq !== filesSeq) return
      const d = (r && r.data) || {}
      fileEntries.value = Array.isArray(d.entries) ? d.entries : []
      fileTotal.value = d.total || 0
      fileTruncated.value = !!d.truncated
      fileError.value = ''
    } catch (e) {
      if (seq !== filesSeq) return
      fileEntries.value = []
      fileTotal.value = 0
      fileTruncated.value = false
      fileError.value = e.message || '目录读取失败'
    } finally {
      if (seq === filesSeq) fileLoading.value = false
    }
  }

  function selectRoot(root) {
    if (fileDir.value === root.alias) return
    if (isEditing()) { message.warning('正在编辑，先保存或取消'); return }
    fileDir.value = root.alias
    fileKw.value = ''
    clearPreview()
    loadFiles()
  }

  function openDir(path) {
    if (path === fileDir.value) return
    if (isEditing()) { message.warning('正在编辑，先保存或取消'); return }
    fileDir.value = path
    fileKw.value = ''
    clearPreview()
    loadFiles()
  }

  return {
    fileDir, fileEntries, fileTotal, fileTruncated, fileError, fileKw, fileLoading,
    crumbs, visibleFiles, loadFiles, selectRoot, openDir
  }
}

/** 预览：选中 → 读原文 → 内嵌渲染 / 编辑保存 / 下载 */
function createPreview({ id, fileDir, loadFiles, fileEntries }) {
  const previewEntry = ref(/** @type {any} */ (null))
  const previewText = ref('')
  const previewTruncated = ref(false)
  const previewLoading = ref(false)
  const previewError = ref('')
  const previewEditing = ref(false)
  const previewSaving = ref(false)
  const previewDraft = ref('')
  const previewEditEl = ref(/** @type {any} */ (null))
  const previewEditHlEl = ref(/** @type {any} */ (null))
  let previewSeq = 0

  const previewKind = computed(() => previewKindOf(previewEntry.value))
  const previewUrl = computed(() => (previewEntry.value && previewEntry.value.viewUrl)
    ? resolveImg(previewEntry.value.viewUrl) : '')
  const previewHtml = computed(() => (previewKind.value === PV.MD ? renderMd(previewText.value) : ''))
  const previewEditable = computed(() =>
    (previewKind.value === PV.MD || previewKind.value === PV.TEXT || previewKind.value === PV.TABLE)
    && !previewTruncated.value)
  const previewDirty = computed(() => previewEditing.value && previewDraft.value !== previewText.value)
  const previewCodeHtml = computed(() => highlightText(previewText.value, codeLangOf(previewEntry.value)))
  // 编辑态同样要有格式：高亮层垫在透明 textarea 下面，随输入与滚动同步
  const previewDraftHtml = computed(() => {
    const lang = previewKind.value === PV.MD ? 'markdown' : codeLangOf(previewEntry.value)
    return highlightText(previewDraft.value, lang)
  })

  const syncEditScroll = e => {
    const hl = previewEditHlEl.value
    if (!hl) return
    hl.scrollTop = e.target.scrollTop
    hl.scrollLeft = e.target.scrollLeft
  }

  function clearPreview() {
    previewSeq++
    previewEntry.value = null
    previewText.value = ''
    previewTruncated.value = false
    previewLoading.value = false
    previewError.value = ''
    previewEditing.value = false
    previewDraft.value = ''
    previewSaving.value = false
  }

  async function selectFile(e) {
    if (!e) return
    const seq = ++previewSeq
    previewEntry.value = e
    previewText.value = ''
    previewTruncated.value = false
    previewError.value = ''
    previewLoading.value = false
    previewEditing.value = false
    previewDraft.value = ''
    previewSaving.value = false
    const kind = previewKindOf(e)
    // 页面/图片/PDF 直接把签名地址交给 iframe/img，不必再取原文
    if (kind !== PV.MD && kind !== PV.TEXT && kind !== PV.TABLE) return
    previewLoading.value = true
    try {
      const r = await projectFileContent(id.value, e.path)
      if (seq !== previewSeq) return
      const d = (r && r.data) || {}
      previewText.value = String(d.content || '')
      previewTruncated.value = !!d.truncated
    } catch (err) {
      if (seq !== previewSeq) return
      previewError.value = err.message || '读取失败'
    } finally {
      if (seq === previewSeq) previewLoading.value = false
    }
  }

  async function startEdit() {
    if (!previewEditable.value || previewLoading.value) return
    previewDraft.value = previewText.value
    previewEditing.value = true
    await nextTick()
    if (previewEditEl.value) previewEditEl.value.focus()
    if (previewEditHlEl.value) { previewEditHlEl.value.scrollTop = 0; previewEditHlEl.value.scrollLeft = 0 }
  }

  function cancelEdit() {
    if (!previewDirty.value) { previewEditing.value = false; return }
    Modal.confirm({
      title: '放弃未保存的修改？',
      content: '这次编辑的内容不会保留。',
      okText: '放弃',
      cancelText: '继续编辑',
      onOk: () => { previewEditing.value = false }
    })
  }

  async function saveEdit() {
    const e = previewEntry.value
    if (!e || previewSaving.value) return
    if (!previewDirty.value) { previewEditing.value = false; return }
    previewSaving.value = true
    try {
      await saveProjectFileContent(id.value, e.path, previewDraft.value)
      previewText.value = previewDraft.value
      previewEditing.value = false
      message.success('已保存')
      const path = e.path
      await loadFiles()
      const fresh = fileEntries.value.find(x => x.path === path)
      if (fresh && previewEntry.value && previewEntry.value.path === path) previewEntry.value = fresh
    } catch (err) {
      message.error('保存失败：' + (err.message || '请重试'))
    } finally {
      previewSaving.value = false
    }
  }

  async function downloadPreview() {
    const e = previewEntry.value
    if (!e) return
    try {
      await downloadProjectFile(id.value, e.path, e.name, fileDir.value)
    } catch (err) {
      message.error('下载失败：' + (err.message || '请重试'))
    }
  }

  /** 点击文件：目录就进；摆得下两栏就内嵌预览；否则新标签或下载 */
  async function onFileClick(e, { inlinePreview, openDir }) {
    if (e.kind === 'dir') { openDir(e.path); return }
    if (inlinePreview.value) {
      if (previewEditing.value) { message.warning('正在编辑，先保存或取消'); return }
      selectFile(e)
      return
    }
    if (e.viewUrl) {
      const url = resolveImg(e.viewUrl)
      if (url) window.open(url, '_blank', 'noopener')
      return
    }
    try {
      await downloadProjectFile(id.value, e.path, e.name, fileDir.value)
    } catch (err) {
      message.error('下载失败：' + (err.message || '请重试'))
    }
  }

  return {
    previewEntry, previewText, previewTruncated, previewLoading, previewError,
    previewEditing, previewSaving, previewDraft, previewEditEl, previewEditHlEl,
    previewKind, previewUrl, previewHtml, previewEditable, previewDirty,
    previewCodeHtml, previewDraftHtml, syncEditScroll, clearPreview,
    selectFile, startEdit, cancelEdit, saveEdit, downloadPreview, onFileClick
  }
}

/**
 * @param {object} deps
 * @param {any} deps.id 工作区 id computed
 * @param {any} deps.form 工作区表单 ref
 */
export function useProjectFiles({ id, form }) {
  // 两个工厂互相依赖（切目录要清预览、点文件要进目录）：先用一个可变转发器占位，
  // 预览建好后再把真正的 clearPreview / isEditing 接上。
  let clearPreviewNow = () => {}
  let isEditingNow = () => false
  const fileList = createFileList({
    id, form,
    isEditing: () => isEditingNow(),
    clearPreview: () => clearPreviewNow()
  })
  const preview = createPreview({
    id, fileDir: fileList.fileDir, loadFiles: fileList.loadFiles, fileEntries: fileList.fileEntries
  })
  clearPreviewNow = preview.clearPreview
  isEditingNow = () => preview.previewEditing.value
  return { ...fileList, ...preview }
}
