// @ts-check
// 知识图谱的力导向图渲染（从 KnowledgeGraphModal.vue 抽出）：一次性 setOption、连通链聚焦、
// 节点聚焦/淡化、边标签按缩放显隐、dispose。
//
// 抽出理由：约 230 行，是「怎么把 nodes/edges 画成图、怎么高亮」的纯视图逻辑；
// 与数据拉取、搜索、实体详情无关。
//
// echarts 交互铁律：init + 一次 setOption 之后绝不再 setOption（会重建力模拟与漫游坐标系），
// 高亮/定位用 dispatchAction（运行时动作，不动模拟），聚焦切换=整体 dispose 重建。

import { ref } from 'vue'
import * as echarts from 'echarts'
// 深路径取内部 ecData 写入器：force graph 的 emphasis.focus 只认 'adjacency'，
// 想聚焦「整条关系链」只能自算索引集后写回元素
import { getECData } from 'echarts/lib/util/innerStore.js'
import { typeColor, typeOf } from './graphFormat'

/** 连通分量 → 每个节点的聚焦索引集（{node:[], edge:[]} 均为当前渲染内的数据下标） */
function buildChainFocusSets(nodes, edges, chartLinks, nameToId) {

    const idIndex = new Map(nodes.map((n, i) => [n.id, i]))
    const adj = new Map(nodes.map(n => [n.id, []]))
    edges.forEach(e => {
      if (adj.has(e.source) && adj.has(e.target)) {
        adj.get(e.source).push(e.target)
        adj.get(e.target).push(e.source)
      }
    })
    const compOfId = new Map()
    const compNodes = []
    const compEdges = []
    nodes.forEach(n => {
      if (compOfId.has(n.id)) return
      const c = compNodes.length
      compNodes.push([])
      compEdges.push([])
      const stack = [n.id]
      compOfId.set(n.id, c)
      while (stack.length) {
        const cur = stack.pop()
        compNodes[c].push(idIndex.get(cur))
        for (const next of adj.get(cur)) {
          if (!compOfId.has(next)) { compOfId.set(next, c); stack.push(next) }
        }
      }
    })
    chartLinks.forEach((l, i) => {
      const c = compOfId.get(nameToId.get(l.source))
      if (c != null) compEdges[c].push(i)
    })
    return nodes.map(n => {
      const c = compOfId.get(n.id)
      return { node: compNodes[c], edge: compEdges[c] }
    })
  }

/**
 * 把节点/连线数据转成 echarts 配置（从 useGraphChart 再拆）：节点不能带 id（见内注），
 * 平行边按无向对扇形展开。返回 null 表示该筛选下没有节点。
 * @param {any} data
 * @param {any} focus
 * @param {any[]} allNodes
 * @param {string} typeFilter
 * @param {Map<string,string>} nameToId 出参：name → 实体 id（点击换 id 查详情用）
 */
function buildSeries(data, focus, allNodes, typeFilter, nameToId) {
    const nodes = typeFilter === 'all'
      ? allNodes
      : allNodes.filter(n => typeOf(n) === typeFilter)
    if (!nodes.length) return null
    const edges = data.edges || []
    const idToName = new Map()
    nodes.forEach(n => { nameToId.set(n.name, n.id); idToName.set(n.id, n.name) })
    const degrees = nodes.map(n => Number(n.degree || 1)).sort((a, b) => a - b)
    const maxDegree = Math.max(1, ...degrees)
    // 只给关联度前 35% 的节点常显标签，其余靠 hover/tooltip
    const labelThreshold = degrees[Math.max(0, Math.floor(degrees.length * 0.65))] || 1
    // 节点**不能带 id 字段**：echarts graph 在节点有 id 时以 id 作为 links 的匹配键，
    // 按 name 引用的连线会被整体静默丢弃。实体 id 的映射走 nameToId，不进 echarts。
    const chartNodes = nodes.map(n => {
      const deg = Number(n.degree || 1)
      return {
        name: n.name,
        symbolSize: focus && focus.id === n.id ? 46 : Math.min(46, 12 + Math.round((deg / maxDegree) * 30)),
        label: { show: deg >= labelThreshold, fontSize: 10 },
        itemStyle: { color: focus && focus.id === n.id ? '#e6a23c' : typeColor(typeOf(n)), borderColor: '#fff', borderWidth: 1 },
        emphasis: { focus: 'adjacency', label: { show: true, fontWeight: 'bold' } }
      }
    })
    const chartLinks = edges.map(e => {
      const s = idToName.get(e.source)
      const t = idToName.get(e.target)
      if (!s || !t) return null
      return {
        source: s, target: t,
        value: (e.count || 1) > 1 ? `${e.predicate} ×${e.count}` : e.predicate,
        predicate: e.predicate
      }
    }).filter(Boolean)
    // 同一对实体间的多条平行关系默认线与标签完全重合、叠成重影。
    // 按无向对分组，给平行边对称递增 curveness 扇形展开：线分开，标签随之分开。
    const pairCount = new Map()
    const pairKey = l => (l.source < l.target ? l.source + '\u0000' + l.target : l.target + '\u0000' + l.source)
    chartLinks.forEach(l => {
      const k = pairKey(l)
      pairCount.set(k, (pairCount.get(k) || 0) + 1)
    })
    const pairIdx = new Map()
    chartLinks.forEach(l => {
      const k = pairKey(l)
      const n = pairCount.get(k)
      if (n < 2) return
      const i = pairIdx.get(k) || 0
      pairIdx.set(k, i + 1)
      l.lineStyle = { curveness: (i - (n - 1) / 2) * 0.25 }
    })
    // 整条关系链：按实体无向遍历求连通分量
    const chainSets = buildChainFocusSets(nodes, edges, chartLinks, nameToId)
    return { chartNodes, chartLinks, chainSets }
}

