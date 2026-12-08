<template>
  <!-- 工作流画布编辑器（M2）：DSL 是唯一真源，画布只是编辑器——
       加载即还原图形（坐标读 DSL position），保存即序列化回 DSL（坐标写回 position）。
       连线校验：禁悬空/自环、start 无入边、end 无出边、非 loop 禁成环、条件出边必须挂已声明分支。 -->
  <div class="wf-editor" :class="{ 'wf-preview': preview }">
    <div class="wf-toolbar">
      <button class="app-btn ghost small wf-tb-back" @click="$emit('back')"><arrow-left-outlined /> 返回</button>
      <a-input v-model:value="name" class="wf-name" :maxlength="100" :disabled="readonly" placeholder="工作流名称" @change="dirty = true" />
      <!-- 归属工作区：选上之后，这个工作区页的「自动化 → 工作流」才列得到它（运行记录与产物也跟着进去） -->
      <a-select v-model:value="projectId" class="wf-ws" :disabled="readonly" allow-clear
                placeholder="不挂工作区" :options="workspaceOptions" @change="dirty = true" />
      <div class="wf-tb-status">
        <span class="wf-dot" :class="dirty ? 'dot-dirty' : 'dot-saved'" />
        <span class="wf-save-hint">{{ readonly ? '只读（共享查看）' : (dirty ? '有未保存改动' : '已保存') }}</span>
        <span class="wf-tb-sep" />
        <a-tag v-if="publishedVersion != null" color="green" class="wf-ver">已发布 v{{ publishedVersion }}</a-tag>
        <a-tag v-else-if="workflowId" class="wf-ver">草稿</a-tag>
      </div>
      <span class="flex-gap"></span>
      <div class="wf-tb-actions">
        <button class="app-btn ghost small" :disabled="busy" @click="doValidate">校验</button>
        <button class="app-btn ghost small" :disabled="busy" @click="openCredentials">凭据</button>
        <button class="app-btn ghost small" :disabled="busy" @click="showHistory">运行历史</button>
        <button class="app-btn small" :disabled="busy || !workflowId" @click="openRun">
          <play-circle-outlined /> 运行
        </button>
        <!-- 只读（共享查看）：不出现保存/发布入口——后端也会拒绝，前端不给死路 -->
        <template v-if="!readonly">
          <button class="app-btn small" :disabled="busy" @click="doSave">保存</button>
          <!-- M4：发布把当前草稿冻结成一个版本（API 触发 / 智能体绑定跑的是已发布版本，草稿继续可改） -->
          <button class="app-btn primary small" :disabled="busy || !workflowId" @click="doPublish">
            <cloud-upload-outlined /> {{ publishedVersion != null ? '发布新版本' : '发布' }}
          </button>
        </template>
      </div>
    </div>

    <div class="wf-body">
      <!-- 左侧节点面板：按用途分组，拖拽到画布或点击添加（瀑布排布）。只读模式整栏隐藏 -->
      <div v-if="!readonly" class="wf-palette">
        <div class="wf-palette-title">节点</div>
        <template v-for="g in PALETTE_GROUPS" :key="g.title">
          <div class="wf-palette-group">{{ g.title }}</div>
          <div v-for="t in g.types" :key="t" class="wf-palette-item" :class="{ disabled: t === 'start' && hasStart }"
               :title="TYPE_META[t].brief"
               draggable="true" @dragstart="onDragStart($event, t)" @click="addNodeAt(t)">
            <span class="wf-node-ico" :style="{ background: tint(colorOf(t)), color: colorOf(t) }">
              <span class="wf-node-icon">{{ TYPE_META[t].icon }}</span>
            </span>
            <span class="wf-palette-name">{{ TYPE_META[t].label }}</span>
          </div>
        </template>
        <div class="wf-palette-hint">拖拽或点击添加；Delete 删除；右键有菜单</div>
      </div>

      <!-- 画布（网格吸附 16px：节点落点整齐；右下角小地图 + 缩放控件） -->
      <div class="wf-canvas-wrap" @drop="onDrop" @dragover.prevent>
        <VueFlow v-model:nodes="nodes" v-model:edges="edges"
                 :delete-key-code="['Backspace', 'Delete']"
                 :default-edge-options="EDGE_OPTIONS"
                 :snap-to-grid="true" :snap-grid="[16, 16]"
                 :min-zoom="0.2" :max-zoom="2"
                 :nodes-draggable="!readonly" :nodes-connectable="!readonly" :edges-updatable="!readonly"
                 @connect="onConnect" @node-click="onNodeClick" @pane-click="closeDrawer"
                 @nodes-change="onNodesChange" @edges-change="onEdgesChange"
                 @node-context-menu="onNodeContextMenu" @edge-context-menu="onEdgeContextMenu"
                 @pane-context-menu="onPaneContextMenu">
          <Background :gap="16" pattern-color="var(--app-border)" :size="1.2" />
          <MiniMap class="wf-minimap" :node-color="minimapColor" pannable zoomable />
          <Controls class="wf-controls" :show-interactive="false" />
          <template #node-wf="nodeProps">
            <div class="wf-node" :style="{ '--nc': colorOf(nodeProps.data.nodeType) }"
                 :class="[`wf-${nodeProps.data.nodeType}`, nodeProps.data.run ? `run-${nodeProps.data.run.status}` : '']">
              <Handle v-if="nodeProps.data.nodeType !== 'start'" type="target" :position="Position.Left" />
              <Handle v-if="nodeProps.data.nodeType !== 'end'" type="source" :position="Position.Right" />
              <div class="wf-node-head">
                <span class="wf-node-ico" :style="{ background: tint(colorOf(nodeProps.data.nodeType)), color: colorOf(nodeProps.data.nodeType) }">
                  <span class="wf-node-icon">{{ TYPE_META[nodeProps.data.nodeType]?.icon }}</span>
                </span>
                <div class="wf-node-titles">
                  <span class="wf-node-label">{{ nodeProps.data.label }}</span>
                  <!-- 节点 id 直接可见：变量引用 {{id.key}} 要用到它，不用回抽屉里翻 -->
                  <span class="wf-node-id">{{ nodeProps.id }}</span>
                </div>
              </div>
              <div class="wf-node-sub">{{ subText(nodeProps.data) }}</div>
              <!-- 第 4 期并发可视化：执行中呼吸灯（node_start 实时点亮，并行分支多节点同时亮；完成被徽章覆盖） -->
              <div v-if="nodeProps.data.run && nodeProps.data.run.status === 'running'" class="wf-node-running">
                <span class="wf-node-breath"></span><span>执行中…</span>
              </div>
              <div v-else-if="nodeProps.data.run" class="wf-node-badge" :class="`badge-${nodeProps.data.run.status}`">
                {{ nodeProps.data.run.status === 'success' ? '✓' : nodeProps.data.run.status === 'waiting' ? '✋' : nodeProps.data.run.status === 'retrying' ? '↻' : '✕' }} {{ fmtMs(nodeProps.data.run.elapsedMs) }}
              </div>
            </div>
          </template>
        </VueFlow>
      </div>
    </div>

    <FlowDrawer />
    <FlowModals />
  </div>
