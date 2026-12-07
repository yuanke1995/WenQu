// @ts-check
// 文档页「附属管理」域（从 DocumentsPage.vue 抽出）：回收站、文档标签、网页源自动刷新、版本历史。
//
// 抽出理由：四件小事共用一个套路（弹窗 + 一条草稿态 + 一两个接口），彼此不共享数据，
// 但与「文档列表」耦合；摊在 1700 行 SFC 里时，改一处回收站提示要在模板与十几个函数之间翻找。
//
// 依赖注入：api / message / currentKbId / list / fetchList。

import { ref, computed } from 'vue'

/** 版本历史抽屉：列表 + 回滚 */
function createVersions({ api, message, fetchList }) {
  // ── 版本历史 ──
  const verVisible = ref(false)
  const verLoading = ref(false)
  const verList = ref(/** @type {any[]} */ ([]))
  const verDocName = ref('')
  const verDocId = ref('')
  const openVersions = async record => {
    verDocName.value = record.fileName
    verDocId.value = record.id
    verVisible.value = true
    verLoading.value = true
    verList.value = []
    try {
      const r = await api.listDocumentVersions(record.id)
      verList.value = r.success && Array.isArray(r.data) ? r.data : []
    } catch (e) { message.error(e.message || '加载版本失败') }
    finally { verLoading.value = false }
  }
  const doRollback = async version => {
    try {
      const r = await api.rollbackDocument(verDocId.value, version)
      if (r.success) { message.success(`已回滚到 v${version}`); verVisible.value = false; fetchList() }
      else message.error(r.msg || '回滚失败')
    } catch (e) { message.error(e.message || '回滚失败') }
  }

  return { verVisible, verLoading, verList, verDocName, openVersions, doRollback }
}

/**
 * @param {object} deps
 * @param {any} deps.api 文档接口集合
 * @param {any} deps.message antd message
 * @param {any} deps.currentKbId 当前库 id computed
 * @param {any} deps.list 文档列表 ref（标签回写用）
 * @param {any} deps.docTags 标签拆分
 * @param {() => void} deps.fetchList 重拉列表
 */
