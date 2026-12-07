<template>
      <div class="app-page-head pj-head">
  <component :is="workspaceIconOf(form.icon, true)"
             class="pj-head-ic" :style="form.color ? { color: form.color } : null" />
  <template v-if="!nameEditing">
    <h1 class="app-page-title">
      <button class="pj-title-btn" type="button" title="点击改名" @click="startRename">{{ displayName }}</button>
    </h1>
    <span v-if="isArchived" class="app-pill muted">已归档</span>
</template>
<template v-else>
  <a-input ref="nameInput" v-model:value="nameDraft" class="pj-name-input" :maxlength="60"
           placeholder="工作区名称" @press-enter="saveName" @keydown.esc="cancelRename" />
  <button class="app-btn" :disabled="savingName || !nameDraft.trim()" @click="saveName">
    {{ savingName ? '保存中…' : '保存' }}
  </button>
  <button class="app-btn ghost" @click="cancelRename">取消</button>
</template>

<a-popover v-model:open="lookOpen" trigger="click" placement="bottomLeft"
           :overlay-style="{ width: '308px' }">
  <template #content>
    <div class="pj-look">
      <div class="pj-look-title">工作区外观</div>
      <div class="pj-icons">
        <button v-for="ic in WORKSPACE_ICONS" :key="ic.name" type="button" class="pj-icon"
                :class="{ on: form.icon === ic.name }" :title="ic.label"
                @click="saveLook({ icon: ic.name })">
          <component :is="workspaceIconOf(ic.name, true)" />
        </button>
      </div>
      <div class="pj-colors">
        <button v-for="c in WORKSPACE_COLORS" :key="c" type="button" class="pj-color"
                :class="{ on: form.color === c }" :style="{ background: c }"
                :title="c" @click="saveLook({ color: c })">
          <check-outlined v-if="form.color === c" />
        </button>
      </div>
    </div>
  </template>
  <button class="pj-icon-btn" type="button" title="外观：图标与颜色">
    <bg-colors-outlined />
  </button>
</a-popover>

<div class="pj-iso-inline">
  <safety-outlined class="pj-iso-shield" />
  <span class="pj-iso-label">工作区隔离</span>
  <span class="pj-state" :class="{ on: form.memoryIsolated === 1 }">
    {{ form.memoryIsolated === 1 ? '已开启' : '未开启' }}
  </span>
  <a-tooltip title="对话不带入也不写入个人记忆（新轮次生效）">
    <question-circle-outlined class="pj-help" />
  </a-tooltip>
  <a-switch size="small" :checked="form.memoryIsolated === 1" :loading="isoSaving" @change="saveMemoryIsolated" />
</div>

<div class="pj-head-actions">
  <button v-if="inlinePreview" class="pj-icon-btn" type="button"
          :title="sideCollapsed ? '展开右侧目录' : '收起右侧目录'" @click="toggleSideCollapsed">
    <menu-unfold-outlined v-if="sideCollapsed" />
    <menu-fold-outlined v-else />
  </button>
  <button class="app-btn" :disabled="isArchived"
          :title="isArchived ? '工作区已归档，恢复后才能新建对话' : ''" @click="goChat">
    <plus-outlined /> 新建对话
  </button>
</div>
    </div>
</template>

<script setup>
// @ts-check
// 工作区页头（从 ProjectPage.vue 抽出）：图标/改名/外观弹层/隔离开关/新建对话。
// 纯展示 + 转发，状态与动作由页面 provide 的 pjPageCtx 提供。

import { inject } from 'vue'
import {
  PlusOutlined, QuestionCircleOutlined, SafetyOutlined, BgColorsOutlined,
  CheckOutlined, MenuFoldOutlined, MenuUnfoldOutlined
} from '@ant-design/icons-vue'
import { WORKSPACE_ICONS, WORKSPACE_COLORS, workspaceIconOf } from '../../utils/workspaceIcons'

const ctx = inject('pjPageCtx')
const {
  form, displayName, isArchived, nameEditing, nameDraft, nameInput, savingName, lookOpen,
  isoSaving, inlinePreview, sideCollapsed,
  startRename, saveName, cancelRename, saveLook, saveMemoryIsolated,
  toggleSideCollapsed, goChat
} = ctx
</script>

<style scoped src="./ProjectPage.css"></style>