</template>

<script setup>
import { ref, reactive, computed, nextTick, watch, onBeforeUnmount, provide } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { ArrowLeftOutlined, PlayCircleOutlined, CloudUploadOutlined } from '@ant-design/icons-vue'
import { VueFlow, useVueFlow, MarkerType, Handle, Position } from '@vue-flow/core'
import { Background } from '@vue-flow/background'
import { MiniMap } from '@vue-flow/minimap'
import { Controls } from '@vue-flow/controls'
import '@vue-flow/core/dist/style.css'
import '@vue-flow/core/dist/theme-default.css'
import '@vue-flow/minimap/dist/style.css'
import '@vue-flow/controls/dist/style.css'
import ModelSelect from '../components/ModelSelect.vue'
import {
  getWorkflow, createWorkflow, updateWorkflow, validateWorkflowDsl,
  runWorkflowAsync, cancelWorkflowRun, subscribeWorkflowRun,
  listWorkflowRuns, getWorkflowRun, getWorkflowPendingApproval,
  listKnowledgeBases, listAvailableAgents, resolveWorkflowApproval, publishWorkflow,
  getWorkflowConfigDefaults,
  listAvailableSkills, getMcpStatus,
  listCredentials, createCredential, updateCredential, deleteCredential,
  listProjects
} from '../api'
import { fmtClock } from '../utils/format'
import FlowDrawer from './flow/FlowDrawer.vue'
import FlowModals from './flow/FlowModals.vue'
import { useFlowRun } from './flow/useFlowRun'
import { safeParse, subText, fmtMs, traceTagColor, traceTagText, runLabel, runColor } from './flow/flowUtils'
import { validateNodeConfig, danglingBranchEdges } from './flow/flowValidate'
import {
  TYPE_META, PALETTE, PALETTE_GROUPS, colorOf, tint, EDGE_OPTIONS, OUTPUT_KEYS,
  blankConfig, nodesOfDsl, edgesOfDsl, dslOfGraph, upstreamOf, waterfallPos
} from './flow/flowMeta'

const props = defineProps({
  workflowId: { type: String, default: '' },  // 空 = 新建
  /** 只读（共享查看）：隐藏保存/发布/节点面板，禁用拖拽连线——后端同样会拒绝写操作 */
  readonly: { type: Boolean, default: false },
  /** 直接传入 DSL（市场详情只读预览用）：传了就按这份 DSL 渲染，不再按 id 拉取 */
  dsl: { type: String, default: '' },
  /** 纯预览：隐藏顶部工具栏与小地图（市场详情用，画布仍可缩放/查看节点配置） */
  preview: { type: Boolean, default: false }
})
const emit = defineEmits(['back', 'saved'])

