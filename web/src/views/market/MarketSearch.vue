<template>
<div class="mk-ops">
  <a-input v-model:value="keyword" class="mk-search" size="small" allow-clear
           placeholder="搜索名称/简介/标签" @press-enter="applySearch" @change="onKeywordChange">
    <template #prefix><search-outlined class="mk-search-ic" /></template>
  </a-input>
  <a-tooltip title="刷新列表">
    <button class="app-icon-btn" aria-label="刷新市场列表" :disabled="loading" @click="refresh"><reload-outlined /></button>
  </a-tooltip>
  <!-- MCP 页签没有「我的上架」发布链路：普通用户只浏览/安装，管理员维护目录条目 -->
  <button v-if="tab !== 'mcp'" class="app-btn" @click="publishOpen = true"><cloud-upload-outlined /> 上架</button>
  <button v-else-if="isAdmin" class="app-btn" @click="openMcpModal()"><plus-outlined /> 新增 MCP 服务</button>
</div>
</template>

<script setup>
import { inject } from 'vue'
import { SearchOutlined, ReloadOutlined, CloudUploadOutlined, PlusOutlined } from '@ant-design/icons-vue'
// 搜索 + 刷新 + 上架/新增 MCP：原页头控件组，现挂在筛选行最右侧（搜索态/我安装的挂在各自行尾）。
const {
  keyword, loading, refresh, applySearch, onKeywordChange, tab, publishOpen,
  isAdmin, openMcpModal
} = inject('mkCtx')
</script>

<style scoped src="./MarketplacePage.css"></style>