export function useDocAdmin({ api, message, currentKbId, list, docTags, fetchList }) {
  // ── 回收站：软删文档的恢复 / 彻底删除 / 清空 ──
  const recycleVisible = ref(false)
  const recycleRows = ref(/** @type {any[]} */ ([]))
  const recycleLoading = ref(false)
  const recycleBusy = ref(false)
  const recycleSelected = ref(/** @type {any[]} */ ([]))
  // 文件名不设宽=吃掉剩余宽度并省略号收尾；其余三列定宽，勾选列 44px（见 row-selection.columnWidth）
  // fileName 必须有 dataIndex：#bodyCell 没有对应分支时按它回退渲染（只有 key 会得到空单元格）
  const recycleCols = [
    { title: '文件名', dataIndex: 'fileName', key: 'fileName', ellipsis: true },
    { title: '大小', dataIndex: 'fileSize', key: 'size', width: 96 },
    { title: '删除时间', dataIndex: 'deletedAt', key: 'deletedAt', width: 140 },
    { title: '操作', key: 'act', width: 132 }
  ]
  const recycleCount = computed(() => recycleRows.value.length)
  async function loadRecycle () {
    recycleLoading.value = true
    try {
      const r = await api.listRecycleDocuments(currentKbId.value)
      if (r.success) { recycleRows.value = r.data || []; recycleSelected.value = [] }
    } catch (e) { /* 静默：徽标与列表保持现状 */ }
    finally { recycleLoading.value = false }
  }
  function openRecycle () { recycleVisible.value = true; loadRecycle() }
  async function doRestore (record) {
    recycleBusy.value = true
    try {
      const r = await api.restoreDocument(record.id)
      if (r.success) { message.success(`「${record.fileName}」已恢复`); await loadRecycle(); fetchList() }
      else message.error(r.msg || '恢复失败')
    } catch (e) { message.error(e.message || '恢复失败') }
    finally { recycleBusy.value = false }
  }
  async function doPurge (record) {
    recycleBusy.value = true
    try {
      const r = await api.purgeDocument(record.id)
      if (r.success) { message.success(`「${record.fileName}」已彻底删除`); await loadRecycle() }
      else message.error(r.msg || '彻底删除失败')
    } catch (e) { message.error(e.message || '彻底删除失败') }
    finally { recycleBusy.value = false }
  }
  async function doPurgeRecycle () {
    recycleBusy.value = true
    try {
      const r = await api.purgeRecycleBin(currentKbId.value)
      if (r.success) { message.success(r.msg || '回收站已清空'); await loadRecycle() }
      else message.error(r.msg || '清空失败')
    } catch (e) { message.error(e.message || '清空失败') }
    finally { recycleBusy.value = false }
  }
  /** 后端逐项回报 {id,success,msg}：部分失败要报出来，否则用户以为选中项全做完了 */
  function reportRecycleBatch (r, ids, verb) {
    const failed = (r.data || []).filter((x) => !x.success)
    if (!failed.length) message.success(`已${verb} ${ids.length} 个文档`)
    else message.warning(`已${verb} ${ids.length - failed.length} 个，${failed.length} 个失败：${failed[0].msg || ''}`)
  }
  async function doBatchRestore () {
    const ids = [...recycleSelected.value]
    if (!ids.length) return
    recycleSelected.value = []
    recycleBusy.value = true
    try {
      const r = await api.batchRestoreRecycled(ids)
      if (r.success) { reportRecycleBatch(r, ids, '恢复'); await loadRecycle(); fetchList() }
      else message.error(r.msg || '批量恢复失败')
    } catch (e) { message.error(e.message || '批量恢复失败') }
    finally { recycleBusy.value = false }
  }
  async function doBatchPurge () {
    const ids = [...recycleSelected.value]
    if (!ids.length) return
    recycleSelected.value = []
    recycleBusy.value = true
    try {
      const r = await api.batchPurgeRecycled(ids)
      if (r.success) { reportRecycleBatch(r, ids, '彻底删除'); await loadRecycle() }
      else message.error(r.msg || '批量彻底删除失败')
    } catch (e) { message.error(e.message || '批量彻底删除失败') }
    finally { recycleBusy.value = false }
  }

  // ── 文档标签：从行内 ⋯ 打开（即改即存，检索侧直接生效，无需重建索引） ──
  const tagDraft = ref(/** @type {any[]} */ ([]))
  const tagVisible = ref(false)
  const tagDoc = ref(/** @type {any} */ (null))
  const tagDocName = computed(() => tagDoc.value?.fileName || '')
  function openTagEdit (d) {
    // 用列表里的实时行对象：轮询刷新会整体换 list，旧引用改了也渲染不出来
    const row = list.value.find((x) => String(x.id) === String(d.id)) || d
    tagDoc.value = row
    tagDraft.value = docTags(row)
    tagVisible.value = true
  }
  /** 保存标签：成功后就地回写行数据（免整表重拉；标签筛选选项随之自动更新） */
  async function saveTags () {
    const d = tagDoc.value
    if (!d) return
    const csv = tagDraft.value.map((t) => String(t).trim()).filter(Boolean).join(',')
    try {
      const r = await api.setDocumentTags(d.id, csv)
      if (!r.success) { message.error(r.msg || '保存失败'); return }
      // 按 id 回写当前列表的全部同 id 行：即便期间轮询换过对象，列表也立刻显示新标签
      list.value.forEach((row) => { if (String(row.id) === String(d.id)) row.tags = csv })
      tagVisible.value = false
      message.success('已更新标签')
    } catch (e) { message.error(e.message || '保存失败') }
  }

  // ── 网页源自动刷新：草稿式编辑，点取消不会把行数据改脏 ──
  const refreshVisible = ref(false)
  const refreshDoc = ref(/** @type {any} */ (null))
  const refreshDraft = ref({ enabled: false, cron: '', nextAt: '' })
  const refreshDocName = computed(() => refreshDoc.value?.fileName || '')
  function openRefreshEdit (d) {
    refreshDoc.value = d
    refreshDraft.value = { enabled: d.autoRefresh === 1, cron: d.refreshCron || '', nextAt: d.nextRefreshAt || '' }
    refreshVisible.value = true
  }
  async function saveRefresh () {
    const d = refreshDoc.value
    if (!d) return
    const draft = refreshDraft.value
    if (draft.enabled && !String(draft.cron || '').trim()) {
      message.warning('开启自动刷新需填写 cron（5 段，如 0 3 * * *）'); return
    }
    try {
      const r = await api.refreshConfigDocument(d.id, draft.enabled ? 1 : 0, draft.enabled ? String(draft.cron).trim() : '')
      if (r.success) { message.success('已更新自动刷新配置'); refreshVisible.value = false; fetchList() }
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
  }

  const versions = createVersions({ api, message, fetchList })

  return {
    recycleVisible, recycleRows, recycleLoading, recycleBusy, recycleSelected, recycleCols, recycleCount,
    loadRecycle, openRecycle, doRestore, doPurge, doPurgeRecycle, doBatchRestore, doBatchPurge,
    tagDraft, tagVisible, tagDoc, tagDocName, openTagEdit, saveTags,
    refreshVisible, refreshDoc, refreshDraft, refreshDocName, openRefreshEdit, saveRefresh,
    ...versions
  }
}