const { addEdges, removeEdges, updateNodeData, findNode, screenToFlowCoordinate, fitView, zoomIn, zoomOut, zoomTo, addSelectedNodes } = useVueFlow()

// 模板里要展示「字面量大括号」时拼这两个常量——不能写 {{ '{{' }}：模板 tokenizer 不识别引号，
// 会在字符串内部的第一个 }} 处截断插值（实测编译报 Unterminated string constant）
const LBB = '{{'
const RBB = '}}'

/** 小地图节点取色：与画布节点同色（未配置类型回落灰） */
const minimapColor = n => colorOf(n?.data?.nodeType)

// ---------- 状态 ----------
const nodes = ref([])
const edges = ref([])
const name = ref('')
/** 归属工作区：空 = 不挂。保存时总带上当前值——载入时已从详情回填，不会把已有归属冲掉 */
const projectId = ref('')
const workspaces = ref([])
const workspaceOptions = computed(() => workspaces.value
  .filter(p => p.selectionStatus !== 'implicit' && !p.isImplicit)
  .map(p => ({ value: p.id, label: p.displayName || p.name || '未命名工作区' })))
// 拉不到要说出来：空下拉会被读成「我还没有工作区」，而实际是接口挂了
listProjects()
  .then(r => { workspaces.value = (r && r.data) || [] })
  .catch(e => message.warning('归属工作区列表没拉到：' + (e.message || '请刷新重试')))
const workflowId = ref(props.workflowId)
const dirty = ref(false)
const busy = ref(false)
const drawer = ref(false)
const drawerTab = ref('config')
const selectedId = ref('')
const editConfig = ref({})

// 入参类型（可选；挂为智能体工具时生成参数 schema 用，画布调试运行不区分类型）
const INPUT_TYPES = [
  { label: '字符串', value: 'string' },
  { label: '数字', value: 'number' },
  { label: '布尔', value: 'boolean' }
]
const kbOptions = ref([])
const agentOptions = ref([])
const branchPick = ref(false)
const pendingConn = ref(null)
const pendingBranch = ref('')
const savedDsl = ref('')        // 上次保存的 DSL 文本（脏检测）
const publishedVersion = ref(null)  // M4：当前发布版本号（null=未发布）

const selected = computed(() => (selectedId.value && findNode(selectedId.value)) || null)
const hasStart = computed(() => nodes.value.some(n => n.data.nodeType === 'start'))
const startInputs = computed(() => {
  const s = nodes.value.find(n => n.data.nodeType === 'start')
  return (s && s.data.config.inputs) || []
})
const nodeTrace = computed(() => {
  if (!selectedId.value || !runResult.value) return null
  const list = runResult.value.traces.filter(t => t.nodeId === selectedId.value)
  return list.length ? list[list.length - 1] : null
})
const pendingBranchOptions = computed(() => {
  const c = pendingConn.value
  if (!c) return []
  const node = findNode(c.source)
  const declared = (node && node.data.config.branches) || []
  const wired = new Set(edges.value.filter(e => e.source === c.source).map(e => e.data && e.data.branch))
  return declared.map(b => ({ key: b.key, used: wired.has(b.key) }))
})
const pendingNodeLabel = computed(() => {
  const c = pendingConn.value
  const node = c && findNode(c.source)
  return node ? node.data.label : ''
})

/** 抽屉说明卡的输出/入参键：start 动态取入参声明，其余取类型注册表 */
const briefOut = computed(() => {
  if (!selected.value) return []
  const t = selected.value.data.nodeType
  if (t === 'start') return (((editConfig.value || {}).inputs) || []).map(i => i && i.key).filter(Boolean)
  return TYPE_META[t]?.out || []
})

// ---------- M4+：变量引用选择器（上游节点 id + 输出键，选了就插进输入框，不用手打 {{}}） ----------

/** 引用选择器的分组选项：按上游节点分组，叶子 = {{nodeId.key}} */
const refGroups = computed(() => {
  if (!selectedId.value) return []
  const groups = []
  for (const nid of upstreamOf(edges.value, selectedId.value)) {
    const node = findNode(nid)
    if (!node) continue
    const t = node.data.nodeType
    let keys = []
    if (t === 'start') {
      keys = (((node.data.config || {}).inputs) || []).map(i => i && i.key).filter(Boolean)
    } else {
      keys = OUTPUT_KEYS[t] || []
    }
    if (!keys.length) continue
    groups.push({
      label: `${TYPE_META[t]?.label || t} · ${nid}`,
      options: keys.map(k => ({ value: `{{${nid}.${k}}}`, label: k }))
    })
  }
  return groups
})

/** 把选中的引用追加到指定字段（已有内容则换行后续写；检索词这类短字段直接空格续写） */
function insertRef(field, refText, sep = ' ') {
  if (!refText) return
  const cur = editConfig.value[field] || ''
  editConfig.value[field] = cur.trimEnd() ? cur.trimEnd() + sep + refText : refText
  dirty.value = true
}

