<template>
<!-- 全局分层概览：统计带跟着「工程参数」开关的真实状态走——
     铺开时写「全部可见」，收起时才写收起多少，不能拿一份静态文案冒充当前视图 -->
<div v-if="schemaLoaded" class="tier-stat">
  <template v-if="showEngine">
    <span class="tier-stat-main"><b>{{ tierStats.total }}</b> 项全部可见</span>
    <span class="key-dim">= {{ tierStats.must }} 必需 · {{ tierStats.tuned }} 调优 · {{ tierStats.engine }} 工程参数</span>
    <span class="tier-stat-off">工程参数已铺开</span>
  </template>
  <template v-else>
    <span class="tier-stat-main"><b>{{ tierStats.visible }}</b> 项可见</span>
    <span class="key-dim">= {{ tierStats.must }} 必需 · {{ tierStats.tuned }} 调优</span>
    <span class="tier-stat-off">收起 {{ tierStats.engine }} 项工程参数<span class="key-dim">（占全部 {{ tierStats.total }} 项的 {{ tierStats.pct }}%）</span></span>
  </template>
  <span class="tier-stat-bar" aria-hidden="true">
    <i class="must" :style="{ width: tierStats.mustPct + '%' }"></i>
    <i class="tuned" :style="{ width: tierStats.tunedPct + '%' }"></i>
    <i v-if="showEngine" class="engine" :style="{ width: tierStats.enginePct + '%' }"></i>
  </span>
</div>
</template>

<script setup>
import { inject } from 'vue'

// 全局分层概览（从 SettingsPage.vue 抽出）：统计带跟着「工程参数」开关的真实状态走。
const {
  schemaLoaded, showEngine, tierStats
} = inject('setPageCtx')
</script>

<style scoped src="./SettingsPage.css"></style>
