<template>
  <section class="app-card pj-card pj-agent-card">
    <div class="pj-card-head">
      <button class="pj-card-toggle" type="button"
              :title="agentCollapsed ? '展开工作区智能体' : '收起工作区智能体'"
              @click="toggleAgentCollapsed">
        <down-outlined v-if="!agentCollapsed" />
        <right-outlined v-else />
      </button>
      <h2 class="pj-card-title">工作区智能体</h2>
      <span class="pj-mem-path">.wenqu/AGENTS.md</span>
      <span class="pj-spacer"></span>
      <button v-if="!agentCollapsed" class="app-btn" type="button" @click="openAgent">
        {{ amContent ? '编辑' : '添加' }}
      </button>
    </div>
    <div v-if="!agentCollapsed" class="pj-mem-body">
    <a-spin :spinning="amLoading">
      <div v-if="amError" class="pj-empty err">
        读取失败：{{ amError }}
        <button class="pj-text-btn" type="button" @click="loadAgent">重试</button>
      </div>
      <pre v-else-if="amContent" class="pj-mem-text">{{ amContent }}</pre>
      <div v-else class="pj-empty">还没有工作区智能体定义。写一份 AGENTS.md 告诉它这里用什么人设、守什么约定。</div>
    </a-spin>
    </div>
  </section>
</template>

<script setup>
// @ts-check
// 工作区智能体卡：展示主根 .wenqu/AGENTS.md（工作区自己的人设 / 约定），编辑走弹窗。

import { inject } from 'vue'
import { DownOutlined, RightOutlined } from '@ant-design/icons-vue'

const ctx = inject('pjPageCtx')
const {
  agentCollapsed, toggleAgentCollapsed, amContent, amLoading, amError, loadAgent, openAgent
} = ctx
</script>

<style scoped src="./ProjectPage.css"></style>
