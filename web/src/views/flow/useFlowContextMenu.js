// @ts-check
// 工作流画布右键菜单（节点 / 连线 / 画布空白），从 FlowEditor.vue 抽出。
import { computed, nextTick, onBeforeUnmount, reactive, ref, watch } from 'vue'

export function useFlowContextMenu (ctx) {
  const { findNode, selectNode, message, genId, nodes, edges, selectedId, closeDrawer, dirty,
    screenToFlowCoordinate, addSelectedNodes, fitView, zoomIn, zoomOut, zoomTo, addNodeAt,
    drawerTab, drawer, TYPE_META } = ctx

  const ctxMenu = reactive({ open: false, x: 0, y: 0, kind: 'pane', nodeId: '', edgeId: '' })
  const ctxMenuEl = ref(null)
  const nodeClipboard = ref(null)
  const ctxNodeIsStart = computed(() => findNode(ctxMenu.nodeId)?.data.nodeType === 'start')

  function openCtxMenu (kind, x, y, ids = {}) {
    ctxMenu.open = true
    ctxMenu.kind = kind
    ctxMenu.nodeId = ids.nodeId || ''
    ctxMenu.edgeId = ids.edgeId || ''
    ctxMenu.x = x
    ctxMenu.y = y
    nextTick(clampCtxMenu)
  }

  function clampCtxMenu () {
    const el = ctxMenuEl.value
    if (!el) return
    const r = el.getBoundingClientRect()
    const reserve = ctxMenu.kind === 'pane' ? 160 : 12
    ctxMenu.x = Math.max(8, Math.min(ctxMenu.x, window.innerWidth - r.width - reserve - 8))
    ctxMenu.y = Math.max(8, Math.min(ctxMenu.y, window.innerHeight - r.height - 8))
  }

  function closeCtxMenu () { ctxMenu.open = false }

  function onNodeContextMenu ({ event, node }) {
    event.preventDefault()
    event.stopPropagation()
    openCtxMenu('node', event.clientX, event.clientY, { nodeId: node.id })
  }

  function onEdgeContextMenu ({ event, edge }) {
    event.preventDefault()
    event.stopPropagation()
    openCtxMenu('edge', event.clientX, event.clientY, { edgeId: edge.id })
  }

  function onPaneContextMenu (event) {
    event.preventDefault()
    openCtxMenu('pane', event.clientX, event.clientY)
  }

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

  function onGlobalMousedown (e) {
    if (ctxMenuEl.value && !ctxMenuEl.value.contains(e.target)) closeCtxMenu()
  }

  function onCtxKeydown (e) {
    if (e.key === 'Escape') closeCtxMenu()
  }

  onBeforeUnmount(closeCtxMenu)

  function ctxOpenProps () {
    const id = ctxMenu.nodeId
    closeCtxMenu()
    selectNode(id)
    drawerTab.value = 'config'
    drawer.value = true
  }

  function ctxCopyNode () {
    const node = findNode(ctxMenu.nodeId)
    if (!node) return
    if (node.data.nodeType === 'start') { message.info('开始节点只能有一个'); return }
    nodeClipboard.value = { nodeType: node.data.nodeType, config: JSON.parse(JSON.stringify(node.data.config || {})) }
    pasteNode(nodeClipboard.value, node.position.x + 40, node.position.y + 40)
    closeCtxMenu()
  }

  function pasteNode (src, x, y) {
    const id = genId(src.nodeType)
    nodes.value.push({
      id, type: 'wf', position: { x, y },
      data: { nodeType: src.nodeType, label: TYPE_META[src.nodeType].label,
        config: JSON.parse(JSON.stringify(src.config || {})), run: null }
    })
    dirty.value = true
    return id
  }

  function ctxPaste () {
    const src = nodeClipboard.value
    if (!src) return
    const p = screenToFlowCoordinate({ x: ctxMenu.x, y: ctxMenu.y })
    pasteNode(src, p.x - 60, p.y - 20)
    closeCtxMenu()
  }

  function ctxDeleteNode () {
    const id = ctxMenu.nodeId
    closeCtxMenu()
    nodes.value = nodes.value.filter(n => n.id !== id)
    edges.value = edges.value.filter(e => e.source !== id && e.target !== id)
    if (selectedId.value === id) closeDrawer()
    dirty.value = true
  }

  function ctxDeleteEdge () {
    const id = ctxMenu.edgeId
    closeCtxMenu()
    edges.value = edges.value.filter(e => e.id !== id)
    dirty.value = true
  }

  function ctxAddNode (nodeType) {
    const p = screenToFlowCoordinate({ x: ctxMenu.x, y: ctxMenu.y })
    addNodeAt(nodeType, { x: p.x - 60, y: p.y - 20 })
    closeCtxMenu()
  }

  function ctxSelectAll () {
    addSelectedNodes(nodes.value)
    closeCtxMenu()
  }

  function ctxFitView () { closeCtxMenu(); fitView({ padding: 0.2, duration: 200 }) }
  function ctxZoomIn () { closeCtxMenu(); zoomIn({ duration: 200 }) }
  function ctxZoomOut () { closeCtxMenu(); zoomOut({ duration: 200 }) }
  function ctxResetZoom () { closeCtxMenu(); zoomTo(1, { duration: 200 }) }

  function onNodesChange (changes) {
    if (changes.some(c => c.type === 'remove')) dirty.value = true
  }

  function onEdgesChange (changes) {
    if (changes.some(c => c.type === 'remove')) dirty.value = true
  }

  return {
    ctxMenu, ctxMenuEl, ctxNodeIsStart, nodeClipboard, openCtxMenu, closeCtxMenu,
    onNodeContextMenu, onEdgeContextMenu, onPaneContextMenu,
    ctxOpenProps, ctxCopyNode, ctxPaste, ctxDeleteNode, ctxDeleteEdge, ctxAddNode,
    ctxSelectAll, ctxFitView, ctxZoomIn, ctxZoomOut, ctxResetZoom,
    onNodesChange, onEdgesChange,
  }
}
