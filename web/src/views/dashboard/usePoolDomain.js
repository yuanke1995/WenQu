// @ts-check
// 数据看板「采样标注」域（从 DashboardPage.vue 抽出）：漏斗统计、样本队列、标注回流、忽略。
//
// 抽出理由：这一域自洽（只有「入池/处置/回流」三个计数与一张队列），与其余页签无共享态；
// 摊在 1800 行 SFC 里时，改一条回流口径要在模板与其它页签之间翻找。
//
// 依赖注入：api / message / loadOverview（回流后总览的待办计数要跟着降）由调用方传入。

import { ref, computed } from 'vue'

/**
 * @param {object} deps
 * @param {any} deps.api 后端接口集合
 * @param {any} deps.message antd message
 * @param {() => void} deps.refreshOverview 回流/忽略后刷新总览（待办计数同源）
 */
export function usePoolDomain({ api, message, refreshOverview }) {
  const poolStats = ref(/** @type {any} */ ({}))
  const poolStatus = ref('pending')
  const poolRows = ref([])
  const poolLoading = ref(false)
  const poolPage = ref(1)
  const poolTotal = ref(0)
  const POOL_SIZE = 10
  const sampling = ref(false)
  const funnel = computed(() => {
    const pending = Number(poolStats.value.pending || 0)
    const labeled = Number(poolStats.value.labeled || 0)
    const dismissed = Number(poolStats.value.dismissed || 0)
    const inCheckup = Number(poolStats.value.inCheckup || 0)
    const total = pending + labeled + dismissed
    const pct = v => total ? Math.round(v / total * 1000) / 10 : 0
    return [
      { label: '样本入池', value: total, pct: total ? 100 : 0 },
      { label: '已处置', value: labeled + dismissed, pct: pct(labeled + dismissed) },
      { label: '已回流评测集', value: labeled, pct: pct(labeled) },
      { label: '已进入体检对比', value: inCheckup, pct: pct(inCheckup) }
    ]
  })

  const loadPoolStats = async () => {
    try {
      const r = await api.getTraceStats()
      if (r.success) poolStats.value = r.data || {}
    } catch (e) { /* 静默 */ }
  }
  const loadPool = async (p) => {
    if (typeof p === 'number') poolPage.value = p
    else poolPage.value = 1
    poolLoading.value = true
    try {
      const r = await api.listTracePool({ status: poolStatus.value, page: poolPage.value, size: POOL_SIZE })
      if (r.success) {
        poolRows.value = r.data?.rows || []
        poolTotal.value = r.data?.total || 0
      } else message.error(r.msg || '加载失败')
    } catch (e) { message.error(e.message || '加载失败（采样池为管理员功能）') }
    finally { poolLoading.value = false }
  }
  const doSample = async () => {
    sampling.value = true
    try {
      const r = await api.runTraceSampling()
      if (r.success) {
        const d = r.data || {}
        message.success(`采样完成：差评 ${d.bad || 0} / 无引用 ${d.nohit || 0} / 随机 ${d.random || 0}`)
        loadPool()
        loadPoolStats()
        refreshOverview()
      } else message.error(r.msg || '采样失败')
    } catch (e) { message.error(e.message || '采样失败') }
    finally { sampling.value = false }
  }

  const labelModal = ref(false)
  const labelLoading = ref(false)
  const labelRow = ref(/** @type {any} */ (null))
  const labelKnowledgeIds = ref(/** @type {string[]} */ ([]))
  const labelNote = ref('')
  const openLabel = async record => {
    labelRow.value = record
    labelKnowledgeIds.value = []
    labelNote.value = record.note || ''
    labelModal.value = true
    if (record.qaLogId || record.id) {
      try {
        const r = await api.getChatTrace(record.qaLogId)
        const src = r.data?.message?.sources || []
        const ids = src.map(s => s.knowledgeId).filter(Boolean)
        if (ids.length) labelKnowledgeIds.value = [...new Set(ids)]
      } catch (e) { /* 预填失败不阻断 */ }
    }
  }
  const submitLabel = async () => {
    if (!labelKnowledgeIds.value.length) { message.warning('请至少填 1 个期望命中的知识块'); return }
    labelLoading.value = true
    try {
      const r = await api.labelTraceSample(labelRow.value.id, labelKnowledgeIds.value, labelNote.value)
      if (r.success) {
        const ev = r.data?.eval || {}
        if (ev.added) message.success('已标注并回流评测集')
        else message.info(ev.reason || '评测集已存在相同问题，样本已标记为已回流')
        labelModal.value = false
        loadPool()
        loadPoolStats()
        refreshOverview()
      } else message.error(r.msg || '回流失败')
    } catch (e) { message.error(e.message || '回流失败') }
    finally { labelLoading.value = false }
  }
  const doDismiss = record => {
    api.dismissTraceSample(record.id).then(r => {
      if (r.success) {
        message.success('已忽略')
        loadPool(); loadPoolStats(); refreshOverview()
      } else message.error(r.msg || '操作失败')
    }).catch(e => message.error(e.message || '操作失败'))
  }

  return {
    poolStats, poolStatus, poolRows, poolLoading, poolPage, poolTotal, POOL_SIZE, sampling, funnel,
    loadPoolStats, loadPool, doSample,
    labelModal, labelLoading, labelRow, labelKnowledgeIds, labelNote, openLabel, submitLabel, doDismiss
  }
}
