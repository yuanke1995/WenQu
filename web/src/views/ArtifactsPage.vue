<template>
  <div class="app-page art-page">
    <div class="app-page-head art-head">
      <h1 class="app-page-title">我的产物</h1>
      <span :class="['head-hint-plain', 'art-head-hint', { 'art-selection-hint': selectionMode }]">
        {{ selectionMode && selectedIds.length > 0 ? `已选 ${selectedIds.length} 项` : '' }}
      </span>
      <div class="art-head-tools">
        <a-input ref="searchRef" v-model:value="filters.keyword" class="art-search"
                 placeholder="按文件名或说明搜索" allow-clear
                 @change="onKeywordInput" @press-enter="applyFilters">
          <template #prefix><search-outlined /></template>
        </a-input>
        <div v-if="!selectionMode" class="art-seg" role="group" aria-label="视图切换">
          <button type="button" :class="['art-seg-btn', { on: viewMode === 'list' }]"
                  title="列表视图" aria-label="列表视图" @click="setView('list')">
            <unordered-list-outlined />
          </button>
          <button type="button" :class="['art-seg-btn', { on: viewMode === 'grid' }]"
                  title="网格视图" aria-label="网格视图" @click="setView('grid')">
            <appstore-outlined />
          </button>
        </div>
        <button v-if="selectionMode" type="button" class="app-btn ghost small" @click="exitSelection">
          <close-outlined /> 退出选择
        </button>
        <button v-else type="button" class="app-btn ghost small" :disabled="loading" @click="load">
          <reload-outlined /> 刷新
        </button>
      </div>
    </div>

    <div class="app-page-body art-body">
      <!-- 概览：全局口径，不随筛选变化；点数字可直接筛 -->
      <div v-if="stats" class="art-stats">
        <button type="button" class="art-stat art-stat-btn" :class="{ on: !hasFilters }"
                title="查看全部产物" @click="resetAll">
          <span class="art-stat-v">{{ stats.count }}</span>
          <span class="art-stat-l">全部产物</span>
        </button>
        <div class="art-stat">
          <span class="art-stat-v">{{ fmtSize(stats.totalSize) }}</span>
          <span class="art-stat-l">占用空间</span>
        </div>
        <button type="button" class="art-stat art-stat-btn warn"
                :class="{ on: filters.expiring, disabled: !stats.expiring7 }"
                :disabled="!stats.expiring7"
                :title="stats.expiring7 ? '只看 7 天内将被清理的产物' : '没有即将清理的产物'"
                @click="toggleExpiring">
          <span class="art-stat-v">{{ stats.expiring7 }}</span>
          <span class="art-stat-l">7 天内清理</span>
        </button>
        <button type="button" class="art-stat art-stat-btn"
                :class="{ on: filters.timeRange === 'mtd', disabled: !stats.monthAdded }"
                :disabled="!stats.monthAdded"
                title="查看本月新增的产物"
                @click="selectMonth">
          <span class="art-stat-v">+{{ stats.monthAdded }}</span>
          <span class="art-stat-l">本月新增</span>
        </button>
      </div>

      <div class="art-filter">
        <div class="art-frow">
          <span class="art-f-label">工作区</span>
          <button type="button" :class="['art-chip', { on: !filters.workspaceId }]"
                  @click="selectProject('')">全部</button>
          <button v-for="p in realProjects" :key="p.id" type="button"
                  :class="['art-chip', { on: filters.workspaceId === p.id }]"
                  @click="selectProject(p.id)">
            <i class="art-dot art-dot-project"></i>{{ p.displayName || p.name || '未命名工作区' }}
          </button>
          <div class="art-spacer"></div>
          <label class="art-select" title="排序">
            <sort-ascending-outlined class="art-select-ico" />
            <select v-model="filters.sort" aria-label="排序" @change="onSortChange">
              <option value="time_desc">最新优先</option>
              <option value="time_asc">最早优先</option>
              <option value="size_desc">从大到小</option>
              <option value="size_asc">从小到大</option>
              <option value="name_asc">名称 A→Z</option>
            </select>
            <down-outlined class="art-select-ico" />
          </label>
          <label class="art-select" title="时间范围">
            <calendar-outlined class="art-select-ico" />
            <select v-model="filters.timeRange" aria-label="时间范围" @change="applyFilters">
              <option value="all">全部时间</option>
              <option value="7d">近 7 天</option>
              <option value="30d">近 30 天</option>
              <option value="90d">近 90 天</option>
              <option value="mtd">本月</option>
            </select>
            <down-outlined class="art-select-ico" />
          </label>
        </div>
        <div class="art-frow">
          <span class="art-f-label">类型</span>
          <button v-for="k in KIND_OPTIONS" :key="k.key" type="button"
                  :class="['art-chip', { on: filters.kind === k.key }]"
                  @click="selectKind(k.key)">
            <i v-if="k.key !== 'all'" class="art-dot" :class="'k-' + k.key"></i>{{ k.label }}
          </button>
          <div class="art-spacer"></div>
          <button type="button" class="art-chip art-chip-warn" :class="{ on: filters.expiring }"
                  @click="toggleExpiring">
            <clock-circle-outlined /> 仅看即将清理
          </button>
        </div>
      </div>

      <div class="art-result">
        <template v-if="selectionMode">
          <b>选择模式</b>
          <span class="art-result-hint">点行即可勾选，点「预览」仍会打开预览台</span>
        </template>
        <template v-else>
          <b>共 {{ resultCount }} 个产物</b>
          <span class="art-result-dot">·</span>
          <span class="art-result-size">{{ fmtSize(resultSize) }}</span>
        </template>
        <div v-if="!selectionMode" class="art-result-actions">
          <label class="art-select art-sort-mobile" title="排序">
            <sort-ascending-outlined class="art-select-ico" />
            <select v-model="filters.sort" aria-label="排序" @change="onSortChange">
              <option value="time_desc">最新优先</option>
              <option value="time_asc">最早优先</option>
              <option value="size_desc">从大到小</option>
              <option value="size_asc">从小到大</option>
              <option value="name_asc">名称 A→Z</option>
            </select>
            <down-outlined class="art-select-ico" />
          </label>
          <label class="art-select art-time-mobile" title="时间范围">
            <calendar-outlined class="art-select-ico" />
            <select v-model="filters.timeRange" aria-label="时间范围" @change="applyFilters">
              <option value="all">全部时间</option>
              <option value="7d">近 7 天</option>
              <option value="30d">近 30 天</option>
              <option value="90d">近 90 天</option>
              <option value="mtd">本月</option>
            </select>
            <down-outlined class="art-select-ico" />
          </label>
          <button type="button" class="art-link" @click="enterSelection">选择</button>
          <button v-if="hasFilters" type="button" class="art-link" @click="clearFilters">清除筛选</button>
        </div>
      </div>

      <div v-if="error && !rows.length" class="app-card art-empty art-error">
        <div class="art-empty-ico error"><exclamation-circle-outlined /></div>
        <p class="art-empty-title">产物列表加载失败</p>
        <p class="head-hint-plain art-empty-hint">{{ error }}</p>
        <button type="button" class="app-btn" @click="retry">重试</button>
      </div>

      <div v-else-if="loading && !rows.length" class="art-skeleton">
        <div v-for="i in 4" :key="i" class="art-sk-row">
          <span class="art-sk-square"></span>
          <div class="art-sk-lines"><i></i><i></i><i></i></div>
        </div>
      </div>

      <div v-else-if="!visibleRows.length" class="app-card art-empty">
        <div class="art-empty-ico"><component :is="emptyIcon" /></div>
        <p class="art-empty-title">{{ emptyTitle }}</p>
        <p class="head-hint-plain art-empty-hint">{{ emptyHint }}</p>
        <button v-if="hasFilters" type="button" class="app-btn" @click="clearFilters">清除筛选</button>
        <router-link v-else-if="!rows.length" to="/chat" class="app-btn art-empty-action">
          <plus-outlined /> 去新建对话
        </router-link>
      </div>

      <template v-else>
        <div v-if="error" class="art-error-bar">
          <exclamation-circle-outlined />
          <span>{{ error }}</span>
          <button type="button" class="art-link" @click="retry">重试</button>
        </div>

        <a-spin :spinning="loading">
          <ArtifactListView v-if="viewMode === 'list'" />
          <ArtifactGridView v-else />
        </a-spin>
      </template>
    </div>

    <ArtifactBatchBar />
    <MoveToWorkspaceModal v-model:open="moveOpen" :projects="projects"
                          :current-id="moveTarget ? (moveTarget.workspaceId || '') : ''"
                          :title="moveTitle" :note="moveNote" :saving="moveSaving"
                          @moved="doMove" />
  </div>
