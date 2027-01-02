// @ts-check
/**
 * AI 服务 API 层（汇总出口）
 *
 * 各资源域的实现已拆到 ./api/*（2026-12）：HTTP 内核、SSE 读流、问答、会话、知识库、
 * 工作区/执行器、工作流、MCP、智能体与技能、市场、公开分享、一轮问答内的动作、
 * 管理运维、RBAC、统计、租户、系统配置、检索评估、鉴权、供应商、个人设置、智能体评测。
 *
 * 这里只做 re-export：调用方一律 `import { xxx } from '../api'`，不感知内部分层。
 * 新增端点请加到对应域模块，而不是继续往本文件堆。
 */
// http.js / sse.js 只含内核（request / upload / 读流），原本就不对外导出，这里也不透出。
export * from './api/chat.js'
export * from './api/session.js'
export * from './api/kb.js'
export * from './api/workspace.js'
export * from './api/workflow.js'
export * from './api/mcp.js'
export * from './api/agents.js'
export * from './api/market.js'
export * from './api/share.js'
export * from './api/chatturn.js'
export * from './api/admin.js'
export * from './api/rbac.js'
export * from './api/analytics.js'
export * from './api/tenant.js'
export * from './api/ops.js'
export * from './api/adminconfig.js'
export * from './api/reveval.js'
export * from './api/auth.js'
export * from './api/provider.js'
export * from './api/personal.js'
export * from './api/agenteval.js'
export * from './api/commands.js'
export * from './api/webhook.js'
