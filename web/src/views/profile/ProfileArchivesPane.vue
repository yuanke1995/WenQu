<template>
    <div class="app-card pf-card">
      <div class="pf-panel-head">
        <h2 class="app-card-title">归档管理</h2>
        <p class="pf-panel-sub">归档的会话不再显示在会话列表</p>
      </div>

      <div class="pf-grp">
        <div class="pf-grp-head">
          <h3 class="pf-grp-title">自动归档</h3>
        </div>
        <div class="pf-grp-body">
          <div class="pf-row">
            <a-switch :checked="autoOn" :loading="autoSaving" @change="saveAutoOn" />
            <span>归档不活跃的会话</span>
            <a-select v-if="autoOn" :value="autoDays" :options="ARCHIVE_DAYS_OPTIONS"
                      class="pf-ctl pf-ctl-sm" style="width: 110px"
                      :disabled="autoSaving" @change="saveAutoDays" />
          </div>
          <p class="pf-grp-hint">{{ autoHint }}</p>
        </div>
      </div>

      <div class="pf-grp">
        <div class="pf-grp-head pf-arch-head">
          <h3 class="pf-grp-title">已归档的会话</h3>
          <button v-if="archives.length" class="pf-arch-purge-all" type="button" @click="purgeAll">
            <delete-outlined /> 全部永久删除
          </button>
        </div>
        <div class="pf-grp-body">
          <div class="pf-arch-toolbar">
            <a-input v-model:value="archKeyword" class="pf-arch-search" placeholder="搜索已归档会话"
                     allow-clear @press-enter="searchArchives" @change="onSearchInput" />
            <a-select v-model:value="archSort" class="pf-arch-sort"
                      :options="[{ value: 'update', label: '更新时间' }, { value: 'archived', label: '归档时间' }, { value: 'title', label: '标题' }]" />
          </div>
          <a-spin :spinning="archLoading">
            <div v-if="!archGroups.length" class="mem-empty">
              <div class="mem-empty-ico">🗄️</div>
              <p class="mem-empty-title">{{ archKeyword.trim() ? '没有匹配的归档会话' : '没有归档会话' }}</p>
              <p class="pf-sub-hint">在侧栏会话右键菜单里选「归档」</p>
            </div>
            <div v-else class="pf-arch-groups">
              <div v-for="g in sortedGroups" :key="g.name" class="pf-arch-group">
                <button class="pf-arch-group-head" type="button"
                        :aria-expanded="openGroups.has(g.name)" @click="toggleGroup(g.name)">
                  <folder-open-outlined />
                  <span class="pf-arch-group-name">{{ g.name }}</span>
                  <caret-right-filled class="pf-arch-arrow" :class="{ open: openGroups.has(g.name) }" />
                  <span class="pf-arch-group-count">{{ g.items.length }} 个会话</span>
                </button>
                <div v-show="openGroups.has(g.name)" class="pf-arch-sessions">
                  <div v-for="s in g.items" :key="s.id" class="pf-arch-sess">
                    <message-outlined class="pf-arch-sess-ico" />
                    <span class="pf-arch-sess-title">{{ s.title || '未命名会话' }}</span>
                    <span class="pf-arch-sess-meta">
                      归档于 {{ s.archivedTime ? fmtTime(s.archivedTime) : '—' }}
                      <template v-if="s.messageCount"> · {{ s.messageCount }} 条消息</template>
                    </span>
                    <span class="pf-arch-sess-ops">
                      <button class="app-link-btn" type="button" :disabled="archBusy === s.id"
                              @click="restoreSession(s)">恢复</button>
                      <button class="app-link-btn danger" type="button" @click="purgeOne(s)">永久删除</button>
                    </span>
                  </div>
                </div>
              </div>
            </div>
            <div v-if="archHasMore" class="pf-arch-more">
              <button class="app-btn ghost small" type="button" :disabled="archLoading" @click="loadMoreArchives">
                加载更多
              </button>
            </div>
          </a-spin>
        </div>
      </div>
    </div>
</template>

<script setup>
// @ts-check
// 归档管理面板：自动归档开关 + 天数、按工作区分组的归档列表（搜索/恢复/永久删除/全部永久删除）。

import { computed, inject, reactive, ref } from 'vue'
import {
  CaretRightFilled, DeleteOutlined, FolderOpenOutlined, MessageOutlined
} from '@ant-design/icons-vue'

const ctx = inject('pfPageCtx')
const {
  archives, archLoading, archBusy, archKeyword, archHasMore, archGroups,
  searchArchives, loadMoreArchives, restoreSession, purgeOne, purgeAll,
  autoOn, autoDays, autoSaving, autoHint, ARCHIVE_DAYS_OPTIONS,
  saveAutoOn, saveAutoDays, fmtTime
} = ctx

// 分组展开态：默认全部收起（列表常几十条，展开态不是页面状态的一部分，刷新即复位）
const openGroups = reactive(new Set())
const toggleGroup = name => {
  if (openGroups.has(name)) openGroups.delete(name); else openGroups.add(name)
}

// 排序只在前端做（后端按归档时间倒序返回；更新时间/标题两个口径条目量小，本地排足够）
const archSort = ref('archived')
const sortedGroups = computed(() => archGroups.value.map(g => ({
  ...g,
  items: [...g.items].sort((a, b) => {
    if (archSort.value === 'title') return String(a.title || '').localeCompare(String(b.title || ''), 'zh')
    const ta = archSort.value === 'update' ? a.updateTime : a.archivedTime
    const tb = archSort.value === 'update' ? b.updateTime : b.archivedTime
    return String(tb || '').localeCompare(String(ta || ''))
  })
})))

// 搜索框防抖：停止输入 400ms 后自动搜，回车立即搜
let searchTimer = /** @type {any} */ (null)
const onSearchInput = () => {
  clearTimeout(searchTimer)
  searchTimer = setTimeout(searchArchives, 400)
}

</script>

<style scoped src="./ProfilePage.css"></style>
