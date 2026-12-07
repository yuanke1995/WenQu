<template>
<!-- 左栏：实体搜索与列表 -->
<aside class="gx-left">
  <a-auto-complete v-model:value="searchQ" :options="searchOpts" class="gx-search"
                   placeholder="搜索实体定位…" :disabled="!graphInfo.triples"
                   @search="onSearchInput" @select="onSearchPick">
    <template #option="{ label, mention }">
      <div class="gs-opt">
        <span class="gs-opt-name">{{ label }}</span>
        <span class="gs-opt-meta">提及 {{ mention }}</span>
      </div>
    </template>
  </a-auto-complete>
  <div class="gx-types">
    <span :class="['gx-type', { on: entityTypeFilter === 'all' }]" @click="setEntityType('all')">
      全部 {{ allEntities.length }}
    </span>
    <span v-for="t in typeCounts" :key="t.label"
          :class="['gx-type', { on: entityTypeFilter === t.label }]"
          @click="setEntityType(t.label)">
      <i :style="{ background: t.color }"></i>{{ t.label }} {{ t.count }}
    </span>
  </div>
  <div class="gx-sec">实体 <span>{{ entityList.length }} / {{ graphInfo.entities || 0 }}</span></div>
  <div class="gx-entities">
    <div v-for="e in filteredEntities" :key="e.id"
         :class="['gx-entity', { on: selectedDetail?.entity?.id === e.id }]"
         @click="pickEntity(e)">
      <i class="gx-dot" :style="{ background: typeColor(typeOf(e)) }"></i>
      <span class="gx-name" :title="e.name">{{ e.name }}</span>
      <span class="gx-deg">{{ e.degree || e.mentionCount || 0 }}</span>
    </div>
    <div v-if="!filteredEntities.length" class="gx-empty-mini">
      {{ searchQ ? '没有匹配实体' : '该类型暂无实体' }}
    </div>
  </div>
  <div class="gx-left-foot">点击实体查看关系与源块；拖动/滚轮操作画布。旧数据未分类：⋯ → 补全实体类型。</div>
</aside>
</template>

<script setup>
import { inject } from 'vue'

// 左栏（从 KnowledgeGraphModal.vue 抽出）：实体搜索 + 类型筛选 + 实体列表。
// 只做渲染；搜索与选中在页面侧（数据都在同一个 echarts 实例上）。
const {
  searchQ, searchOpts, graphInfo, onSearchInput, onSearchPick,
  entityTypeFilter, allEntities, typeCounts, setEntityType, entityList,
  filteredEntities, selectedDetail, pickEntity, typeColor, typeOf
} = inject('kgCtx')
</script>

<style scoped src="./KnowledgeGraphModal.css"></style>