const VIEW_LIMIT = 300
/** 漫游缩放级别低于此值时隐藏连线上的关系标签 */
const EDGE_LABEL_MIN_ZOOM = 0.8

/**
 * @param {object} deps
 * @param {any} deps.graphChartEl 画布容器 ref
 * @param {any} deps.kbId 知识库 id getter
 * @param {any} deps.graphView 视图 ref（graph/list）
 * @param {any} deps.entityTypeFilter 类型筛选 ref
 * @param {any} deps.selectedDetail 右栏详情 ref
 * @param {(id: string) => void} deps.loadEntityDetail 点节点时拉详情
 */
export function useGraphChart({ graphChartEl, entityTypeFilter, selectedDetail, loadEntityDetail }) {
  let chartInstance = null
  let nameToId = new Map()      // echarts 节点按 name 引用；点击时换回实体 id
  let chainFocusSets = null     // 节点数据下标 → 所在连通链的 {node:[], edge:[]} 下标集
  /** 最近一次渲染的入参：重新布局直接用它重算，不再打接口 */
  const lastRender = ref(/** @type {any} */ ({ data: null, focus: null }))
  const viewLimit = ref(VIEW_LIMIT)
  const truncated = ref(false)
  const focused = ref(/** @type {any} */ (null))

  /** 把链索引写到节点元素上：hover/点选的 blur 范围都从这里取（resize 重建后需重写） */
  function applyChainFocus() {
    if (!chartInstance || !chainFocusSets) return
    const data = chartInstance.getModel()?.getSeriesByIndex(0)?.getData()
    if (!data) return
    for (let i = 0; i < data.count(); i++) {
      const el = data.getItemGraphicEl(i)
      if (el) getECData(el).focus = chainFocusSets[i]
    }
  }

  // 节点聚焦（点选/悬停/搜索定位共用）：highlight 触发模糊范围=该点所在整条关系链。
  // 换点先 downplay 旧点，防止上一个点的强调残留
  let focusedNodeName = null

  function focusNodeVisual(name) {
    if (!chartInstance || !name) return
    if (focusedNodeName && focusedNodeName !== name) chartInstance.dispatchAction({ type: 'downplay', seriesIndex: 0 })
    focusedNodeName = name
    chartInstance.dispatchAction({ type: 'highlight', seriesIndex: 0, name })
  }

  function clearNodeFocus() {
    if (!chartInstance || !focusedNodeName) return
    chartInstance.dispatchAction({ type: 'downplay', seriesIndex: 0 })
    focusedNodeName = null
  }

  // 点选聚焦要「钉住」：鼠标移开元素时 echarts 会按 hover 语义清掉全部 blur
  function refocusChain() {
    if (focusedNodeName && chartInstance) {
      chartInstance.dispatchAction({ type: 'highlight', seriesIndex: 0, name: focusedNodeName })
    }
  }

  function disposeChart() {
    if (chartInstance) { chartInstance.dispose(); chartInstance = null }
    focusedNodeName = null
    chainFocusSets = null
  }

  /** 一次性 setOption（此后只 dispatchAction） */
  function renderFromData(data, focus) {
    disposeChart()
    selectedDetail.value = null
    nameToId = new Map()
    lastRender.value = { data, focus }
    if (!data || !data.nodes?.length || !graphChartEl.value) return
    const cssVar = n => (getComputedStyle(document.documentElement).getPropertyValue(n) || '').trim()
    const built = buildSeries(data, focus, data.nodes, entityTypeFilter.value, nameToId)
    if (!built) return
    const { chartNodes, chartLinks, chainSets } = built
    chainFocusSets = chainSets
    viewLimit.value = data.limit || VIEW_LIMIT
    truncated.value = !!data.truncated
    // echarts 走 canvas 渲染，不解析 CSS 变量——读变量当前实际值（随亮暗主题）
    chartInstance = echarts.init(graphChartEl.value)
    // 漫游只覆盖「初始布局矩形」：向四周外扩 1600px，连续平移不会拖出可及范围
    const wrapRect = graphChartEl.value.getBoundingClientRect()
    const pad = 1600
    chartInstance.setOption({
      backgroundColor: 'transparent',
      tooltip: {
        formatter: p => p.dataType === 'edge'
          ? `<b>${p.data.source}</b> —【${p.data.predicate}】→ <b>${p.data.target}</b><br/><span style="color:#999">点节点查看关系与来源块</span>`
          : `<b>${p.name}</b><br/><span style="color:#999">点击查看关系与来源块</span>`
      },
      series: [{
        type: 'graph', layout: 'force', roam: true, draggable: true, cursor: 'grab',
        left: -pad, top: -pad, width: wrapRect.width + pad * 2, height: wrapRect.height + pad * 2,
        force: { repulsion: 320, edgeLength: [60, 150], gravity: 0.2, layoutAnimation: true },
        data: chartNodes,
        links: chartLinks,
        label: { color: cssVar('--app-text'), position: 'right',
          formatter: p => String(p.name || '').length > 14 ? String(p.name).slice(0, 14) + '…' : String(p.name || '') },
        lineStyle: { color: 'rgba(152,160,170,.55)', curveness: 0.05 },
        // 切勿加回 labelLayout（如 hideOverlap）：echarts 6.1 中 edgeLabel.rotate 与 labelLayout
        // 同时配置时，滚轮缩小会让边标签 scale 按 1/zoom 累积爆炸成巨字且放大不恢复（实测复现）。
        edgeLabel: { show: chartNodes.length <= 80, fontSize: 10, color: cssVar('--app-text2'), formatter: '{c}', rotate: 0 },
        edgeSymbol: ['none', 'arrow'], edgeSymbolSize: 6,
        itemStyle: { color: '#4f6ef2' }
      }]
    }, true)
    applyChainFocus()
    // 缩小到阈值以下时隐藏边标签：rotate:0 的边标签不随缩放变小（固定 10px），缩得越小越糊成一团
    let roamZoom = 1
    chartInstance.on('graphRoam', (/** @type {any} */ p) => {
      if (p.zoom == null) return
      roamZoom *= p.zoom
      const show = chartNodes.length <= 80 && roamZoom >= EDGE_LABEL_MIN_ZOOM
      chartInstance.getZr().storage.traverse(el => {
        if (el.type !== 'ec-line') return
        const text = el.parent?.getTextContent?.()
        if (text) text.ignore = !show
      })
      chartInstance.getZr().refresh()
    })
    // 点节点 = 拉服务端实体详情（完整三元组 + 溯源）+ 聚焦该节点所在的整条关系链
    chartInstance.on('click', p => {
      if (p.dataType === 'node') {
        const id = nameToId.get(p.name)
        if (id) {
          loadEntityDetail(id)
          focusNodeVisual(p.name)
        }
      }
    })
    if (focus) {
      focusNodeVisual(focus.name)
      chartInstance.dispatchAction({ type: 'showTip', seriesIndex: 0, name: focus.name })
    }
    // 鼠标离开元素/画布后 echarts 会清掉 blur，按选中点重聚焦（zr 随 dispose 一起销毁，不需解绑）
    chartInstance.getZr().on('mouseout', refocusChain)
    chartInstance.getZr().on('globalout', refocusChain)
  }

  /** 重新布局：用最近一次渲染数据整体重建力模拟，不重新拉接口 */
  function relayout() {
    const lr = lastRender.value
    if (!lr.data) return false
    renderFromData(lr.data, lr.focus)
    return true
  }

  /** 窗口尺寸变化：resize + 重写链索引（resize 重渲染会回退成 adjacency 兜底范围） */
  function onWinResize() {
    if (!chartInstance) return
    chartInstance.resize()
    applyChainFocus()
  }

  /** 类型筛选后重画（只重画当前全景，不重新请求） */
  function redrawForType() {
    if (lastRender.value.data) renderFromData(lastRender.value.data, lastRender.value.focus)
  }

  return {
    viewLimit, truncated, focused, lastRender,
    renderFromData, relayout, onWinResize, redrawForType,
    focusNodeVisual, clearNodeFocus, disposeChart,
    nameToIdOf: () => nameToId,
    hasChart: () => !!chartInstance
  }
}