// ---------- DSL ↔ 画布（纯变换在 flow/flowMeta.js） ----------
function loadGraph(dsl) {
  nodes.value = nodesOfDsl(dsl)
  edges.value = edgesOfDsl(dsl)
}

function toDsl() {
  return dslOfGraph(nodes.value, edges.value)
}

// ---------- 节点增删 ----------
const nextNum = ref(1)

function genId(nodeType) {
  let id
  do { id = `${nodeType}_${nextNum.value++}` } while (findNode(id))
  return id
}

function addNodeAt(nodeType, at) {
  if (nodeType === 'start' && hasStart.value) { message.info('开始节点只能有一个'); return }
  const pos = at || waterfallPos(nodes.value)
  const id = genId(nodeType)
  nodes.value.push({
    id, type: 'wf', position: pos,
    data: { nodeType, label: TYPE_META[nodeType].label, config: blankConfig(nodeType), run: null }
  })
  dirty.value = true
  return id
}

const onDragStart = (e, nodeType) => e.dataTransfer.setData('application/wf-type', nodeType)

function onDrop(e) {
  const nodeType = e.dataTransfer.getData('application/wf-type')
  if (!nodeType) return
  const p = screenToFlowCoordinate({ x: e.clientX, y: e.clientY })
  addNodeAt(nodeType, { x: p.x - 60, y: p.y - 20 })
}

// ---------- 右键菜单（节点 / 连线 / 画布空白） ----------
const ctxMenu = reactive({ open: false, x: 0, y: 0, kind: 'pane', nodeId: '', edgeId: '' })
const ctxMenuEl = ref(null)
const nodeClipboard = ref(null)   // 复制的节点 { nodeType, config }
const ctxNodeIsStart = computed(() => findNode(ctxMenu.nodeId)?.data.nodeType === 'start')

function openCtxMenu(kind, x, y, ids = {}) {
  ctxMenu.open = true
  ctxMenu.kind = kind
  ctxMenu.nodeId = ids.nodeId || ''
  ctxMenu.edgeId = ids.edgeId || ''
  ctxMenu.x = x
  ctxMenu.y = y
  nextTick(clampCtxMenu)   // 渲染后按实际尺寸收进视口
}

function clampCtxMenu() {
  const el = ctxMenuEl.value
  if (!el) return
  const r = el.getBoundingClientRect()
  // 画布菜单的「添加节点」有二级飞出（~150px），右侧多预留一份
  const reserve = ctxMenu.kind === 'pane' ? 160 : 12
  ctxMenu.x = Math.max(8, Math.min(ctxMenu.x, window.innerWidth - r.width - reserve - 8))
  ctxMenu.y = Math.max(8, Math.min(ctxMenu.y, window.innerHeight - r.height - 8))
}

function closeCtxMenu() {
  ctxMenu.open = false
}

// vue-flow 的 node/edge contextmenu 不阻断冒泡，pane 会再发一次——stopPropagation 防菜单被画布项覆盖
function onNodeContextMenu({ event, node }) {
  event.preventDefault()
  event.stopPropagation()
  openCtxMenu('node', event.clientX, event.clientY, { nodeId: node.id })
}

function onEdgeContextMenu({ event, edge }) {
  event.preventDefault()
  event.stopPropagation()
  openCtxMenu('edge', event.clientX, event.clientY, { edgeId: edge.id })
}

function onPaneContextMenu(event) {
  event.preventDefault()
  openCtxMenu('pane', event.clientX, event.clientY)
}

// 菜单打开期间：点外部 / Esc / 窗口缩放即关
watch(() => ctxMenu.open, open => {
  if (open) {
    window.addEventListener('mousedown', onGlobalMousedown, true)
    window.addEventListener('keydown', onCtxKeydown, true)
    window.addEventListener('resize', closeCtxMenu)
  } else {
    window.removeEventListener('mousedown', onGlobalMousedown, true)
    window.removeEventListener('keydown', onCtxKeydown, true)
    window.removeEventListener('resize', closeCtxMenu)
  }
})

function onGlobalMousedown(e) {
  if (ctxMenuEl.value && !ctxMenuEl.value.contains(e.target)) closeCtxMenu()
}

function onCtxKeydown(e) {
  if (e.key === 'Escape') closeCtxMenu()
}

onBeforeUnmount(closeCtxMenu)   // 卸载时置 open=false，watcher 即刻摘掉全局监听

function ctxOpenProps() {
  const id = ctxMenu.nodeId
  closeCtxMenu()
  selectNode(id)
  drawerTab.value = 'config'
  drawer.value = true
}

function ctxCopyNode() {
  const node = findNode(ctxMenu.nodeId)
  if (!node) return
  if (node.data.nodeType === 'start') { message.info('开始节点只能有一个'); return }
  nodeClipboard.value = { nodeType: node.data.nodeType, config: JSON.parse(JSON.stringify(node.data.config || {})) }
  pasteNode(nodeClipboard.value, node.position.x + 40, node.position.y + 40)
  closeCtxMenu()
}

