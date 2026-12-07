<template>
<!-- 中栏：图视图 / 列表 -->
<section class="gx-center">
  <div class="graph-toolbar">
    <a-segmented v-model:value="graphView" size="small" :options="GRAPH_VIEWS" @change="onGraphViewChange" />
    <a-select v-model:value="nodeLimit" size="small" style="width:104px"
              :options="nodeLimitOptions" @change="onNodeLimitChange" />
    <span class="kb-hint graph-stat">
      展示 {{ displayedCount }} / {{ graphInfo.entities || 0 }} 实体 · 三元组 {{ graphInfo.triples || 0 }}
      <template v-if="graphInfo.building">（进行中 {{ graphInfo.done || 0 }}/{{ graphInfo.total || 0 }}）</template>
      <template v-else-if="graphInfo.failed">（失败 {{ graphInfo.failed || 0 }}）</template>
    </span>
    <span class="sp"></span>
    <a-button size="small" :loading="graphBuilding" :disabled="graphInfo.building" @click="doBuild(false)">
      {{ graphInfo.building ? `构建中 ${graphInfo.done || 0}/${graphInfo.total || 0}` : '构建图谱' }}
    </a-button>
    <a-dropdown :trigger="['click']">
      <a-button size="small"><more-outlined /> 更多</a-button>
      <template #overlay>
        <a-menu @click="onGraphMenu">
          <a-menu-item key="build" :disabled="graphInfo.building">构建 / 重建图谱（存量回溯）</a-menu-item>
          <a-menu-item key="types" :disabled="graphInfo.building">补全实体类型（重建抽取）…</a-menu-item>
          <a-menu-divider />
          <a-menu-item key="clear" danger>清空图谱数据…</a-menu-item>
        </a-menu>
      </template>
    </a-dropdown>
    <a-tooltip title="刷新">
      <a-button size="small" @click="refreshGraph">
        <template #icon><reload-outlined /></template>
      </a-button>
    </a-tooltip>
    <a-tooltip title="重新计算力导向布局">
      <a-button size="small" @click="relayout">重新布局</a-button>
    </a-tooltip>
  </div>

  <div v-show="graphView === 'graph'" class="graph-wrap">
    <div ref="graphChartEl" class="graph-canvas"></div>
    <div v-if="!graphInfo.triples" class="graph-empty">还没有三元组——先点「构建图谱」。</div>
    <div v-else-if="focused" class="graph-focus-bar">
      已聚焦「{{ focused.name }}」的邻域（它不在默认全景视图内）
      <button class="app-link-btn" style="margin-left:auto" @click="backToOverview">返回全景</button>
    </div>
    <div v-if="graphInfo.triples" class="gx-legend">
      <span v-for="t in typeCounts" :key="t.label">
        <i class="lg" :style="{ background: t.color }"></i>{{ t.label }} {{ t.count }}
      </span>
      <span class="lg-note">节点大小 = 关联度 · 颜色 = 实体类型</span>
    </div>
    <div v-if="truncated && entityTypeFilter === 'all'" class="gx-trunc">
      还有 {{ Math.max(0, (graphInfo.entities || 0) - displayedCount) }} 个实体未展示，可增大展示数量或搜索定位
    </div>
  </div>

  <div v-show="graphView === 'list'" class="gx-list">
    <a-table :data-source="triples" :columns="tripleCols" size="small" row-key="id"
             :loading="triplesLoading" :pagination="triplePagination"
             :locale="{ emptyText: '还没有三元组（先构建图谱，或确认已开启开关并配置抽取模型）' }"
             @change="onTripleTableChange" />
  </div>
</section>
</template>

<script setup>
import { inject } from 'vue'
import { MoreOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import { GRAPH_VIEWS } from './graphFormat'
// 中栏（从 KnowledgeGraphModal.vue 抽出）：工具栏 + 力导向图画布 + 列表视图。
// 只做渲染；画布生命周期在 useGraphChart。
const {
  graphView, onGraphViewChange, nodeLimit, nodeLimitOptions,
  onNodeLimitChange, displayedCount, graphInfo, graphBuilding, doBuild,
  onGraphMenu, refreshGraph, relayout, graphChartEl, focused,
  backToOverview, typeCounts, truncated, entityTypeFilter, triples,
  tripleCols, triplesLoading, triplePagination, onTripleTableChange
} = inject('kgCtx')
</script>

<style scoped src="./KnowledgeGraphModal.css"></style>
