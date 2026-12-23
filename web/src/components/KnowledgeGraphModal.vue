<template>
  <a-modal :open="open" :title="`知识图谱 · ${kb?.name || ''}`"
           :footer="null" width="96vw" wrap-class-name="kb-graph-workspace"
           :body-style="{ padding: '12px 16px', height: 'calc(100vh - 150px)', overflow: 'hidden' }"
           @update:open="v => emit('update:open', v)">
    <div class="gx-shell">
      <div class="gx-body">
        <GraphLeftPanel />
        <GraphCenterPanel />
        <GraphRightPanel />
      </div>

      <GraphBuildBar />
    </div>

    <!-- §5 源知识块弹层：溯源闭环的最后一跳（三元组 → 块原文 + 所属文档） -->
    <a-modal v-model:open="chunkOpen" :title="chunkData ? `源知识块 · ${chunkData.doc || ''}` : '源知识块'"
             :footer="null" width="680px">
      <div v-if="chunkData" class="chunk-view">
        <div class="chunk-meta">
          <span class="chunk-doc" :title="chunkData.doc">{{ chunkData.doc || '—' }}</span>
          <a-tag v-if="chunkData.chunkIndex != null">第 {{ chunkData.chunkIndex + 1 }} 块</a-tag>
          <span v-if="chunkData.titlePath" class="chunk-path" :title="chunkData.titlePath">{{ chunkData.titlePath }}</span>
        </div>
        <pre class="chunk-content">{{ chunkData.content }}</pre>
        <div v-if="chunkData.truncated" class="graph-note">内容过长，仅展示前部分</div>
      </div>
    </a-modal>
  </a-modal>
</template>

<script setup>
// 图谱弹窗（2026-12 拆分）：904 → 装配层 + 四个子视图 + 两个域模块 + 一份口径表。
// 数据分层：全景走 /view 聚合接口；点实体走 /entity 完整三元组（带来源文档与 chunkId）；
// 搜索命中不在视图内 → /neighbor 邻域子图整体重渲染。
// echarts 交互铁律：init + 一次 setOption 之后绝不再 setOption，高亮用 dispatchAction，
// 聚焦切换=整体 dispose 重建（详见 useGraphChart 头注）。
import { ref, computed, watch, nextTick, onBeforeUnmount, provide } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  graphBuild, graphRebuildTypes, graphStatus, graphTriples, graphClear,
  graphViewData, graphEntityDetail, graphNeighbor, graphSearchEntity, graphChunk
} from '../api'
import GraphLeftPanel from './knowledgegraph/GraphLeftPanel.vue'
import GraphCenterPanel from './knowledgegraph/GraphCenterPanel.vue'
import GraphRightPanel from './knowledgegraph/GraphRightPanel.vue'
import { openTaskStream } from '../api/taskEvents.js'
import GraphBuildBar from './knowledgegraph/GraphBuildBar.vue'
import { useGraphChart } from './knowledgegraph/useGraphChart'
import { ENTITY_TYPE_ORDER, typeColor, typeOf, tripleCols } from './knowledgegraph/graphFormat'

const props = defineProps({
  open: { type: Boolean, default: false },
  /** 知识库对象（至少 id/name；builtin 仅用于按钮显隐口径，由入口决定） */
  kb: { type: Object, default: null }
})
const emit = defineEmits(['update:open'])

const kbId = () => props.kb?.id

/* ==================== 状态 ==================== */
const graphInfo = ref(/** @type {any} */ ({}))
const graphBuilding = ref(false)
const triples = ref([])
const triplesLoading = ref(false)
const triplePage = ref(1)
const tripleTotal = ref(0)
const graphView = ref('graph')
const nodeLimit = ref(40)
const nodeLimitOptions = [
  { value: 40, label: '40 个实体' }, { value: 100, label: '100 个实体' },
  { value: 200, label: '200 个实体' }, { value: 500, label: '500 个实体' }
]
const entityTypeFilter = ref('all')
const selectedDetail = ref(/** @type {any} */ (null))
const entityLoading = ref(false)
const graphChartEl = ref(/** @type {any} */ (null))
const overviewData = ref(/** @type {any} */ (null))
const chunkOpen = ref(false)
const chunkData = ref(/** @type {any} */ (null))