function pasteNode(src, x, y) {
  const id = genId(src.nodeType)
  nodes.value.push({
    id, type: 'wf', position: { x, y },
    data: { nodeType: src.nodeType, label: TYPE_META[src.nodeType].label, config: JSON.parse(JSON.stringify(src.config || {})), run: null }
  })
  dirty.value = true
  return id
}

function ctxPaste() {
  const src = nodeClipboard.value
  if (!src) return
  const p = screenToFlowCoordinate({ x: ctxMenu.x, y: ctxMenu.y })
  pasteNode(src, p.x - 60, p.y - 20)
  closeCtxMenu()
}

function ctxDeleteNode() {
  const id = ctxMenu.nodeId
  closeCtxMenu()
  nodes.value = nodes.value.filter(n => n.id !== id)
  edges.value = edges.value.filter(e => e.source !== id && e.target !== id)
  if (selectedId.value === id) closeDrawer()
  dirty.value = true
}

function ctxDeleteEdge() {
  const id = ctxMenu.edgeId
  closeCtxMenu()
  edges.value = edges.value.filter(e => e.id !== id)
  dirty.value = true
}

function ctxAddNode(nodeType) {
  const p = screenToFlowCoordinate({ x: ctxMenu.x, y: ctxMenu.y })
  addNodeAt(nodeType, { x: p.x - 60, y: p.y - 20 })
  closeCtxMenu()
}

function ctxSelectAll() {
  addSelectedNodes(nodes.value)
  closeCtxMenu()
}

function ctxFitView() { closeCtxMenu(); fitView({ padding: 0.2, duration: 200 }) }
function ctxZoomIn() { closeCtxMenu(); zoomIn({ duration: 200 }) }
function ctxZoomOut() { closeCtxMenu(); zoomOut({ duration: 200 }) }
function ctxResetZoom() { closeCtxMenu(); zoomTo(1, { duration: 200 }) }

// Delete/Backspace 键删节点/连线走 vue-flow 内部删除，不经过上面的右键处理——
// 从 change 流里认出 remove 补脏标记（否则删完仍显示「已保存」，一刷新改动全丢）
function onNodesChange(changes) {
  if (changes.some(c => c.type === 'remove')) dirty.value = true
}

function onEdgesChange(changes) {
  if (changes.some(c => c.type === 'remove')) dirty.value = true
}

// ---------- 连线校验 ----------
function createsCycle(source, target) {
  // 加边 source→target 成环 ⇔ target 已可达 source（沿现有边 DFS）
  const adj = new Map()
  for (const e of edges.value) {
    if (!adj.has(e.source)) adj.set(e.source, [])
    adj.get(e.source).push(e.target)
  }
  const seen = new Set([target])
  const stack = [target]
  while (stack.length) {
    const cur = stack.pop()
    if (cur === source) return true
    for (const next of adj.get(cur) || []) if (!seen.has(next)) { seen.add(next); stack.push(next) }
  }
  return false
}

function onConnect(conn) {
  const { source, target } = conn
  if (!source || !target || source === target) return
  const src = findNode(source)
  const dst = findNode(target)
  if (!src || !dst) return
  if (dst.data.nodeType === 'start') { message.warning('开始节点不能作为连线的终点'); return }
  if (src.data.nodeType === 'end') { message.warning('结束节点不能作为连线的起点'); return }
  if (src.data.nodeType === 'condition') {
    if (!src.data.config.branches?.length) { message.warning('先在属性里为条件节点声明分支'); return }
    const wired = new Set(edges.value.filter(e => e.source === source).map(e => e.data && e.data.branch))
    if (src.data.config.branches.every(b => wired.has(b.key))) { message.warning('该条件节点所有分支都已连线'); return }
    pendingConn.value = { ...conn }
    pendingBranch.value = ''
    branchPick.value = true
    return
  }
  if (createsCycle(source, target)) { message.warning('不能成环（循环节点开放前不允许回跳）'); return }
  addEdges([{ ...conn, id: `e_${source}_${Date.now()}`, markerEnd: MarkerType.ArrowClosed, data: {} }])
  dirty.value = true
}

function confirmBranch() {
  const c = pendingConn.value
  if (!c) return
  if (!pendingBranch.value) { message.warning('请选择分支'); return }
  branchPick.value = false
  addEdges([{
    ...c, id: `e_${c.source}_${pendingBranch.value}_${Date.now()}`,
    label: pendingBranch.value, markerEnd: MarkerType.ArrowClosed,
    data: { branch: pendingBranch.value }
  }])
  pendingConn.value = null
  dirty.value = true
}

// ---------- 属性抽屉 ----------
function selectNode(id) {
  const node = findNode(id)
  if (!node) return
  selectedId.value = id
  // editConfig 同步跟随选中节点——否则程序化聚焦后切到属性页点「应用」会把旧配置写进新节点。
  // temperature 已退役（采样参数默认不下发）：存量 DSL 里的旧键读取时丢掉，不再回写。
  const cfg = JSON.parse(JSON.stringify(node.data.config || blankConfig(node.data.nodeType)))
  delete cfg.temperature
  editConfig.value = cfg
}

