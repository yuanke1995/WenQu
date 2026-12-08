<template>
<div class="app-page-head">
  <h1 class="app-page-title sr-only">市场</h1>
  <span class="head-hint-plain">装同事分享的技能、应用模板、工作流与 MCP 服务</span>
  <div class="head-r">
    <a-input v-model:value="keyword" class="head-search" size="small" allow-clear
             placeholder="搜索名称/简介/标签" @press-enter="applySearch" @change="onKeywordChange">
      <template #prefix><search-outlined class="head-search-ic" /></template>
    </a-input>
    <a-tooltip title="刷新列表">
      <button class="app-icon-btn" aria-label="刷新市场列表" :disabled="loading" @click="refresh"><reload-outlined /></button>
    </a-tooltip>
    <!-- MCP 页签没有「我的上架」发布链路：普通用户只浏览/安装，管理员维护目录条目 -->
    <button v-if="tab !== 'mcp'" class="app-btn" @click="publishOpen = true"><cloud-upload-outlined /> 上架</button>
    <button v-else-if="isAdmin" class="app-btn" @click="openMcpModal()"><plus-outlined /> 新增 MCP 服务</button>
  </div>
</div>
</template>

<script setup>
import { inject } from 'vue'
import { SearchOutlined, ReloadOutlined, CloudUploadOutlined, PlusOutlined } from '@ant-design/icons-vue'
// 页头（从 MarketplacePage.vue 抽出）：搜索 + 刷新 + 上架/新增 MCP。
const {
  keyword, loading, refresh, applySearch, onKeywordChange, tab, publishOpen,
  isAdmin, openMcpModal
} = inject('mkCtx')
</script>

<style scoped src="./MarketplacePage.css"></style>