const triplePagination = computed(() => ({
  current: triplePage.value, total: tripleTotal.value, pageSize: 20,
  size: 'small', showSizeChanger: false, showTotal: t => `共 ${t} 条`
}))

/* ==================== 画布 ==================== */
const chart = useGraphChart({ graphChartEl, kbId, graphView, entityTypeFilter, selectedDetail, loadEntityDetail })
const { viewLimit, truncated, focused, renderFromData } = chart

/* ==================== 数据 ==================== */
const refreshGraph = async () => {
  if (!kbId()) return
  try {
    const st = await graphStatus(kbId())
    if (st.success) graphInfo.value = st.data || {}
  } catch (e) { message.error(e.message || '图谱状态加载失败') }
  if (graphView.value === 'graph') nextTick(renderGraphChart)
  else loadTripleList()
}

async function renderGraphChart() {
  if (!kbId() || !graphChartEl.value) return
  let data = null
  try {
    const r = await graphViewData(kbId(), nodeLimit.value)
    if (r.success) data = r.data || {}
  } catch (e) { message.error(e.message || '图谱数据加载失败'); return }
  overviewData.value = data
  focused.value = null
  renderFromData(data, null)
}

/** 邻域聚焦（§5 搜索定位兜底）：以实体为中心整体重渲染，与全景同一渲染函数 */
async function focusEntity(ent) {
  if (!kbId()) return
  try {
    const r = await graphNeighbor(kbId(), ent.id)
    if (!r.success) { message.error(r.msg || '邻域加载失败'); return }
    focused.value = { id: ent.id, name: ent.name || ent.id }
    renderFromData(r.data, focused.value)
  } catch (e) { message.error(e.message || '邻域加载失败') }
}

const backToOverview = () => {
  focused.value = null
  selectedDetail.value = null
  renderFromData(overviewData.value, null)
}

const relayout = () => {
  if (!chart.relayout()) renderGraphChart()
}

const loadTripleList = async () => {
  if (!kbId()) return
  triplesLoading.value = true
  try {
    const r = await graphTriples(kbId(), triplePage.value, 20)
    if (r.success) {
      triples.value = r.data?.rows || []
      tripleTotal.value = r.data?.total || 0
    }
  } catch (e) { message.error(e.message || '三元组加载失败') }
  finally { triplesLoading.value = false }
}
const onTripleTableChange = pg => {
  triplePage.value = pg.current
  loadTripleList()
}
const onGraphViewChange = () => {
  if (graphView.value === 'graph') nextTick(renderGraphChart)
  else if (!triples.value.length) loadTripleList()
}
const onNodeLimitChange = () => nextTick(renderGraphChart)

/* ==================== 实体详情 ==================== */
const detailDocCount = computed(() => {
  const rows = selectedDetail.value?.triples || []
  return new Set(rows.map(r => r.docId || r.doc).filter(Boolean)).size
})
const aliasText = detail => (detail.entity.aliases || []).join('、')

async function loadEntityDetail(entityId) {
  if (!kbId()) return
  entityLoading.value = true
  // 切实体时重置展开态与视图：否则上一实体的分组键会误命中同名的下一实体
  groupOverride.value = {}
  try {
    const r = await graphEntityDetail(kbId(), entityId)
    if (r.success) selectedDetail.value = r.data || null
    else message.error(r.msg || '实体详情加载失败')
  } catch (e) { message.error(e.message || '实体详情加载失败') }
  finally { entityLoading.value = false }
}

/* ==================== 右栏分组展开态 ==================== */
const detailView = ref('doc')
/**
 * 分组的展开态：只记录「用户显式点过」的组，没点过的按位置默认展开前两组。
 * 单状态而非「默认集合 + 关闭集合」两份，避免两处互相打架。
 */
const groupOverride = ref(/** @type {any} */ ({}))
const isGroupOpen = (key, index) => (key in groupOverride.value ? groupOverride.value[key] : index < 2)
const toggleGroup = (key, index) => {
  groupOverride.value = { ...groupOverride.value, [key]: !isGroupOpen(key, index) }
}
const closeEntityPanel = () => { selectedDetail.value = null; chart.clearNodeFocus() }

