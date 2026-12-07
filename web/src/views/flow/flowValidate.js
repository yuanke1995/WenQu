// @ts-check
// 节点配置的前端轻量校验（从 FlowEditor.vue 抽出）：每个类型一条，命中即返回提示文案。
//
// 抽出理由：十几个「这个字段不能空」的并列分支塞在一个函数里，圈复杂度直接顶到 47；
// 查表后加类型只加一行，applyConfig 只剩「校验 → 落到画布 → 摘悬空分支」三步。
// 完整校验仍在保存时走后端 dry-run，这里只拦明显的手误。

/** 去空白后取字符串 */
const txt = v => String(v == null ? '' : v).trim()

/** 分支键：非空 + 不重复（condition/loop 共用） */
function checkBranches(branches) {
  const keys = (branches || []).map(b => txt(b.key))
  if (keys.some(k => !k)) return '分支键不能为空'
  if (new Set(keys).size !== keys.length) return '分支键不能重复'
  return ''
}

/** MCP 参数名：非空 + 不重复 */
function checkMcpArgs(args) {
  const keys = (args || []).map(a => txt(a.key))
  if (keys.some(k => !k)) return 'MCP 参数名不能为空'
  if (new Set(keys).size !== keys.length) return 'MCP 参数名不能重复'
  return ''
}

/** 「某字段必填」的通用构造 */
const needText = (/** @type {string} */ field, /** @type {string} */ msg) =>
  (/** @type {any} */ cfg) => (txt(cfg[field]) ? '' : msg)

const CHECKS = {
  start: cfg => ((cfg.inputs || []).every(p => txt(p.key)) ? '' : '入参名不能为空'),
  condition: cfg => checkBranches(cfg.branches),
  loop: cfg => checkBranches(cfg.branches),
  llm: needText('prompt', 'Prompt 不能为空'),
  retrieval: needText('query', '检索词不能为空'),
  skill: cfg => ((cfg.skills || []).length ? '' : '请至少选择一个技能'),
  mcp: cfg => (txt(cfg.server) ? '' : '请选择 MCP 服务') || (txt(cfg.tool) ? '' : '请选择工具') || checkMcpArgs(cfg.args),
  http: needText('url', 'URL 不能为空'),
  code: needText('code', '代码不能为空'),
  subagent: cfg => (cfg.agentId ? '' : '请选择要委派的智能体') || (txt(cfg.prompt) ? '' : '指令不能为空'),
  approval: needText('prompt', '审批提示不能为空'),
  template: needText('template', '模板不能为空')
}

/**
 * 校验某类型的节点配置。
 * @param {string} nodeType
 * @param {any} cfg
 * @returns {string} 错误提示；空串表示通过
 */
export function validateNodeConfig(nodeType, cfg) {
  const fn = CHECKS[nodeType]
  return fn ? fn(cfg || {}) : ''
}

/** 分支键变更后，源节点上已不存在的分支出边（连线时须重新选分支） */
export function danglingBranchEdges(edges, nodeId, branches) {
  const keys = new Set((branches || []).map(b => b.key))
  return edges.filter(e => e.source === nodeId && e.data && e.data.branch && !keys.has(e.data.branch))
}