</template>

<script setup>
// 产物页装配层：状态与动作按域拆到 ./artifacts/*（列表与筛选 / 破坏性动作 / 网格缩略 / 纯函数），
// 模板拆成三个子视图（列表 / 网格 / 批量栏）。本文件只做三件事：组合各域、接键盘与生命周期、provide 给子视图。
import { onBeforeUnmount, onMounted, provide } from 'vue'
import {
  ArrowRightOutlined, CalendarOutlined, ClockCircleOutlined, CloseOutlined, DownOutlined,
  ExclamationCircleOutlined, FileTextOutlined, PlusOutlined, ReloadOutlined, SearchOutlined,
  SortAscendingOutlined, AppstoreOutlined, UnorderedListOutlined
} from '@ant-design/icons-vue'
import MoveToWorkspaceModal from '../components/MoveToWorkspaceModal.vue'
import { useArtifactList } from './artifacts/useArtifactList'
import { useArtifactActions } from './artifacts/useArtifactActions'
import { useArtifactThumbs } from './artifacts/useArtifactThumbs'
import { KIND_OPTIONS, fmtSize } from './artifacts/artifactFormat'
import ArtifactListView from './artifacts/ArtifactListView.vue'
import ArtifactGridView from './artifacts/ArtifactGridView.vue'
import ArtifactBatchBar from './artifacts/ArtifactBatchBar.vue'

