<template>
  <!-- MCP 外部工具（个人）：连接自己登记的 MCP Server，其工具会自动注册给模型调用。
       原「系统设置 → MCP 面板」的全局 JSON 配置已废弃，服务改按用户隔离。
       页面骨架与「模型供应商」Tab 一致：标题栏（标题 + 说明 + 主操作）+ 带内边距的内容区。 -->
  <div class="app-page">
    <h1 class="app-page-title sr-only">MCP 外部工具</h1>
    <McpHead />
    <!-- 内容区是滚动容器（app-page-body 自带 16px/20px 内边距）：拆页面时漏了这层，
         卡片会直接贴页头、整页跟着滚，和供应商/技能等 Tab 的留白对不上 -->
    <div class="app-page-body">
      <McpList />
    </div>
    <McpModals />
  </div>
</template>

<script setup>
// MCP 外部工具页（2026-12 拆分）：1039 → 装配层 + 三个子视图 + 三个域模块 + 一份口径表。
// 子视图只做渲染；服务状态/批量、编辑表单、导入导出统计各自成域。
import { ref, provide } from 'vue'
import { isAdminSync } from '../utils/auth'
import McpHead from './mcp/McpHead.vue'
import McpList from './mcp/McpList.vue'
import McpModals from './mcp/McpModals.vue'
import { useMcpServers } from './mcp/useMcpServers'
import { useMcpForm } from './mcp/useMcpForm'
import { useMcpTransfer } from './mcp/useMcpTransfer'
import { stateText, stateCls, isFailed, expandable, failInfo, MAX_MCP_SERVERS } from './mcp/mcpFormat'

/** 平台行为全员提供（地址与工具名由管理员维护）：普通用户只读可用，连启停开关都不给 */
const isAdmin = isAdminSync()
const isPlatform = s => s.scope === 'platform'
const canEdit = s => !isPlatform(s) || isAdmin

/* ==================== 三个域模块 ==================== */
// 状态域先建（表单与导入导出都要用它拉刷新、查重）；表单域要用 state 的 formOpen 给导入关窗
const state = useMcpServers({ isPlatform })
const { servers, loadStatus } = state
const form = useMcpForm({ servers, loadStatus })
const transfer = useMcpTransfer({ servers, loadStatus, formOpen: form.formOpen })

/* ==================== 试调用 ==================== */
const invokeOpen = ref(false)
const invokeServer = ref(/** @type {any} */ (null))
const invokeTool = ref(/** @type {any} */ (null))
const openInvoke = (s, t) => {
  invokeServer.value = { id: s.id, name: s.name }
  invokeTool.value = { name: t.name, label: t.label }
  invokeOpen.value = true
}
const onInvoked = () => transfer.loadStats({ silent: true })

// 进页即拉状态与统计
state.loadStatus()
transfer.loadStats({ silent: true })

// ==================== 子视图上下文 ====================
// provide 不会回灌给提供者自己：本文件模板用到的名字必须本地可见。
provide('mcpCtx', {
  isPlatform, canEdit, MAX_MCP_SERVERS,
  stateText, stateCls, isFailed, expandable, failInfo,
  ...state, ...form, ...transfer,
  invokeOpen, invokeServer, invokeTool, openInvoke, onInvoked
})
</script>

<style src="./mcp/mcpGlobal.css"></style>

<style scoped src="./mcp/McpPanel.css"></style>
