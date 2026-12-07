<template>
  <section class="app-card pj-card pj-mem-card">
    <div class="pj-card-head">
      <button class="pj-card-toggle" type="button"
              :title="memCollapsed ? '展开工作区记忆' : '收起工作区记忆'"
              @click="toggleMemCollapsed">
        <down-outlined v-if="!memCollapsed" />
        <right-outlined v-else />
      </button>
      <h2 class="pj-card-title">工作区记忆</h2>
      <span class="pj-mem-path">.wenqu/MEMORY.md</span>
      <span class="pj-spacer"></span>
      <button v-if="!memCollapsed" class="app-btn" type="button" @click="openMemory">{{ wmContent ? '编辑' : '添加' }}</button>
    </div>
    <div v-if="!memCollapsed" class="pj-mem-body">
    <a-spin :spinning="wmLoading">
      <div v-if="wmError" class="pj-empty err">
        读取失败：{{ wmError }}
        <button class="pj-text-btn" type="button" @click="loadMemory">重试</button>
      </div>
      <pre v-else-if="wmContent" class="pj-mem-text">{{ wmContent }}</pre>
      <div v-else class="pj-empty">还没有工作区记忆。</div>
    </a-spin>
    </div>
  </section>
</template>

<script setup>
// @ts-check
// 工作区记忆卡（从 ProjectPage.vue 抽出）：展示 .wenqu/MEMORY.md，编辑走弹窗。

import { inject } from 'vue'
import { DownOutlined, RightOutlined } from '@ant-design/icons-vue'

const ctx = inject('pjPageCtx')
const {
  memCollapsed, toggleMemCollapsed, wmContent, wmLoading, wmError, loadMemory, openMemory
} = ctx
</script>

<style scoped src="./ProjectPage.css"></style>
