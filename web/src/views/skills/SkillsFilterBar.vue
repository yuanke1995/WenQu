<template>
<div class="sk-sticky">
<div class="filterbar">
  <div class="seg">
    <button v-for="o in STATUS_OPTIONS" :key="o.value" class="seg-item"
            :class="{ on: status === o.value }" @click="status = o.value">
      {{ o.label }} <span class="cnt" :class="{ warn: o.value === 'attention' && statusCounts.attention > 0 }">{{ statusCounts[o.value] }}</span>
    </button>
  </div>
  <button v-if="status === 'zero' || status === 'missing'" class="chip focus-chip" @click="status = 'all'">
    {{ status === 'zero' ? '零调用' : '缺描述' }} <close-outlined class="chip-x" />
  </button>
  <div class="chips">
    <button class="chip" :class="{ on: category === 'all' }" @click="category = 'all'">全部分类</button>
    <button v-for="c in categoryChips" :key="c.name" class="chip"
            :class="{ on: category === c.name }" @click="category = c.name">{{ c.name }}</button>
  </div>
  <span class="fb-sp"></span>
  <a-select v-model:value="source" size="small" class="fb-sel" :options="SOURCE_OPTIONS" />
  <a-select v-model:value="sortBy" size="small" class="fb-sel" :options="SORT_OPTIONS" />
  <button class="app-btn ghost small" @click="toggleBatchMode">
    {{ batchMode ? '退出批量' : '批量操作' }}
  </button>
</div>
</div><!-- /sk-sticky -->
</template>

<script setup>
import { inject } from 'vue'
import { CloseOutlined } from '@ant-design/icons-vue'
import { STATUS_OPTIONS, SOURCE_OPTIONS, SORT_OPTIONS } from './skillsFormat'
// 筛选行（从 SkillsPage.vue 抽出）：状态分段 + 分类 chips + 来源/排序 + 批量开关。吸顶容器也在这里。
const {
  status, statusCounts, category, categoryChips,
  source, sortBy, batchMode,
  toggleBatchMode
} = inject('skCtx')
</script>

<style scoped src="./SkillsPage.css"></style>
