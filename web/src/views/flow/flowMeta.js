// @ts-check
// 工作流编辑器的类型注册表与纯函数（从 FlowEditor.vue 抽出）：节点类型元数据、调色板分组、
// 类型色与底衬、空白配置模板、DSL ↔ 画布两个方向的纯变换。
//
// 抽出理由：约 150 行、零响应式状态——「这个类型叫什么色」「end 出参对象怎么变行数组」
// 这类口径，与画布交互、运行轮询、抽屉表单都无关。

import { MarkerType } from '@vue-flow/core'

// color：节点/面板/抽屉统一的类型色（11 类全给色——此前只有 5 类有图标色，新加的 6 类在画布上分不出类型）
export const TYPE_META = {
  start: { label: '开始', icon: '▶', color: '#52c41a', brief: '工作流入口，声明本轮可用的入参', out: ['入参键'] },
  end: { label: '结束', icon: '■', color: '#8c8c8c', brief: '工作流出口，映射最终出参', out: [] },
  llm: { label: '模型调用', icon: '✦', color: '#7c5cff', brief: '把提示词发给模型，拿回答', out: ['answer'] },
  retrieval: { label: '知识检索', icon: '⌕', color: '#1677ff', brief: '按检索词在知识库里召回片段', out: ['chunks', 'text', 'count'] },
  condition: { label: '条件分支', icon: '⑂', color: '#fa8c16', brief: '按表达式命中分支，走不同路径', out: ['route'] },
  http: { label: 'HTTP 请求', icon: '⇄', color: '#13c2c2', brief: '调公网接口取数据（逐跳 SSRF 校验）', out: ['status', 'body', 'contentType'] },
  code: { label: '代码执行', icon: '⌨', color: '#eb2f96', brief: '在沙盒容器里跑 Python / Node', out: ['output', 'exitCode'] },
  subagent: { label: '子智能体', icon: '＠', color: '#2f54eb', brief: '委派某个智能体按它自己的配置作答', out: ['answer'] },
  approval: { label: '人工审核', icon: '✋', color: '#d4380d', brief: '挂起等人拍板，批准/拒绝各走一支', out: ['route'] },
  loop: { label: '循环', icon: '↻', color: '#d4b106', brief: '按分支回跳重跑，最多 maxLoops 轮', out: ['route', 'loopCount'] },
  template: { label: '模板转换', icon: '✎', color: '#08979c', brief: '把多路上游输出拼成一段文本', out: ['text'] },
  skill: { label: '技能', icon: '📘', color: '#c41d7f', brief: '把所选技能全文注入下游模型上下文', out: ['text', 'skills'] },
  mcp: { label: 'MCP 工具', icon: '🔌', color: '#1d39c4', brief: '调用你名下 MCP 服务里的某个工具', out: ['result', 'server', 'tool'] },
  kb_write: { label: '知识写入', icon: '⇧', color: '#389e0d', brief: '把上游文本提交进知识库（异步解析入库）', out: ['docId', 'fileName', 'status'] }
}
export const PALETTE = ['start', 'end', 'llm', 'retrieval', 'condition', 'http', 'code', 'subagent', 'approval', 'loop', 'template', 'skill', 'mcp', 'kb_write']
  .map(t => ({ type: t, ...TYPE_META[t] }))