// 缩略域要先建：列表刷新后要让它把不在结果里的帧清掉
const thumbs = useArtifactThumbs()
const list = useArtifactList({ onRowsPruned: thumbs.pruneFrames })
const actions = useArtifactActions({
  selectedIds: list.selectedIds,
  selectedRows: list.selectedRows,
  selectedSize: list.selectedSize,
  reload: list.load,
  reloadStats: list.loadStats,
  exitSelection: list.exitSelection,
  startRename: list.startRename
})

const onKeydown = actions.makeKeydown(list.searchRef, list.selectionMode)

const pageCtx = { ...list, ...actions, ...thumbs, KIND_OPTIONS, fmtSize }
provide('artPageCtx', pageCtx)

// 页头 / 筛选 / 空态仍在本文件模板里，所以这些名字也要在本地可见
// （provide 只对后代生效，不会注入到提供者自己）
const {
  filters, loading, error, rows, projects, stats, viewMode, selectionMode, selectedIds, hasFilters,
  resultCount, resultSize, realProjects, visibleRows, emptyTitle, emptyHint, emptyIcon,
  load, retry, resetAll, clearFilters, applyFilters, onKeywordInput, onSortChange,
  setView, selectKind, selectMonth, selectProject, toggleExpiring, enterSelection, exitSelection,
  moveOpen, moveTarget, moveSaving, moveTitle, moveNote, doMove
} = pageCtx

onMounted(() => {
  list.loadProjects()
  list.loadStats()
  list.load()
  document.addEventListener('keydown', onKeydown)
})
onBeforeUnmount(() => {
  list.stopKeywordTimer()
  document.removeEventListener('keydown', onKeydown)
})
</script>

<style scoped src="./artifacts/ArtifactsPage.css"></style>