function onNodeClick({ node }) {
  selectNode(node.id)
  drawerTab.value = nodeTrace.value ? 'run' : 'config'
  drawer.value = true
}

function closeDrawer() {
  drawer.value = false
  selectedId.value = ''
}

function applyConfig() {
  const node = selected.value
  if (!node) return
  // 轻量前端校验（完整校验在保存时走后端 dry-run）：按类型查表，命中即提示
  const bad = validateNodeConfig(node.data.nodeType, editConfig.value)
  if (bad) { message.warning(bad); return }
  updateNodeData(node.id, { config: JSON.parse(JSON.stringify(editConfig.value)) })
  // 路由类分支键变更后，悬空的出边摘除（连线时重新选分支）
  if (['condition', 'loop'].includes(node.data.nodeType)) {
    const dangling = danglingBranchEdges(edges.value, node.id, editConfig.value.branches)
    if (dangling.length) removeEdges(dangling)
  }
  dirty.value = true
  message.success('已应用到画布')
}

function removeBranch(i) {
  editConfig.value.branches.splice(i, 1)
}

// ---------- 校验 / 保存 ----------
async function doValidate() {
  busy.value = true
  try {
    const r = await validateWorkflowDsl(JSON.stringify(toDsl()))
    const d = r.data || {}
    if (d.errors?.length) {
      Modal.warning({ title: `校验未通过（${d.errors.length} 项）`, content: d.errors.join('；'), width: 560 })
    } else if (d.compiled) {
      message.success('校验通过，图可编译')
    } else {
      message.warning('结构通过，但编译未过：' + (d.compileError || '未知原因'))
    }
  } catch (e) {
    message.error('校验失败：' + (e.message || ''))
  } finally {
    busy.value = false
  }
}

async function doSave() {
  if (props.readonly) { message.warning('只读工作流不可保存'); return }
  if (!name.value.trim()) { message.warning('请先填写工作流名称'); return }
  busy.value = true
  try {
    const dslText = JSON.stringify(toDsl())
    const v = await validateWorkflowDsl(dslText)
    const d = v.data || {}
    if (d.errors?.length) {
      Modal.warning({ title: `保存被拦下：校验未通过（${d.errors.length} 项）`, content: d.errors.join('；'), width: 560 })
      return
    }
    if (!d.compiled) {
      message.warning('结构通过但编译未过（' + (d.compileError || '未知') + '）；仍可保存，运行时会再校')
    }
    if (workflowId.value) {
      await updateWorkflow(workflowId.value, {
        name: name.value.trim(), dsl: dslText, projectId: projectId.value || ''
      })
    } else {
      const r = await createWorkflow({
        name: name.value.trim(), dsl: dslText, projectId: projectId.value || ''
      })
      workflowId.value = r.data.id
    }
    savedDsl.value = dslText
    dirty.value = false
    message.success('已保存')
    emit('saved')
  } catch (e) {
    message.error('保存失败：' + (e.message || ''))
  } finally {
    busy.value = false
  }
}

// ---------- M4：发布（把当前草稿冻结成一个版本） ----------
/**
 * 发布前必须先保存：发布的是库里的草稿 DSL，不是画布内存里的图——
 * 有未保存改动就直接拦下（否则"我发布了但跑的不是我看到的图"）。
 */
async function doPublish() {
  if (props.readonly) { message.warning('只读工作流不可发布'); return }
  if (!workflowId.value) { message.warning('请先保存工作流，再发布'); return }
  if (dirty.value) { message.warning('有未保存改动：请先保存，再发布'); return }
  busy.value = true
  try {
    const r = await publishWorkflow(workflowId.value, '')
    const d = r.data || {}
    publishedVersion.value = d.version
    message.success(`已发布 v${d.version}`)
    emit('saved')
  } catch (e) {
    message.error('发布失败：' + (e.message || ''))
  } finally {
    busy.value = false
  }
}

// ---------- 运行（逻辑在 flow/useFlowRun.js） ----------
const {
  runModal, runInputs, runResult, approvalInfo, historyModal, historyLoading, history,
  openRun, closeRunModal, doRun, doCancelQueued, doApprove,
  showHistory, openRunDetail, closeHistory, closeStream
} = useFlowRun({ workflowId, nodes, startInputs, busy, drawer, drawerTab, selectNode, findNode, updateNodeData })

