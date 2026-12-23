// @ts-check
// 系统设置页「检索索引与知识库健康」域（从 SettingsPage.vue 抽出）：关键词索引状态/重建/清空、
// 向量索引库门诊断、知识库健康聚合。
//
// 抽出理由：约 120 行，只关心「索引与库健康现在什么样、能修什么」；
// 接口均仅管理员，非管理员进入时 403，状态留空显示为不可用即可，不弹错。

import { ref, computed, onUnmounted } from 'vue'
import { message } from 'ant-design-vue'
import {
  listKnowledgeBases, searchIndexStats, searchIndexReindex, searchIndexClear,
  vectorDiagnose, rebuildKbVectors, documentHealth
} from '../../api'
import { openTaskStream } from '../../api/taskEvents.js'

export function useSettingsIndex() {
  const idxStats = ref(/** @type {any} */ ({}))
  const idxLoading = ref(false)
  const idxBusy = ref(false)
  const diagKbId = ref('')
  const diag = ref(/** @type {any} */ (null))
  const diagLoading = ref(false)
  const diagRebuilding = ref(false)
  const idxKbOptions = ref([])
  /** @type {{ ready: Promise<any>, close: () => void } | null} */
  let idxStream = null
  let idxArmed = false
  const stopIdxStream = () => { if (idxStream) { idxStream.close(); idxStream = null }; idxArmed = false }

  const idxDrift = computed(() =>
    !!idxStats.value.available
    && idxStats.value.indexedCount != null && idxStats.value.mysqlCount != null
    && idxStats.value.indexedCount !== idxStats.value.mysqlCount)

  const loadIndexOps = async () => {
    idxLoading.value = true
    try {
      const r = await searchIndexStats()
      idxStats.value = r.data || {}
    } catch (e) { /* 非管理员/接口异常：保持现状，芯片已表达不可用 */ }
    finally { idxLoading.value = false }
  }
  const ensureIdxKbOptions = async () => {
    if (idxKbOptions.value.length) return
    try {
      const r = await listKnowledgeBases()
      idxKbOptions.value = (r.data || []).map(k => ({ value: k.id, label: k.name }))
    } catch (e) { /* 选择器留空 */ }
  }
  const startIdxStream = () => {
    stopIdxStream()
    idxArmed = false
    idxStream = openTaskStream('/search-index/stream', {
      onEvent: ev => {
        if (ev.type === 'ready') {
          loadIndexOps().then(() => { if (idxArmed && !idxStats.value.reindexing) stopIdxStream() })
        } else if (ev.type === 'search_index') {
          const p = ev.payload || {}
          loadIndexOps().then(() => { if (p.building === false) stopIdxStream() })
        }
      }
    })
    return idxStream
  }
  const doIndexReindex = async () => {
    idxBusy.value = true
    try {
      const stream = startIdxStream()
      await stream.ready
      const r = await searchIndexReindex()
      message.success(r.data || '已提交全量重建')
      idxArmed = true
    } catch (e) { stopIdxStream(); message.error(e.message || '重建失败') }
    finally { idxBusy.value = false }
  }
  const doIndexClear = async () => {
    idxBusy.value = true
    try {
      const r = await searchIndexClear()
      message.success(r.data || '索引已清空')
      loadIndexOps()
    } catch (e) { message.error(e.message || '清空失败') }
    finally { idxBusy.value = false }
  }
  const doVectorDiagnose = async () => {
    if (!diagKbId.value) return
    diagLoading.value = true
    diag.value = null
    try {
      const r = await vectorDiagnose(diagKbId.value)
      diag.value = r.data || {}
    } catch (e) { message.error(e.message || '诊断失败') }
    finally { diagLoading.value = false }
  }
  const doRebuildKb = async () => {
    if (!diagKbId.value) return
    diagRebuilding.value = true
    try {
      const r = await rebuildKbVectors(diagKbId.value)
      message.success(r.data || '已提交重建任务')
    } catch (e) { message.error(e.message || '重建提交失败') }
    finally { diagRebuilding.value = false }
  }

  /* ==================== 知识库健康 ==================== */
  const healthRows = ref([])
  const healthIndex = ref(/** @type {any} */ ({}))
  const healthLoading = ref(false)
  const loadHealth = async () => {
    healthLoading.value = true
    try {
      const r = await documentHealth()
      healthRows.value = r.data?.kbs || []
      healthIndex.value = r.data?.index || {}
    } catch (e) { /* 非管理员/接口异常：表格显示空态 */ }
    finally { healthLoading.value = false }
  }

  onUnmounted(stopIdxStream)

  return {
    idxStats, idxLoading, idxBusy, diagKbId, diag, diagLoading, diagRebuilding, idxKbOptions, idxDrift,
    loadIndexOps, ensureIdxKbOptions, doIndexReindex, doIndexClear, doVectorDiagnose, doRebuildKb,
    healthRows, healthIndex, healthLoading, loadHealth
  }
}
