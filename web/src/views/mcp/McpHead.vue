<template>
<div class="app-page-head">
  <!-- 页名与 Tab 名重复，标题仅保留给读屏器（sr-only），视觉上从统计起头 -->
  <h1 class="app-page-title sr-only">MCP 外部工具</h1>
  <span class="head-count">
    共 <b>{{ servers.length }}</b> 个服务 · 已连接 <b>{{ connectedCount }}</b>
    <span v-if="checkedAt" class="head-dim">· 更新于 {{ checkedAt }}</span>
  </span>
  <span class="head-divider"></span>
  <button class="head-stats" type="button" title="查看近 7 天调用明细" @click="openStats">{{ statsSummary }}</button>
  <!-- 页头右侧一组（对齐智能体 Tab）：搜索 + 刷新 + 重连 + 添加 + 批量区（分隔线独立成区） -->
  <div class="head-r">
    <a-input v-model:value="keyword" class="head-search" size="small" allow-clear placeholder="搜索名称或地址">
      <template #prefix><search-outlined class="head-search-ic" /></template>
    </a-input>
    <a-tooltip title="刷新列表与连接状态（未连上的服务会重试连接）">
      <button class="app-icon-btn" aria-label="刷新列表与连接状态" :disabled="loading" @click="loadStatus(true)"><reload-outlined /></button>
    </a-tooltip>
    <button class="app-btn ghost small" :disabled="reloading" @click="doReload">
      {{ reloading ? '重连中…' : '全部重连' }}
    </button>
    <button class="app-btn ghost small" :disabled="!servers.length" @click="doExport">
      <download-outlined /> 导出
    </button>
    <button class="app-btn" @click="openAdd">
      <plus-outlined /> 添加服务
    </button>
    <!-- 批量区：默认收起，点「批量管理」进入批量模式；开关放最右：进出模式自身位置不动 -->
    <div v-if="servers.length" class="batch-group">
      <template v-if="batchMode">
        <a-checkbox :checked="allChecked" :indeterminate="someChecked" @change="toggleAll">全选</a-checkbox>
        <button class="app-btn ghost small" :disabled="!selected.length || batchBusy" @click="doBatchEnabled(true)">启用</button>
        <button class="app-btn ghost small" :disabled="!selected.length || batchBusy" @click="doBatchEnabled(false)">停用</button>
        <button class="app-btn ghost small" :disabled="!selected.length || batchBusy" @click="doBatchReconnect">重连</button>
        <button class="app-btn ghost small batch-del" :disabled="!selected.length || batchBusy" @click="doBatchDelete">删除</button>
      </template>
      <button class="app-btn ghost small" :class="{ 'batch-on': batchMode }" @click="toggleBatchMode">{{ batchMode ? '退出管理' : '批量管理' }}</button>
    </div>
  </div>
</div>
</template>

<script setup>
import { inject } from 'vue'
import { SearchOutlined, ReloadOutlined, DownloadOutlined, PlusOutlined } from '@ant-design/icons-vue'
// 页头（从 McpPanel.vue 抽出）：统计 + 搜索/刷新/重连/添加 + 批量区。
// 只做渲染；状态与批量操作在 useMcpServers。
const {
  servers, connectedCount, checkedAt, statsSummary, openStats,
  keyword, loading, loadStatus, reloading, doReload,
  doExport, openAdd, batchMode, allChecked, someChecked,
  toggleAll, selected, batchBusy, doBatchEnabled, doBatchReconnect,
  doBatchDelete, toggleBatchMode
} = inject('mcpCtx')
</script>

<style scoped src="./McpPanel.css"></style>
