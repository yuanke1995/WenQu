<template>
  <!-- 模型矩阵：同名模型在多家供应商的登记对比（比价、备份缺口一眼可见）。
       懒加载：聚合全量供应商×模型，只在点开时拉一次，列表刷新即作废缓存 -->
  <a-modal :open="showMatrix" title="模型矩阵 · 同名模型跨供应商" :width="880" :footer="null"
           @cancel="emit('update:showMatrix', false)">
    <a-spin :spinning="matrixLoading">
      <div v-if="!matrixData" class="pmx-empty">正在汇总各家登记的模型…</div>
      <div v-else-if="!matrixData.length" class="pmx-empty">
        还没有任何已登记的模型：先在某个供应商的「管理模型」里添加，再回来看跨家对比。
      </div>
      <div v-else class="pmx-list">
        <div class="pmx-row pmx-head-row">
          <span>供应商</span><span>类型</span><span>单价 入/出（元/百万 token）</span><span>窗口</span><span>近7天调用</span><span>近7天费用</span><span>状态</span>
        </div>
        <!-- 后端已按「同源家数由多到少」排序：≥2 家的分组天然置顶，这里只做高亮 -->
        <div v-for="g in matrixData" :key="g.modelId" class="pmx-group" :class="{ 'pmx-same': g.entries.length >= 2 }">
          <div class="pmx-group-head">
            <span class="pmx-model" :title="g.modelId">{{ g.modelId }}</span>
            <a-tag v-if="g.entries.length >= 2" color="purple" class="pv-type-tag">同源 ×{{ g.entries.length }}</a-tag>
          </div>
          <div v-for="e in g.entries" :key="e.ref" class="pmx-row">
            <span class="pmx-prov" :title="e.providerName + (e.modelEnabled ? '' : '（模型已停用）')">
              {{ e.providerName }}<i v-if="!e.modelEnabled" class="pmx-off">模型停用</i>
            </span>
            <a-tag :color="TYPE_META[e.modelType]?.color" class="pv-type-tag">{{ TYPE_META[e.modelType]?.label || '其他' }}</a-tag>
            <span class="pmx-num">{{ entryPriceText(e) }}</span>
            <span class="pmx-num">{{ e.contextWindow ? fmtWindow(e.contextWindow) : '—' }}</span>
            <span class="pmx-num">{{ e.calls7d }}</span>
            <span class="pmx-num">{{ e.cost7d == null ? '未计价' : '¥' + Number(e.cost7d).toFixed(2) }}</span>
            <span class="pv-health" :class="'pv-h-' + entryHealth(e).cls" :title="entryHealth(e).tip">
              <i class="pv-dot"></i>{{ entryHealth(e).label }}
            </span>
          </div>
        </div>
      </div>
    </a-spin>
  </a-modal>
</template>

<script setup>
// 模型矩阵弹窗：从 ProvidersPage.vue 抽出（同名模型跨供应商比价与备份缺口）。
import { fmtWindow } from '../../chat/projections'
import { TYPE_META } from './providerTypes'

defineProps({
  showMatrix: { type: Boolean, default: false },
  matrixLoading: { type: Boolean, default: false },
  matrixData: { type: Array, default: null },
  entryHealth: { type: Function, required: true },
  entryPriceText: { type: Function, required: true }
})
const emit = defineEmits(['update:showMatrix'])
</script>

<style scoped src="./ProvidersPage.css"></style>
