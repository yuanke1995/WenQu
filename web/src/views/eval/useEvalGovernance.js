// @ts-check
// 检索评估「标签治理」域：最近一次月度扫描、立即扫描、三类清单筛选。
//
// 只负责治理报告这一屏；不改用例、不跑实验。条目点击后的跳转由装配层接线，
// 避免本域反过来依赖诊断台的筛选状态。

import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import { getEvalGovernanceLatest, scanEvalGovernance } from '../../api'
import {
  GOVERNANCE_META, governanceItemRows, governanceMeta, governanceRowDetail,
  governanceScopeText, governanceStatusText, governanceStatusTone
} from './evalFormat'

/**
 * @param {object} deps
 * @param {any} deps.scopeKbId 知识库范围 ref
 * @param {any} deps.canWrite 是否可写 ref
 */
export function useEvalGovernance({ scopeKbId, canWrite }) {
  const governance = ref(/** @type {any} */ (null))
  const govLoading = ref(false)
  const govScanning = ref(false)
  const govFilter = ref('all')

  const govStatus = computed(() => governance.value?.status || 'none')
  const govStatusText = computed(() => governanceStatusText(govStatus.value))
  const govStatusTone = computed(() => governanceStatusTone(govStatus.value))
  const itemCount = computed(() => governance.value?.itemCount || 0)
  const govRows = computed(() => governanceItemRows(governance.value?.report))
  const govFilteredRows = computed(() =>
    govFilter.value === 'all' ? govRows.value : govRows.value.filter(r => r.kind === govFilter.value))
  const govCounts = computed(() => {
    const report = governance.value?.report || {}
    return GOVERNANCE_META.map(meta => ({
      ...meta,
      count: (report[meta.key] || []).length || governance.value?.[`${meta.key}Count`] || 0
    }))
  })
  const govScannedAt = computed(() =>
    governance.value?.report?.scannedAt || governance.value?.createTime || '')

  async function loadGovernance() {
    govLoading.value = true
    const requestedScope = scopeKbId.value
    try {
      const r = await getEvalGovernanceLatest(requestedScope)
      if (r.success && requestedScope === scopeKbId.value) governance.value = r.data
    } catch (e) {
      message.error(e instanceof Error ? e.message : '加载标签治理报告失败')
    } finally {
      govLoading.value = false
    }
  }

  async function doGovernanceScan() {
    if (!canWrite.value || govScanning.value) return
    govScanning.value = true
    try {
      const r = await scanEvalGovernance(scopeKbId.value)
      if (r.success) {
        governance.value = r.data
        govFilter.value = 'all'
        const n = r.data?.itemCount || 0
        message.success(n ? `扫描完成：${n} 项待处理` : '扫描完成：没有发现待处理项')
      } else {
        message.error(r.msg || '扫描失败')
      }
    } catch (e) {
      message.error(e instanceof Error ? e.message : '扫描失败')
    } finally {
      govScanning.value = false
    }
  }

  return {
    governance, govLoading, govScanning, govFilter,
    govStatus, govStatusText, govStatusTone, itemCount,
    govRows, govFilteredRows, govCounts, govScannedAt,
    loadGovernance, doGovernanceScan,
    GOV_META: GOVERNANCE_META, govMeta: governanceMeta, govDetail: governanceRowDetail,
    govScopeText: governanceScopeText
  }
}
