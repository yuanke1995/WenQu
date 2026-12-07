<template>
<div v-if="graphInfo.building" class="gx-build">
  <loading-outlined spin />
  <span>存量回溯构建中 · {{ graphInfo.done || 0 }} / {{ graphInfo.total || 0 }} 个文档</span>
  <span class="gx-build-track"><i :style="{ width: buildPct + '%' }"></i></span>
  <span class="gx-build-note">可离开页面，后台完成</span>
</div>
</template>

<script setup>
import { inject } from 'vue'
import { LoadingOutlined } from '@ant-design/icons-vue'
// 存量回溯进度条（从 KnowledgeGraphModal.vue 抽出）。
const {
  graphInfo, buildPct
} = inject('kgCtx')
</script>

<style scoped src="./KnowledgeGraphModal.css"></style>
