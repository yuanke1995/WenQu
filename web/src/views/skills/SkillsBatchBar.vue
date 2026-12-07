<template>
<!-- 批量操作条（选择模式底部浮出） -->
<div v-if="batchMode" class="batch-bar">
  <span class="bb-n">已选 <b>{{ selected.length }}</b> 项</span>
  <button class="app-btn ghost small" :disabled="!selected.length || batching" @click="runBatch('disable')">停用</button>
  <button class="app-btn ghost small" :disabled="!selected.length || batching" @click="runBatch('enable')">启用</button>
  <a-popconfirm title="删除选中的技能？删除后不可恢复" ok-text="删除" cancel-text="取消"
                :disabled="!selected.length || batching" @confirm="runBatch('delete')">
    <button class="app-btn danger small" :disabled="!selected.length || batching">删除</button>
  </a-popconfirm>
  <button class="app-link-btn" @click="exitBatch">取消</button>
</div>
</template>

<script setup>
import { inject } from 'vue'

// 批量操作条（从 SkillsPage.vue 抽出）：选择模式底部浮出。
const {
  batchMode, selected, batching, runBatch, exitBatch
} = inject('skCtx')
</script>

<style scoped src="./SkillsPage.css"></style>
