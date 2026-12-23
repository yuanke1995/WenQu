// @ts-check
import { STORAGE_KEYS } from '../../utils/storageKeys.js'
// 「健康判定与列表视图」域（从 ProvidersPage.vue 抽出）：状态点口径、筛选/排序/搜索、
// 主动核验（单家 / 可见批量 / 勾选批量）、模型矩阵。
//
// 抽出理由：这一域是「一份供应商列表 + 派生视图 + 三类核验动作」，只依赖 api/message 与列表，
// 与编辑弹窗、模型弹窗无关；摊在 2500 行 SFC 里时，改一条健康口径要跨模板与四处函数翻找。

import { ref, computed } from 'vue'

/**
 * 单一判定函数：卡片状态点、表格状态列、矩阵行、分段筛选都读它，避免四处口径漂移。
 * 优先级：停用 > 额度 > 核验——额度不足是被动撞错定性的「模型用不了」，
 * 一次免费的 /models 可达核验不能把它抹掉（后端同取舍，见 ProviderVerifyService）。
 * cls 三分：bad=红（异常）、ok=绿、idle=灰（停用/未核验/网关不提供 /models 无法核验），筛选按 cls 归类。
 * unsupported 是中性的「无法核验」而非故障：自部署网关常不实现 /v1/models，404 只说明探测接口缺失。
 */
export function health(p) {
  if (!p.enabled) return { key: 'idle', cls: 'idle', label: '已停用', tip: '已停用：它的模型不再可选' }
  if (p.quotaBlocked) return { key: 'blocked', cls: 'bad', label: '额度不足', tip: p.quotaMessage || '账户余额不足或套餐已到期' }
  const s = p.verifyStatus
  if (s === 'expired') return { key: 'expired', cls: 'bad', label: '额度不足', tip: p.verifyMessage || '核验检出额度耗尽' }
  if (s === 'unreachable') return { key: 'unreachable', cls: 'bad', label: '不可达', tip: p.verifyMessage || '无法连接网关' }
  if (s === 'unsupported') return { key: 'unsupported', cls: 'idle', label: '无法核验', tip: p.verifyMessage || '网关未提供 /v1/models，无法自动核验' }
  if (s === 'rejected') return { key: 'rejected', cls: 'bad', label: '网关拒绝', tip: p.verifyMessage || 'API Key 可能已失效或被吊销' }
  if (s === 'ok') return { key: 'ok', cls: 'ok', label: '可达', tip: `上次核验 ${p.lastVerifyMs ?? '—'}ms` }
  return { key: 'never', cls: 'idle', label: '未核验', tip: '打开页面时会自动核验陈旧项；也可在卡片「⋯」里立即核验' }
}

/** 批量核验里要报「异常」的状态：unsupported 只是网关不提供 /v1/models，算中性不算故障 */
const needsAttention = (s) => Boolean(s) && s !== 'ok' && s !== 'unsupported'

/** 批量核验结果分档：全部可达 / 仅无法核验 / 含异常，避免两个入口各写一套口径 */
function verifyOutcome(rows) {
  const bad = rows.filter((x) => needsAttention(x.verifyStatus))
  const unsupported = rows.filter((x) => x.verifyStatus === 'unsupported')
  const names = (arr) => arr.map((b) => b.name).join('、')
  if (!bad.length && !unsupported.length) return { allOk: true }
  if (!bad.length) {
    return { allOk: false, bad, unsupported,
      info: `已核验 ${rows.length} 家：${unsupported.length} 家无法核验（${names(unsupported)}）` }
  }
  return { allOk: false, bad, unsupported,
    warn: `已核验 ${rows.length} 家：${bad.length} 家异常（${names(bad)}）`
      + (unsupported.length ? `，${unsupported.length} 家无法核验` : '') }
}

/** 相对时间：核验时间要一眼读出「新不新」，超过 7 天回落成日期 */
export const relTime = v => {
  if (!v) return '从未'
  const t = typeof v === 'number' ? v : Date.parse(String(v))
  if (!Number.isFinite(t)) return String(v)
  const d = Date.now() - t
  if (d < 60e3) return '刚刚'
  if (d < 3600e3) return Math.floor(d / 60e3) + '分钟前'
  if (d < 86400e3) return Math.floor(d / 3600e3) + '小时前'
  if (d < 7 * 86400e3) return Math.floor(d / 86400e3) + '天前'
  const dt = new Date(t)
  return `${dt.getFullYear()}-${String(dt.getMonth() + 1).padStart(2, '0')}-${String(dt.getDate()).padStart(2, '0')}`
}