// ---------- 加载 ----------
async function load() {
  // 市场详情：直接渲染传入的 DSL 快照（不落库、不拉取、不显示工具栏）
  if (props.dsl && props.dsl.trim()) {
    const snapshot = safeParse(props.dsl) || { nodes: [], edges: [] }
    loadGraph(snapshot)
    savedDsl.value = props.dsl
    dirty.value = false
    nextTick(() => fitView({ padding: 0.2 }))
    return
  }
  if (!workflowId.value) {
    // 新建画布：默认 start→end 骨架（入参 question / 出参 answer），开箱即改
    name.value = ''
    nodes.value = [
      { id: 'start', type: 'wf', position: { x: 80, y: 160 }, data: { nodeType: 'start', label: TYPE_META.start.label, config: blankConfig('start'), run: null } },
      { id: 'end', type: 'wf', position: { x: 420, y: 160 }, data: { nodeType: 'end', label: TYPE_META.end.label, config: blankConfig('end'), run: null } }
    ]
    edges.value = [{ id: 'e_start_end', source: 'start', target: 'end', markerEnd: MarkerType.ArrowClosed, data: {} }]
    dirty.value = true   // 新建画布尚未落库，如实显示「有未保存改动」
    nextTick(() => fitView({ padding: 0.2 }))
    return
  }
  busy.value = true
  try {
    const r = await getWorkflow(workflowId.value)
    const row = r.data || {}
    name.value = row.name || ''
    projectId.value = row.projectId || ''
    publishedVersion.value = row.publishedVersion == null ? null : row.publishedVersion
    const dsl = safeParse(row.dsl) || { nodes: [], edges: [] }
    loadGraph(dsl)
    savedDsl.value = row.dsl || ''
    dirty.value = false
    nextTick(() => fitView({ padding: 0.2 }))
  } catch (e) {
    message.error('工作流加载失败：' + (e.message || ''))
  } finally {
    busy.value = false
  }
}

loadKnowledgeBases()
async function loadKnowledgeBases() {
  try {
    const r = await listKnowledgeBases()
    kbOptions.value = ((r.data || [])).map(k => ({ value: k.id, label: k.name || k.id }))
  } catch (e) { /* 检索节点库列表拿不到就留空（不影响其他功能） */ }
}

// ==================== 「留空跟随全局」点名 ====================
/** 节点没填时后端实际兜的数（/workflow/config-defaults，登录用户可读）；空=没拿到，只说跟随全局不编数 */
const wfDefaults = ref({})
loadWorkflowDefaults()
async function loadWorkflowDefaults() {
  try {
    const r = await getWorkflowConfigDefaults()
    if (r && r.success && r.data) wfDefaults.value = r.data
  } catch (e) { /* 拿不到就退回不点名，画布其余功能照常 */ }
}
/** 拼成「跟随全局（X）」；拿不到值就只留前半句 */
const withGlobal = (prefix, key, suffix) => {
  const v = String(wfDefaults.value?.[key] ?? '').trim()
  return v ? `${prefix}（${v}${suffix || ''}）` : prefix
}
const minScorePh = computed(() => withGlobal('留空跟随全局', 'retrieval.minContextScore', '；0 = 不过滤'))

loadAgents()
async function loadAgents() {
  try {
    const r = await listAvailableAgents()
    agentOptions.value = ((r.data || [])).map(a => ({
      value: a.id || a.agentId,
      label: a.name || a.id || a.agentId
    })).filter(o => o.value)
  } catch (e) { /* 拿不到就留空：子智能体节点无候选（不影响其他功能） */ }
}

// ---------- 第 3 期：技能 / MCP 选项与凭据管理 ----------
const skillOptions = ref([])
const mcpServers = ref([])
const mcpServerOptions = computed(() => mcpServers.value
  .filter(s => s.enabled !== false)
  .map(s => ({ value: s.name, label: s.name + (s.state && s.state !== 'connected' ? `（${s.state}）` : '') })))
const mcpToolOptions = computed(() => {
  const s = mcpServers.value.find(x => x.name === editConfig.value.server)
  return ((s && s.tools) || []).map(t => ({ value: t.name, label: t.name + (t.description ? ` — ${String(t.description).slice(0, 40)}` : '') }))
})

/** 技能候选（个人资产：内置 + 本人自建，不含已停用）；只取一次，节点表单按需展示 */
async function loadSkillOptions () {
  if (skillOptions.value.length) return
  try {
    const r = await listAvailableSkills()
    skillOptions.value = ((r && r.data) || []).map(s => ({ value: s.ref || s.name, label: s.name + (s.description ? ` — ${String(s.description).slice(0, 30)}` : '') }))
  } catch (e) { /* 下拉加载失败不阻断编辑 */ }
}

/** MCP 服务清单（只读本地已知状态，不做在线校验——避免被远程 MCP 握手延迟拖住画布） */
async function loadMcpServers () {
  if (mcpServers.value.length) return
  try {
    // withTools=true：只补工具清单、不做在线状态校验——mcp 节点的工具下拉要列该服务下的工具，
    // 纯本地档 tools 恒为空会让下拉选不出东西（服务能选、工具为空）；又不能走 verifyOnline，
    // 那是给 MCP 管理页看「此刻真实状态」用的，代价是打开抽屉就同步等远程握手
    const r = await getMcpStatus(false, false, true)
    mcpServers.value = (r && r.data && r.data.servers) || []
  } catch (e) { /* 同上 */ }
}

