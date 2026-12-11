<template>
  <!-- 历史趋势：指标切换 + 趋势图 + 运行表（设基线 / 对比 / 导出） -->
    <!-- ==================== 历史趋势 ==================== -->
    <div v-show="activeTab === 'history'" class="ev-pane">
      <div class="app-card">
        <div class="ev-card-h">运行历史
          <span class="card-sub">每次运行绑定评估集版本与参数指纹</span>
          <span class="ev-sp"></span>
          <span class="ev-seg">
            <button v-for="m in historyMetrics" :key="m.key" :class="{ on: historyMetric === m.key }"
                    @click="historyMetric = m.key">{{ m.label }}</button>
          </span>
        </div>
        <EvalTrendChart v-if="historyChartRows.length" :rows="historyChartRows" :series="historySeries"
                        :threshold="historyMetric === 'recall5' ? 0.75 : null" height="220px" />
        <a-empty v-else :image="false" description="还没有运行记录" />

        <a-table size="small" row-key="id" :data-source="history.rows" :columns="historyColumns"
                 :pagination="false" :loading="loading.history" :locale="{ emptyText: '还没有运行记录' }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'time'">{{ fmtTime(record.createTime) }}</template>
            <template v-else-if="column.key === 'trigger'">
              <span class="tag" :class="record.triggerKind === 'scheduled' ? 'grey' : 'blue'">{{ record.triggerKind === 'scheduled' ? '自动' : '手动' }}</span>
            </template>
            <template v-else-if="column.key === 'set'">v{{ record.setVersion ?? '—' }}</template>
            <template v-else-if="column.key === 'group'">{{ record.bestGroupName || '当前配置' }}</template>
            <template v-else-if="column.key === 'recall5'">{{ fmtMetric(record.metrics?.['recall@5'], 3) }}</template>
            <template v-else-if="column.key === 'ndcg10'">{{ fmtMetric(record.metrics?.['nDCG@10'], 3) }}</template>
            <template v-else-if="column.key === 'mrr'">{{ fmtMetric(record.metrics?.MRR, 3) }}</template>
            <template v-else-if="column.key === 'hit'">{{ fmtPct(record.metrics?.hitRate) }}</template>
            <template v-else-if="column.key === 'status'">
              <span class="app-pill" :class="runPillTone(record.status)">{{ runStatusText(record.status) }}</span>
              <span v-if="record.baseline" class="tag blue" style="margin-left:4px">基线</span>
            </template>
            <template v-else-if="column.key === 'gate'">
              <span v-if="record.gate" class="tag" :class="gateTone(record.gate.status)">{{ gateText(record.gate.status) }}</span>
              <span v-else class="ev-muted">—</span>
            </template>
            <template v-else-if="column.key === 'ops'">
              <button class="app-link-btn" @click="openRunRow(record)">查看</button>
              <button v-if="canWrite && (record.status === 'succeeded' || record.status === 'partial')" class="app-link-btn" @click="markBaseline(record)">设基线</button>
              <button class="app-link-btn" @click="compareRun(record)">对比</button>
              <button v-if="canWrite && record.gate?.status === 'blocked'" class="app-link-btn danger" @click="openGateExempt(record)">豁免</button>
              <button class="app-link-btn" @click="exportRun(record)">导出</button>
            </template>
          </template>
        </a-table>
        <div class="ev-pager">
          <span class="ev-muted">共 {{ history.total }} 次运行 · 保留 90 天</span>
          <a-pagination size="small" :current="history.page" :page-size="history.size" :total="history.total"
                        :show-size-changer="false" @change="loadHistory" />
        </div>
      </div>
    </div>
</template>

<script setup>
// 历史趋势：指标切换 + 趋势图 + 运行表（设基线 / 对比 / 导出）（从 EvaluationPage.vue 抽出）。
// 状态经 provide('evalPageCtx') 交进来——页面持有数据与动作，本组件只负责这一屏的渲染。
import { inject } from 'vue'
import EvalTrendChart from '../eval/EvalTrendChart.vue'
import { computed } from 'vue'
import { fmtMetric, fmtPct, fmtTime, runPillTone, runStatusText, gateText, gateTone } from './evalFormat'
const ctx = inject('evalPageCtx')
const {
  activeTab, loading, history, historyMetric, historyMetrics, historySeries, historyChartRows,
  historyColumns, loadHistory, rowBaseline, openRunRow, markBaseline, compareRun, exportRun,
  setInfo, overview, canWrite, openGateExempt
} = ctx

</script>

<style scoped src="./EvaluationPage.css"></style>