/** 模型 chip 悬浮：模型名 + 类型 + 窗口，不开「管理模型」也能速览 */
export const chipTitle = (b, TYPE_META, fmtWindow) =>
  `${b.modelId} · ${TYPE_META[b.modelType]?.label || b.modelType}`
  + (b.contextWindow ? ` · 窗口 ${fmtWindow(b.contextWindow)}` : '')

const HEALTH_RANK = { bad: 0, ok: 1, idle: 2 }
const sortOptions = [
  { value: 'health', label: '健康度优先' },
  { value: 'usage', label: '近7天用量' },
  { value: 'name', label: '名称' }
]

/**
 * @param {object} deps
 * @param {any} deps.api 供应商接口集合
 * @param {any} deps.message antd message
 * @param {any} deps.Modal antd Modal
 * @param {any} deps.list 供应商列表 ref
 * @param {any} deps.selected 批量勾选 ref
 * @param {any} deps.batchBusy 批量在途 ref
 * @param {() => Promise<void>} deps.reload 重拉列表
 */
export function useProviderList({ api, message, Modal, list, selected, batchBusy, reload }) {
  // ---- 列表工具栏状态：筛选 / 排序 / 搜索 / 视图 ----
  const healthFilter = ref('all')   // all | ok | bad | off（off=停用或未核验灰档）
  const sortKey = ref('health')     // health | usage | name
  const searchKw = ref('')
  // 视图选择记 localStorage：这是个人浏览习惯，不该每次进页都回到默认
  const view = ref(localStorage.getItem(STORAGE_KEYS.PROVIDER_VIEW) === 'table' ? 'table' : 'card')
  const setView = v => {
    view.value = v
    try { localStorage.setItem(STORAGE_KEYS.PROVIDER_VIEW, v) } catch (e) { /* 隐私模式写不进就算了 */ }
  }
  // 首屏用骨架屏而不是整页转圈：先见结构再见数据；后续刷新仍走 a-spin
  const firstLoad = ref(true)

  const filterCounts = computed(() => {
    const c = { all: list.value.length, ok: 0, bad: 0, off: 0 }
    for (const p of list.value) {
      const cls = health(p).cls
      c[cls === 'bad' ? 'bad' : cls === 'ok' ? 'ok' : 'off']++   // idle（停用/未核验）归「已停用」档
    }
    return c
  })
  const filterOptions = computed(() => [
    { value: 'all', label: `全部 ${filterCounts.value.all}` },
    { value: 'ok', label: `正常 ${filterCounts.value.ok}` },
    { value: 'bad', label: `异常 ${filterCounts.value.bad}` },
    { value: 'off', label: `已停用 ${filterCounts.value.off}` }
  ])

  /** 筛选 + 搜索 + 排序后的展示列表（卡片视图与表格视图同一数据源） */
  const filteredList = computed(() => {
    let arr = list.value
    const f = healthFilter.value
    if (f !== 'all') {
      arr = arr.filter((p) => {
        const cls = health(p).cls
        return f === 'ok' ? cls === 'ok' : f === 'bad' ? cls === 'bad' : cls === 'idle'
      })
    }
    const kw = (searchKw.value || '').trim().toLowerCase()
    if (kw) {
      arr = arr.filter((p) => (p.name || '').toLowerCase().includes(kw)
        || (p.modelBriefs || []).some((b) => (b.modelId || '').toLowerCase().includes(kw)
          || (b.displayName || '').toLowerCase().includes(kw)))
    }
    const s = sortKey.value
    if (s === 'name') return [...arr].sort((a, b) => (a.name || '').localeCompare(b.name || '', 'zh'))
    if (s === 'usage') return [...arr].sort((a, b) => ((b.usage7d && b.usage7d.calls) || 0) - ((a.usage7d && a.usage7d.calls) || 0))
    // 健康度优先：异常置顶（Array.sort 稳定，同档保持后端 sort_order 序）
    return [...arr].sort((a, b) => HEALTH_RANK[health(a).cls] - HEALTH_RANK[health(b).cls])
  })
  const resetFilters = () => { healthFilter.value = 'all'; searchKw.value = '' }

  // ---- 主动核验 ----
  const verifyingIds = ref(/** @type {any} */ ({}))   // id → true：单家核验在途，防连点重复打网关
  const verifyAllBusy = ref(false)
  const setVerifying = (id, on) => {
    const next = { ...verifyingIds.value }
    if (on) next[id] = true; else delete next[id]
    verifyingIds.value = next
  }

  /** 单家核验：结果就地写回行（expired 同步登记额度标记，与后端被动通道一致），不整页刷新 */
  const doVerify = async (p) => {
    if (verifyingIds.value[p.id]) return
    setVerifying(p.id, true)
    try {
      const r = await api.verifyProvider(p.id)
      const d = (r && r.data) || {}
      p.verifyStatus = d.verifyStatus ?? null
      p.lastVerifyMs = d.lastVerifyMs ?? null
      p.verifyMessage = d.verifyMessage ?? null
      p.lastVerifiedAt = new Date().toISOString()
      if (d.verifyStatus === 'expired') {
        p.quotaBlocked = true
        p.quotaMessage = d.verifyMessage || p.quotaMessage || '账户余额不足或套餐已到期'
      }
      const h = health(p)
      if (h.cls === 'ok') message.success(`「${p.name}」可达（${p.lastVerifyMs ?? '—'}ms）`)
      else if (h.key === 'unsupported') message.info(`「${p.name}」无法核验：${h.tip}`)
      else message.warning(`「${p.name}」${h.label}：${h.tip}`)
    } catch (e) {
      message.error(`核验失败：${e?.message || '请稍后重试'}`)
    } finally {
      setVerifying(p.id, false)
    }
  }

  /** 工具栏「全部重新核验」：对当前筛选可见的启用供应商批量探测（不是全量，用户在看哪档就核哪档） */
  const doVerifyVisible = async () => {
    const targets = filteredList.value.filter((p) => p.enabled && p.manageable)
    if (!targets.length) { message.info('当前视图没有可核验的启用供应商'); return }
    verifyAllBusy.value = true
    try {
      const r = await api.verifyProvidersBatch(targets.map((p) => p.id))
      const rows = (r && r.data) || []
      await reload()
      const o = verifyOutcome(rows)
      if (o.allOk) message.success(`已核验 ${rows.length} 家，全部可达`)
      else if (o.info) message.info(o.info)
      else message.warning(o.warn)
    } catch (e) {
      message.error(`核验失败：${e?.message || '请稍后重试'}`)
    } finally {
      verifyAllBusy.value = false
    }
  }

  /** 批量管理模式下的「批量核验」：只核勾选的；异常逐条列出来，不汇总成一个数字吞掉原因 */
  const doBatchVerify = async () => {
    if (!selected.value.length) return
    batchBusy.value = true
    try {
      const r = await api.verifyProvidersBatch([...selected.value])
      const rows = (r && r.data) || []
      await reload()
      const o = verifyOutcome(rows)
      if (o.allOk) message.success(`已核验 ${rows.length} 家，全部可达`)
      else if (o.info) message.info(o.info)
      else Modal.warning({
        title: `核验完成：${rows.length} 家中 ${o.bad.length} 家异常`,
        content: o.bad.map((b) => `「${b.name}」：${b.verifyMessage || b.verifyStatus}`).join('；')
          + (o.unsupported.length ? `；另有 ${o.unsupported.length} 家无法核验（${o.unsupported.map((b) => b.name).join('、')}）` : ''),
        okText: '知道了'
      })
    } catch (e) {
      message.error('批量核验失败：' + (e.message || ''))
    } finally {
      batchBusy.value = false
    }
  }

  // ---- 模型矩阵（同名模型跨供应商对比） ----
  const showMatrix = ref(false)
  const matrixLoading = ref(false)
  // 懒加载 + 缓存一次：矩阵要聚合全部供应商×模型，开页不该付这个代价；
  // 列表每次 load()（增删改/核验后都会走到）把缓存作废，避免读到旧对比
  const matrixData = ref(/** @type {any} */ (null))
  const loadMatrix = async () => {
    if (matrixData.value) return
    matrixLoading.value = true
    try {
      const r = await api.providerMatrix()
      matrixData.value = (r && r.data) || []
    } catch (e) {
      message.error(`矩阵加载失败：${e?.message || '请稍后重试'}`)
      matrixData.value = []
    } finally {
      matrixLoading.value = false
    }
  }
  const openMatrix = async () => { showMatrix.value = true; await loadMatrix() }
  /** 矩阵条目 → 状态点：后端已带上 providerEnabled/quotaBlocked/verifyStatus，复用卡片同一判定 */
  const entryHealth = (e) => health({
    enabled: e.providerEnabled,
    quotaBlocked: e.quotaBlocked,
    quotaMessage: null,
    verifyStatus: e.verifyStatus,
    lastVerifyMs: e.lastVerifyMs,
    verifyMessage: null
  })
  return {
    healthFilter, sortKey, searchKw, view, setView, firstLoad, sortOptions,
    filterCounts, filterOptions, filteredList, resetFilters,
    verifyingIds, verifyAllBusy, doVerify, doVerifyVisible, doBatchVerify,
    showMatrix, matrixLoading, matrixData, openMatrix, entryHealth
  }
}
