<template>
  <section class="app-card pj-card pj-item-card">
    <div class="pj-card-head">
      <button class="pj-card-toggle" type="button"
              :title="itemsCollapsed ? '展开事项' : '收起事项'"
              @click="toggleItemsCollapsed">
        <down-outlined v-if="!itemsCollapsed" />
        <right-outlined v-else />
      </button>
      <h2 class="pj-card-title">事项
        <span v-if="openItems.length" class="pj-mini-pill">{{ openItems.length }}</span>
      </h2>
      <span class="pj-spacer"></span>
      <button v-if="!itemsCollapsed" class="pj-text-btn" type="button" :disabled="itemBusy"
              @click="itemAdding = !itemAdding; itemDraft = ''">
        {{ itemAdding ? '取消' : '＋ 记一条' }}
      </button>
    </div>
    <div v-if="!itemsCollapsed" class="pj-item-body">
      <div v-if="itemAdding" class="pj-item-add">
        <a-input v-model:value="itemDraft" size="small" :maxlength="200"
                 placeholder="这个工作区接下来要做什么？" @press-enter="addItem" />
        <button class="app-btn" type="button" :disabled="!itemDraft.trim() || itemBusy"
                @click="addItem">{{ itemBusy ? '添加中…' : '添加' }}</button>
      </div>
      <a-spin :spinning="itemLoading">
        <div v-if="itemError" class="pj-empty err">
          {{ itemError }}
          <button class="pj-text-btn" type="button" @click="loadItems">重试</button>
        </div>
        <div v-else-if="!items.length" class="pj-empty">
          还没有事项。把「接下来要做什么」记在这里，点「去聊」直接带进对话。
        </div>
        <div v-else class="pj-item-list">
          <div v-for="it in items" :key="it.id" class="pj-item-row"
               :class="{ done: it.status === 'done' }">
            <button class="pj-item-check" type="button"
                    :title="it.status === 'done' ? '标记未完成' : '标记完成'"
                    @click="toggleItem(it)">
              <check-outlined v-if="it.status === 'done'" />
              <span v-else class="pj-item-dot"></span>
            </button>
            <div class="pj-item-main">
              <span class="pj-item-title">{{ it.title }}</span>
              <span v-if="it.note" class="pj-item-note">{{ it.note }}</span>
            </div>
            <button v-if="it.status !== 'done'" class="pj-text-btn" type="button"
                    @click="chatItem(it)">去聊</button>
            <button class="pj-item-x" type="button" title="删除事项"
                    @click="removeItem(it)">×</button>
          </div>
        </div>
      </a-spin>
    </div>
  </section>
</template>

<script setup>
// @ts-check
// 事项清单卡（从 ProjectPage.vue 抽出）：记一条 → 去聊 → 勾掉。

import { inject } from 'vue'
import { DownOutlined, RightOutlined, CheckOutlined } from '@ant-design/icons-vue'

const ctx = inject('pjPageCtx')
const {
  itemsCollapsed, toggleItemsCollapsed, openItems, items, itemLoading, itemError,
  itemDraft, itemAdding, itemBusy, loadItems, addItem, toggleItem, removeItem, chatItem
} = ctx
</script>

<style scoped src="./ProjectPage.css"></style>
