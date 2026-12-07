// @ts-check
// 工作流页的小工具（从 FlowEditor.vue 抽出）：JSON 容错解析、节点副标题、运行状态文案与色。
//
// 抽出理由：纯函数，零状态；被运行域、抽屉、历史弹窗三处共用。

export function safeParse(s) {
  if (!s) return null
  try { return JSON.parse(s) } catch (e) { return null }
}

/** 各类型的副标题构造（查表代替 switch：每类一条，加类型不必再动分支） */
const SUB_TEXT = {
  start: c => `${(c.inputs || []).length} 个入参`,
  end: c => `${(c.outputs || []).length} 个出参`,
  llm: c => (c.prompt ? String(c.prompt).slice(0, 24) : '未配置 Prompt'),
  retrieval: c => (c.query ? `检索 ${String(c.query).slice(0, 18)}` : '未配置检索词'),
  condition: c => `${(c.branches || []).length} 个分支`,
  http: c => `${c.method || 'GET'} ${String(c.url || '').slice(0, 20)}`,
  code: c => `${c.language === 'node' ? 'Node' : 'Python'} · ${c.timeoutSeconds || 60}s`,
  subagent: c => (c.agentId ? `委派 ${String(c.agentId).slice(0, 16)}` : '未选择智能体'),
  approval: c => (c.prompt ? String(c.prompt).slice(0, 20) : '等待人工确认'),
  loop: c => `最多 ${(c.maxLoops || 5)} 轮`,
  template: c => (c.template ? String(c.template).slice(0, 22) : '未配置模板'),
  skill: c => ((c.skills || []).length ? `技能 ${(c.skills || []).join('、').slice(0, 20)}` : '未选择技能'),
  mcp: c => (c.tool ? `MCP ${String(c.tool).slice(0, 20)}` : '未选择工具')
}

/** 画布节点副标题：一眼看出这个节点配了什么 */
export function subText(data) {
  const fn = SUB_TEXT[data.nodeType]
  return fn ? fn(data.config || {}) : ''
}

export const fmtMs = ms => (ms == null ? '' : ms >= 1000 ? (ms / 1000).toFixed(1) + ' s' : ms + ' ms')
export const traceTagColor = s => ({ success: 'green', failed: 'red', waiting: 'orange', retrying: 'gold' }[s] || 'red')
export const traceTagText = s => ({ success: '成功', failed: '失败', waiting: '等待审核', retrying: '重试中' }[s] || s)
export const runLabel = s => ({ queued: '排队中', running: '运行中', success: '成功', failed: '失败', timeout: '超时', waiting_approval: '待审批', retrying: '重试中' }[s] || s)
export const runColor = s => ({ queued: 'default', running: 'processing', success: 'green', failed: 'red', timeout: 'orange', waiting_approval: 'orange' }[s] || 'default')