/* ==================== 源知识块 ==================== */
const openChunk = async r => {
  chunkData.value = null
  chunkOpen.value = true
  try {
    const res = await graphChunk(kbId(), r.chunkId)
    if (res.success) chunkData.value = res.data
    else message.error(res.msg || '源块加载失败')
  } catch (e) { message.error(e.message || '源块加载失败') }
}

/* ==================== 实体搜索（定位） ==================== */
const searchQ = ref('')
const searchOpts = ref([])
const searchHits = ref([])
let searchTimer = null

const onSearchInput = q => {
  clearTimeout(searchTimer)
  if (!q || !q.trim()) { searchOpts.value = []; searchHits.value = []; return }
  searchTimer = setTimeout(async () => {
    try {
      const r = await graphSearchEntity(kbId(), q.trim())
      const hits = r.success ? (r.data || []) : []
      searchHits.value = hits
      searchOpts.value = hits.map(h => ({ value: h.id, label: h.name, mention: h.mentionCount ?? 0 }))
    } catch (e) { /* 搜索失败静默（下拉留空），不打断浏览 */ }
  }, 250)
}

const onSearchPick = async entityId => {
  const ent = searchHits.value.find(h => h.id === entityId)
  searchQ.value = ''
  searchOpts.value = []
  if (!ent) return
  const inView = overviewData.value?.nodes?.some(n => n.id === entityId)
  if (inView && !focused.value) {
    // 已在全景里：直接聚焦 + 打开三元组面板（不动图表状态）
    loadEntityDetail(entityId)
    const name = [...chart.nameToIdOf().entries()].find(([, id]) => id === entityId)?.[0]
    if (chart.hasChart() && name) {
      chart.focusNodeVisual(name)
    }
  } else {
    await focusEntity(ent)
  }
}

/* ==================== 左栏列表 ==================== */
const allEntities = computed(() => {
  const nodes = overviewData.value?.nodes || []
  return [...nodes].sort((a, b) => Number(b.degree || 0) - Number(a.degree || 0))
})
const typeCounts = computed(() => {
  const counts = new Map()
  for (const n of allEntities.value) {
    const t = typeOf(n)
    counts.set(t, (counts.get(t) || 0) + 1)
  }
  return ENTITY_TYPE_ORDER.filter(t => counts.has(t))
    .map(t => ({ label: t, count: counts.get(t), color: typeColor(t) }))
})
const entityList = computed(() => entityTypeFilter.value === 'all'
  ? allEntities.value
  : allEntities.value.filter(n => typeOf(n) === entityTypeFilter.value))
const displayedCount = computed(() => entityList.value.length)
const filteredEntities = computed(() => {
  const q = String(searchQ.value || '').trim().toLowerCase()
  if (!q) return entityList.value
  return entityList.value.filter(e => String(e.name || '').toLowerCase().includes(q))
})

/** 类型筛选：只重画当前全景，不重新请求 */
function setEntityType(t) {
  entityTypeFilter.value = t
  chart.redrawForType()
}

function pickEntity(e) {
  if (!e) return
  loadEntityDetail(e.id)
  if (chart.hasChart() && e.name) chart.focusNodeVisual(e.name)
}

/* ==================== 构建 / 清空 ==================== */
const buildPct = computed(() => {
  const total = Number(graphInfo.value.total || 0)
  const done = Number(graphInfo.value.done || 0)
  return total > 0 ? Math.min(100, Math.round(done * 100 / total)) : 0
})

/** @type {{ close: () => void } | null} */
let graphStream = null
const stopGraphBuildTimer = () => {
  if (graphStream) { graphStream.close(); graphStream = null }
}

const applyGraphStatus = (st, kb) => {
  if (!st?.success || !props.open || kbId() !== kb) return
  graphInfo.value = st.data || {}
  if (!st.data?.building && graphStream) {
    stopGraphBuildTimer()
    message.success('图谱构建完成')
    refreshGraph()
  }
}

