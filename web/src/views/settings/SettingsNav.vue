<template>
<!-- 左侧分组导航：每项带「默认可见/本组总数」，一眼看出这组被收掉了多少 -->
<nav class="set-nav">
  <span v-for="p in navPanels" :key="p.key" class="set-nav-item" :class="{ active: current === p.key }" @click="current = p.key">
    {{ groupLabel(p.key) }}
    <span class="set-nav-count">{{ (showEngine ? panelTier(p.key).total : panelTier(p.key).visible) }}/{{ panelTier(p.key).total }}</span>
  </span>
</nav>
</template>

<script setup>
import { inject } from 'vue'

// 左侧分组导航（从 SettingsPage.vue 抽出）：每项带「默认可见/本组总数」。
const {
  navPanels, current, groupLabel, showEngine, panelTier
} = inject('setPageCtx')
</script>

<style scoped src="./SettingsPage.css"></style>