/** 换服务时清掉已选工具（工具清单随服务变） */
function onMcpServerChange () { editConfig.value.tool = '' }

watch(() => selected.value?.data?.nodeType, t => {
  if (t === 'skill') loadSkillOptions()
  if (t === 'mcp') loadMcpServers()
  if (t === 'http') loadCredentials()   // 请求头旁要列可插入的凭据名
})

// ---- 凭据管理（值加密落库、出参脱敏；明文只在运行时解密） ----
const credModal = ref(false)
const credLoading = ref(false)
const credSaving = ref(false)
const credentials = ref([])
const credentialNames = ref([])
const credForm = ref({ id: '', name: '', value: '', remark: '' })

const loadCredentials = async () => {
  credLoading.value = true
  try {
    const r = await listCredentials()
    credentials.value = (r && r.data) || []
    credentialNames.value = credentials.value.map(c => c.name)
  } catch (e) {
    message.error('凭据加载失败：' + (e.message || ''))
  } finally {
    credLoading.value = false
  }
}

const openCredentials = () => { credModal.value = true; loadCredentials() }
const resetCredForm = () => { credForm.value = { id: '', name: '', value: '', remark: '' } }
const editCredential = c => { credForm.value = { id: c.id, name: c.name, value: '', remark: c.remark || '' } }

const saveCredential = async () => {
  const f = credForm.value
  if (!String(f.name || '').trim()) { message.warning('请填写凭据名称'); return }
  if (!f.id && !String(f.value || '').trim()) { message.warning('请填写凭据值'); return }
  credSaving.value = true
  try {
    const body = { name: f.name, value: f.value, remark: f.remark }
    const r = f.id ? await updateCredential(f.id, body) : await createCredential(body)
    if (r && r.success) {
      message.success(f.id ? '凭据已保存' : '凭据已添加')
      resetCredForm()
      await loadCredentials()
    } else {
      message.error((r && r.msg) || '保存失败')
    }
  } catch (e) {
    message.error('保存失败：' + (e.message || ''))
  } finally {
    credSaving.value = false
  }
}

const removeCredential = c => {
  Modal.confirm({
    title: `删除凭据「${c.name}」？`,
    content: '引用它的工作流节点在下次运行时会直接报错（提示未配置该凭据）。',
    okText: '删除', okType: 'danger', cancelText: '取消',
    onOk: async () => {
      try {
        await deleteCredential(c.id)
        message.success('已删除')
        if (credForm.value.id === c.id) resetCredForm()
        await loadCredentials()
      } catch (e) {
        message.error('删除失败：' + (e.message || ''))
      }
    }
  })
}

/** 把 {{credential:名称}} 追加到某条请求头的值里 */
const insertCredential = (idx, credName) => {
  const rows = editConfig.value.headers || []
  if (!rows[idx]) return
  const cur = String(rows[idx].value || '')
  rows[idx].value = cur ? cur + `{{credential:${credName}}}` : `{{credential:${credName}}}`
}

const fmtTime = t => fmtClock(t, 19)


// ==================== 子视图上下文（抽屉 / 弹窗） ====================
const closeBranchPick = () => { pendingConn.value = null }
const pageCtx = {
  // 抽屉
  drawer, drawerTab, selected, editConfig, busy, colorOf, tint, TYPE_META,
  briefOut, refGroups, insertRef, INPUT_TYPES, kbOptions, agentOptions,
  skillOptions, mcpServerOptions, mcpToolOptions, onMcpServerChange,
  minScorePh, removeBranch, applyConfig, closeDrawer,
  nodeTrace, runResult, approvalInfo, doApprove, doCancelQueued,
  fmtTime, fmtMs, traceTagColor, traceTagText,
  insertCredential, openCredentials,
  // 抽屉模板要把「字面量大括号」拼进提示文字，并按只读开关隐藏「应用到画布」
  LBB, RBB, readonly: computed(() => props.readonly),
  // 弹窗与右键菜单
  credModal, credLoading, credSaving, credentials, credForm, credentialNames,
  editCredential, removeCredential, resetCredForm, saveCredential,
  branchPick, pendingBranch, pendingConn, pendingNodeLabel, pendingBranchOptions,
  confirmBranch, closeBranchPick,
  runModal, runInputs, startInputs, doRun, closeRunModal,
  historyModal, historyLoading, history, openRunDetail, closeHistory,
  runColor, runLabel,
  ctxMenu, ctxMenuEl, hasStart, nodeClipboard,
  ctxOpenProps, ctxCopyNode, ctxPaste, ctxDeleteNode, ctxNodeIsStart,
  ctxDeleteEdge, ctxAddNode, ctxFitView, ctxZoomIn, ctxZoomOut, ctxResetZoom, ctxSelectAll
}
provide('wfPageCtx', pageCtx)

load()
</script>

<style scoped src="./flow/FlowEditor.css"></style>