/** 左侧节点面板分组（13 类平铺太散，按用途分组更好找） */
export const PALETTE_GROUPS = [
  { title: '流程', types: ['start', 'end'] },
  { title: '模型', types: ['llm', 'subagent'] },
  { title: '数据', types: ['retrieval', 'http', 'code', 'template', 'kb_write'] },
  { title: '控制', types: ['condition', 'approval', 'loop'] },
  { title: '生态', types: ['skill', 'mcp'] }
]
/** 类型色（未知类型回落灰） */
export const colorOf = t => (TYPE_META[t]?.color) || '#8c8c8c'
/** #rrggbb → rgba(...)（图标底衬用，避免依赖 color-mix 的浏览器支持） */
export function tint(hex, alpha = 0.12) {
  const h = String(hex || '').replace('#', '')
  if (h.length !== 6) return 'transparent'
  const n = parseInt(h, 16)
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${alpha})`
}

/**
 * 连线默认样式：只给箭头，不给 style——style 会被 vue-flow 写成 path 上的内联样式，
 * 内联优先级高于 CSS 类，选中/悬停的加粗提色就永远赢不了它（线宽与颜色统一走 CSS）。
 */
export const EDGE_OPTIONS = { markerEnd: MarkerType.ArrowClosed }

/** 各类型节点的输出键（与引擎各节点体实际写入 state 的键一一对应；start 动态取入参声明） */
export const OUTPUT_KEYS = {
  llm: ['answer'],
  retrieval: ['chunks', 'text', 'count'],
  condition: ['route'],
  http: ['status', 'body', 'contentType'],
  code: ['output', 'exitCode'],
  subagent: ['answer'],
  approval: ['route'],
  loop: ['route', 'loopCount'],
  template: ['text'],
  skill: ['text', 'skills'],
  mcp: ['result', 'server', 'tool'],
  kb_write: ['docId', 'fileName', 'status']
}

export const BLANK_CONFIGS = {
  start: { inputs: [{ key: 'question', required: true }] },
  end: { outputs: [{ key: 'answer', value: '' }] },
  llm: { modelRef: '', prompt: '', temperature: null, timeoutSeconds: null },
  retrieval: { query: '', kbIds: [], topK: 5, minScore: null },
  condition: { branches: [{ key: 'ok', expr: '' }] },
  http: { method: 'GET', url: '', headers: [], body: '', timeoutMs: 15000 },
  code: { language: 'python', code: '', timeoutSeconds: 60 },
  subagent: { agentId: '', prompt: '', modelRef: '' },
  approval: { prompt: '', timeoutSeconds: 120, branches: [{ key: 'approve' }, { key: 'reject' }] },
  loop: { maxLoops: 5, branches: [{ key: 'retry', expr: '' }, { key: 'done', expr: '' }] },
  template: { template: '' },
  skill: { skills: [] },
  mcp: { server: '', tool: '', args: [] },
  kb_write: { kbId: '', mode: 'create', docId: '', title: '', content: '' }
}
export const blankConfig = t => JSON.parse(JSON.stringify(BLANK_CONFIGS[t] || {}))

/** DSL → 画布节点（end 出参对象 → 行数组；坐标缺失落 0） */
export function nodesOfDsl(dsl) {
  return (dsl.nodes || []).map(n => {
    const config = JSON.parse(JSON.stringify(n.config || {}))
    // 后端 end 出参存的是对象 {key:模板}；画布用行数组编辑——加载时对象 → 数组
    if (n.type === 'end' && config.outputs && !Array.isArray(config.outputs)) {
      config.outputs = Object.entries(config.outputs).map(([key, value]) => ({ key, value }))
    }
    return {
      id: n.id, type: 'wf',
      position: { x: n.position?.x ?? 0, y: n.position?.y ?? 0 },
      data: { nodeType: n.type, label: TYPE_META[n.type]?.label || n.type, config, run: null }
    }
  })
}

/** DSL → 画布连线（分支挂在 data.branch 上，同时做连线标签） */
export function edgesOfDsl(dsl) {
  return (dsl.edges || []).map((e, i) => ({
    id: `e_${e.from}_${e.branch || 'd'}_${e.to}_${i}`,
    source: e.from, target: e.to,
    label: e.branch || undefined,
    data: e.branch ? { branch: e.branch } : {},
    markerEnd: MarkerType.ArrowClosed
  }))
}

/** 画布 → DSL（end 出参行数组 → 对象，与后端 endBody 的 Map 口径一致；空键丢弃） */
export function dslOfGraph(nodes, edges) {
  return {
    version: 1,
    nodes: nodes.map(n => {
      const config = JSON.parse(JSON.stringify(n.data.config || {}))
      if (n.data.nodeType === 'end' && Array.isArray(config.outputs)) {
        const obj = {}
        for (const o of config.outputs) {
          if (o.key && o.key.trim()) obj[o.key.trim()] = o.value == null ? '' : o.value
        }
        config.outputs = obj
      }
      return {
        id: n.id, type: n.data.nodeType,
        position: { x: Math.round(n.position.x), y: Math.round(n.position.y) },
        config
      }
    }),
    edges: edges.map(e => ({
      from: e.source, to: e.target,
      ...(e.data && e.data.branch ? { branch: e.data.branch } : {})
    }))
  }
}

/** 某节点的全部上游祖先（沿入边反向 BFS；loop 回跳成环由 seen 去重兜住）。
 *  引擎按 state 取值——凡在本节点之前执行过的节点输出都引用得到，不限于直接上一跳。 */
export function upstreamOf(edges, id) {
  const parents = new Map()
  for (const e of edges) {
    if (!e.target || !e.source) continue
    if (!parents.has(e.target)) parents.set(e.target, new Set())
    parents.get(e.target).add(e.source)
  }
  const seen = new Set()
  const stack = [...(parents.get(id) || [])]
  while (stack.length) {
    const cur = stack.pop()
    if (seen.has(cur)) continue
    seen.add(cur)
    for (const p of parents.get(cur) || []) if (!seen.has(p)) stack.push(p)
  }
  return [...seen]
}

/** 瀑布位：新节点落在最右一列再往右一格 */
export function waterfallPos(nodes) {
  if (!nodes.length) return { x: 80, y: 160 }
  let last = nodes[0]
  for (const n of nodes) if (n.position.x > last.position.x) last = n
  return { x: last.position.x + 240, y: last.position.y }
}
