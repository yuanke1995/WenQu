// @ts-check
// 市场页「列表与筛选」域（从 MarketplacePage.vue 抽出）：页签（落 URL）、关键词/标签/排序、
// 分页与「加载更多」、条数统计、全局搜索分组、我的上架趋势数据。
//
// 抽出理由：约 300 行，只关心「这一页显示哪些条目、怎么筛」；与安装、详情、上架无关。

import { ref, computed, nextTick, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { listMarketItems, listMarketInstalled, getMyMarketStats } from '../../api'
import { ensureAuth } from '../../utils/auth'
import { refreshMarketUpdates } from '../../utils/marketUpdates'
import { TYPE_TABS, TABS, PAGE_SIZE, SEARCH_PAGE_SIZE, TAB_KEY, errText } from './marketFormat'

/**
 * @param {object} deps
 * @param {any} deps.isAdmin 是否管理员 ref（目录维护入口显隐）
 */
/**
 * 分页取数（从 useMarketList 再拆）：「我安装的」走独立端点，其余走跨类型列表；
 * 请求序号丢弃先发后到的旧响应。
 */
function createPager(deps) {
  const {
    tab, searching, drill, appliedKeyword, tag, tagPool, items, total, counts,
    page, loading, loadingMore, buildParams, collectTags, loadStats, onInstalledView
  } = deps
  const hasMore = computed(() => items.value.length < total.value)
  const requestPage = () => {
    const installedView = tab.value === 'installed' && (!searching.value || drill.value)
    return installedView
      ? listMarketInstalled({
        keyword: drill.value ? appliedKeyword.value : '',
        page: page.value,
        pageSize: searching.value ? SEARCH_PAGE_SIZE : PAGE_SIZE
      })
      : listMarketItems(buildParams())
  }
  let loadSeq = 0
  /** 响应落到状态（从 fetchPage 再拆）：主列表、总数、计数、标签池与旁路刷新 */
  const applyPage = (r, reset) => {
    if (!r || !r.success) throw new Error((r && r.msg) || '读取失败')
    const list = Array.isArray(r.data?.items) ? r.data.items : []
    items.value = reset ? list : items.value.concat(list)
    total.value = Number(r.data?.total || 0)
    counts.value = r.data?.counts || null
    if (reset && !searching.value && !tag.value && tab.value !== 'installed') {
      tagPool.value = collectTags(list)
    }
    if (tab.value === 'mine' && !searching.value) loadStats()
    if (tab.value === 'installed' && !searching.value) onInstalledView()
  }
  const fetchPage = async (reset = true) => {
    const seq = ++loadSeq
    if (reset) loading.value = true
    else loadingMore.value = true
    try {
      const r = await requestPage()
      if (seq !== loadSeq) return
      applyPage(r, reset)
    } catch (e) {
      if (seq !== loadSeq) return
      message.error('加载市场失败：' + errText(e))
    } finally {
      if (seq === loadSeq) {
        loading.value = false
        loadingMore.value = false
      }
    }
  }
  const reload = (clear = true) => {
    if (clear) items.value = []
    page.value = 1
    fetchPage(true)
  }
  const loadMore = () => {
    if (loadingMore.value || !hasMore.value) return
    page.value += 1
    fetchPage(false)
  }
  const refresh = () => reload(false)
  return { fetchPage, reload, loadMore, refresh, hasMore }
}

/** 首个可用页签：URL ?tab= 或本地存的页签，只认已知值 */
const tabOf = v => (typeof v === 'string' && TABS.includes(v) ? v : '')

/** 首次挂载：URL 页签 > 本地存的页签 > 第一个有内容的类型页签 */
async function bootstrapMarket(deps) {
  const { isAdmin, tab, inited, fetchPage, route } = deps
  ensureAuth().then(info => { isAdmin.value = !!info?.admin }).catch(() => { /* 登录态由路由守卫负责 */ })
  refreshMarketUpdates()
  const storedTab = () => {
    try { return tabOf(localStorage.getItem(TAB_KEY)) } catch (e) { return '' }
  }
  const fromRoute = tabOf(route.query.tab)
  if (fromRoute) {
    inited.value = true
    fetchPage(true)
    return
  }
  const stored = storedTab()
  if (stored) {
    tab.value = stored
    await nextTick() // 让上面的页签变化先被 watch 消费掉（inited 仍为 false），避免重复请求
    inited.value = true
    fetchPage(true)
    return
  }
  // 首次进入：落第一个有内容的类型页签（计数失败就保留默认「技能」）
  try {
    const r = await listMarketItems({ page: 1, pageSize: 1 })
    const first = TYPE_TABS.find(t => Number(r?.data?.counts?.byType?.[t.key] || 0) > 0)
    if (first) tab.value = first.key
  } catch (e) { /* 降级到默认页签，不阻塞页面 */ }
  await nextTick()
  inited.value = true
  fetchPage(true)
}

export function useMarketList({ isAdmin }) {
  const route = useRoute()
  const router = useRouter()

  const items = ref([])
  const loading = ref(false)
  const loadingMore = ref(false)
  const keyword = ref('')
  /** 已生效的搜索词：只有回车/清空才改变结果，输入过程中不打断当前列表 */
  const appliedKeyword = ref('')
  /** 搜索时是否钻到某个页签（false=跨类型分组结果） */
  const drill = ref(false)
  const sort = ref('update_time')
  const tag = ref('')
  /** 标签 chips 的候选池：当前页签已加载条目里出现过的标签（切页签重置） */
  const tagPool = ref([])
  const page = ref(1)
  const total = ref(0)
  /** 页签条数（后端 counts：byType 逐类型 + 跨类型 mine，均按当前关键词/标签算），首次加载前为 null 不占位 */
  const counts = ref(/** @type {any} */ (null))
  const statsByItem = ref(/** @type {any} */ ({}))
  /** 首次挂载的页签决定走完再让 watch 接管，避免重复请求 */
  const inited = ref(false)

  const tab = computed({
    get: () => tabOf(route.query.tab) || 'skill',
    set: v => {
      try { localStorage.setItem(TAB_KEY, v) } catch (e) { /* 隐私模式忽略 */ }
      router.replace({ path: '/market', query: v === 'skill' ? {} : { tab: v } })
    }
  })

  const searching = computed(() => appliedKeyword.value !== '')
  const tagOptions = computed(() => tagPool.value)
  const otherTypeCount = computed(() => {
    const byType = counts.value?.byType || {}
    return TYPE_TABS
      .filter(t => t.key !== tab.value)
      .reduce((sum, t) => sum + Number(byType[t.key] || 0), 0)
  })
  const firstOtherTab = computed(() => TYPE_TABS
    .find(t => t.key !== tab.value && Number(counts.value?.byType?.[t.key] || 0) > 0))
  const firstBrowseTab = computed(() => TYPE_TABS
    .find(t => Number(counts.value?.byType?.[t.key] || 0) > 0)?.key || 'skill')
  const searchGroups = computed(() => TYPE_TABS
    .map(t => ({ ...t, items: items.value.filter(it => it.itemType === t.key) }))
    .filter(g => g.items.length))

  const collectTags = list => {
    const freq = new Map()
    for (const it of list) {
      for (const t of (it.tags || [])) {
        if (!t) continue
        freq.set(t, (freq.get(t) || 0) + 1)
      }
    }
    return [...freq.entries()]
      .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0], 'zh-CN'))
      .map(([t]) => t)
      .slice(0, 12)
  }
  const buildParams = () => {
    const p = { page: page.value, pageSize: searching.value ? SEARCH_PAGE_SIZE : PAGE_SIZE, sort: sort.value }
    if (searching.value) {
      p.keyword = appliedKeyword.value
      if (drill.value) {
        if (tab.value === 'mine') p.mine = true
        else p.type = tab.value
      }
    } else if (tab.value === 'mine') {
      p.mine = true
    } else {
      p.type = tab.value
    }
    if (!searching.value && tag.value) p.tag = tag.value
    return p
  }
  /* ==================== 我的上架：作者数据 ==================== */
  const loadStats = async () => {
    try {
      const r = await getMyMarketStats(30)
      if (r && r.success) statsByItem.value = r.data?.byItem || {}
    } catch (e) { /* 作者数据是增强：拉不到不打断列表 */ }
  }
  const statsOf = it => statsByItem.value[it.id] || null

  const pager = createPager({
    tab, searching, drill, appliedKeyword, tag, tagPool, items, total, counts,
    page, loading, loadingMore, buildParams, collectTags, loadStats, onInstalledView: refreshMarketUpdates
  })
  const { fetchPage, reload, loadMore, refresh, hasMore } = pager

  const applySearch = () => {
    appliedKeyword.value = keyword.value.trim()
    drill.value = tab.value === 'mine' || tab.value === 'installed'
    tag.value = ''
    reload(true)
  }
  const onKeywordChange = e => {
    // allow-clear 与手动删空都走这里：清空立即恢复当前页签列表
    const v = (e && e.target && e.target.value) || ''
    if (v !== '') return
    keyword.value = ''
    if (!appliedKeyword.value) return
    appliedKeyword.value = ''
    drill.value = false
    reload(true)
  }
  const clearSearch = () => {
    keyword.value = ''
    appliedKeyword.value = ''
    drill.value = false
    reload(true)
  }
  const pickTag = t => {
    const next = t === tag.value ? '' : (t || '')
    tag.value = next
    keyword.value = ''
    appliedKeyword.value = ''
    drill.value = false
    reload(true)
  }
  const onSortChange = () => reload(true)
  const drillTo = key => {
    drill.value = true
    if (tab.value === key) reload(true)
    else tab.value = key
  }
  const goTab = key => { tab.value = key }

  /* ==================== 页签切换与首次挂载 ==================== */
  watch(tab, () => {
    if (!inited.value) return
    drill.value = !!appliedKeyword.value
    tag.value = ''
    tagPool.value = []
    reload(true)
  })

  onMounted(() => bootstrapMarket({ isAdmin, tab, inited, fetchPage, route }))

  return {
    items, loading, loadingMore, keyword, appliedKeyword, drill, sort, tag, tagPool,
    page, total, counts, statsByItem, tab, searching, hasMore, tagOptions,
    otherTypeCount, firstOtherTab, firstBrowseTab, searchGroups,
    fetchPage, reload, loadMore, refresh, applySearch, onKeywordChange, clearSearch,
    pickTag, onSortChange, drillTo, goTab, statsOf
  }
}
