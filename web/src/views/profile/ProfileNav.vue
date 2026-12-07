<template>
    <nav ref="pfNavEl" class="pf-nav" aria-label="个人设置分类">
      <div v-for="g in navGroups" :key="g.label" class="pf-nav-group">
        <div class="pf-nav-group-title">{{ g.label }}</div>
        <button v-for="n in g.items" :key="n.key" class="pf-nav-item"
                :class="{ active: current === n.key }"
                :aria-current="current === n.key ? 'page' : null"
                @click="selectPanel(n.key)">
          <component :is="n.icon" class="pf-nav-icon" />
          <span class="pf-nav-text">{{ n.label }}</span>
        </button>
      </div>
    </nav>
</template>

<script setup>
// @ts-check
// 个人设置左侧分类导航（从 ProfilePage.vue 抽出）：窄屏变成顶部横滑条。

import { inject } from 'vue'

const ctx = inject('pfPageCtx')
const { navGroups, current, selectPanel } = ctx

</script>

<style scoped src="./ProfilePage.css"></style>