const subscribeGraphBuild = kb => {
  stopGraphBuildTimer()
  if (!kb) return
  graphStream = openTaskStream(`/graph/${encodeURIComponent(kb)}/stream`, {
    onEvent: ev => {
      if (!props.open) return
      if (ev.type !== 'ready' && ev.type !== 'graph') return
      if (ev.type === 'graph' && ev.payload?.kbId && ev.payload.kbId !== kb) return
      graphStatus(kb).then(st => applyGraphStatus(st, kb)).catch(() => { /* 等下一次事件 */ })
    }
  })
}

const doBuild = async (forceTypes = false) => {
  graphBuilding.value = true
  try {
    const kb = kbId()
    const r = forceTypes ? await graphRebuildTypes(kb) : await graphBuild(kb)
    if (r.success) {
      message.success(forceTypes ? '已开始补全实体类型（重建抽取）' : '构建已开始')
      subscribeGraphBuild(kb)
    } else message.error(r.msg || '构建启动失败')
  } catch (e) { message.error(e.message || '构建启动失败') }
  finally { graphBuilding.value = false }
}

const doClearGraph = async () => {
  try {
    const r = await graphClear(kbId())
    if (r.success) {
      message.success('图谱已清空')
      focused.value = null
      overviewData.value = null
      selectedDetail.value = null
      refreshGraph()
    } else message.error(r.msg || '清空失败')
  } catch (e) { message.error(e.message || '清空失败') }
}

/** 写操作收进 ⋯：清空是破坏性动作，仍需二次确认 */
function onGraphMenu({ key }) {
  if (key === 'build') {
    doBuild(false)
  } else if (key === 'types') {
    Modal.confirm({
      title: '补全存量实体类型？',
      content: '将清空本库抽取账本并重新抽取全部知识块，会重新消耗抽取模型额度；实体与三元组按幂等去重，已有关系不会丢。',
      okText: '开始补全', cancelText: '取消',
      onOk: () => doBuild(true)
    })
  } else if (key === 'clear') {
    Modal.confirm({
      title: '清空该库全部图谱数据？',
      content: '三元组、实体与抽取记录会全部删除，已开启的 GraphRAG 开关不受影响，可重新构建。',
      okText: '清空', okType: 'danger', cancelText: '取消',
      onOk: doClearGraph
    })
  }
}

/* ==================== 生命周期 ==================== */
window.addEventListener('resize', chart.onWinResize)

watch(() => props.open, open => {
  if (open) {
    // a-modal 内容是懒挂载：open 置真后的下一个 tick 容器才在 DOM
    triplePage.value = 1
    graphView.value = 'graph'
    nodeLimit.value = 40
    searchQ.value = ''
    nextTick(async () => {
      await refreshGraph()
      if (props.open && graphInfo.value.building) subscribeGraphBuild(kbId())
    })
  } else {
    stopGraphBuildTimer()
    chart.disposeChart()
    selectedDetail.value = null
    focused.value = null
    overviewData.value = null
    graphInfo.value = {}
  }
})

onBeforeUnmount(() => {
  stopGraphBuildTimer()
  window.removeEventListener('resize', chart.onWinResize)
  chart.disposeChart()
})

// ==================== 子视图上下文 ====================
provide('kgCtx', {
  // 数据
  graphInfo, graphBuilding, triples, triplesLoading, triplePage, tripleTotal, tripleCols,
  triplePagination, graphView, nodeLimit, nodeLimitOptions, entityTypeFilter, selectedDetail,
  entityLoading, graphChartEl, chunkOpen, chunkData, focused, truncated, viewLimit,
  // 左栏
  searchQ, searchOpts, onSearchInput, onSearchPick, allEntities, typeCounts, entityList,
  filteredEntities, displayedCount, setEntityType, pickEntity,
  // 中栏
  onGraphViewChange, onNodeLimitChange, doBuild, onGraphMenu, refreshGraph, relayout,
  backToOverview, onTripleTableChange,
  // 右栏
  detailView, isGroupOpen, toggleGroup, openChunk, closeEntityPanel, detailDocCount, aliasText,
  // 构建条
  buildPct,
  // 口径
  typeColor, typeOf, ENTITY_TYPE_ORDER
})
</script>

<style scoped src="./knowledgegraph/KnowledgeGraphModal.css"></style>
