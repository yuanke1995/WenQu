<template>
  <!-- 批量操作栏（选择模式下贴底出现）：桌面在内容区底部，移动端贴屏幕底 -->
<div v-if="selectionMode && selectedIds.length" class="art-bulk">
<div class="art-bulk-sel">
  <a-checkbox :checked="allChecked" :indeterminate="someChecked" aria-label="全选当前结果"
              @change="toggleAll" />
  <span>已选 {{ selectedIds.length }} 项</span>
  <span class="art-bulk-size">· {{ fmtSize(selectedSize) }}</span>
</div>
<div class="art-spacer"></div>
<button type="button" class="app-btn ghost small art-bulk-select" @click="toggleAll">
  {{ allChecked ? '取消全选' : '全选' }}
</button>
<button type="button" class="app-btn ghost small art-bulk-download" :disabled="batchBusy"
        @click="downloadSelected">
  <download-outlined /> {{ batchBusy ? '打包中…' : (selectedIds.length === 1 ? '下载' : '下载 ZIP') }}
</button>
<button type="button" class="app-btn ghost small" :disabled="batchBusy" @click="askBatchMove">
  <folder-open-outlined /> <span class="art-bulk-label">移动到工作区</span>
</button>
<button type="button" class="app-btn danger small" :disabled="batchBusy" @click="askBatchDelete">
  <delete-outlined /> <span class="art-bulk-label">删除</span>
</button>
</div>
</template>

<script setup>
// 批量操作栏（选择模式下贴底出现）（从 ArtifactsPage.vue 抽出）。
// 状态经 provide('artPageCtx') 交进来——页面持有数据与动作，本组件只负责这一块的渲染。
import { inject } from 'vue'
import { CloseOutlined, DownloadOutlined, FolderOpenOutlined, DeleteOutlined } from '@ant-design/icons-vue'
import { fmtSize } from './artifactFormat'
const ctx = inject('artPageCtx')
const {
  selectionMode, selectedIds, selectedSize, allChecked, someChecked, toggleAll, batchBusy, downloadSelected, askBatchMove,
  askBatchDelete, exitSelection
} = ctx
</script>

<style scoped src="./ArtifactsPage.css"></style>
