<template>
  <div class="stat-strip">
    <div v-for="s in traceCards" :key="s.key" class="app-card mini-stat">
      <div class="metric-label">{{ s.label }}</div>
      <div class="metric-main">
        <div class="metric-num">{{ s.value }}<i v-if="s.unit" class="metric-unit">{{ s.unit }}</i></div>
        <span class="metric-hint">{{ s.hint }}</span>
      </div>
    </div>
  </div>

  <div class="app-card" style="margin-top:10px">
    <div class="app-card-title">每日执行量
      <span class="card-sub">{{ traceDaysLabel }}</span>
      <div class="legend">
        <span><i style="background:var(--app-accent)" />对话</span>
        <span><i style="background:#bcd0f7" />工作流</span>
        <span><i style="background:var(--app-ok)" />成功率</span>
      </div>
    </div>
    <div ref="traceEl" class="echart trace-chart" />
  </div>

  <div class="app-card" style="margin-top:10px">
    <div class="trace-filters">
      <a-select v-model:value="traceKind" style="width:110px" :options="[{ value: 'chat', label: '对话' }, { value: 'workflow', label: '工作流' }]" @change="loadTraces" />
      <a-select v-model:value="traceDays" style="width:120px"
                :options="[{ value: 1, label: '近 24 小时' }, { value: 7, label: '近 7 天' }, { value: 30, label: '近 30 天' }, { value: 90, label: '近 90 天' }, { value: 0, label: '全部' }]"
                @change="onTraceDaysChange" />
      <template v-if="traceKind === 'chat'">
        <a-select v-model:value="traceHasCitation" style="width:120px" allow-clear placeholder="引用"
                  :options="[{ value: 1, label: '有引用' }, { value: 0, label: '无引用' }]" @change="loadTraces" />
        <a-select v-model:value="traceRating" style="width:120px" allow-clear placeholder="评分"
                  :options="[{ value: 1, label: '👍 好评' }, { value: 0, label: '👎 差评' }]" @change="loadTraces" />
      </template>
      <a-input-search v-model:value="traceKeyword" placeholder="关键词（问题/入参）" style="width:220px"
                      allow-clear @search="loadTraces" />
      <button class="app-btn ghost small" style="margin-left:auto" @click="loadTraces">查询</button>
    </div>

    <div v-if="drillKeyword" class="drill-chip">
      <span>来自看板下钻：<b>{{ drillKeyword }}</b></span>
      <button class="app-link-btn" @click="clearDrill">清除</button>
    </div>

    <a-table :data-source="traceRows" :columns="traceCols" size="small" row-key="id"
             :loading="traceLoading" :pagination="tracePagination" :locale="{ emptyText: '暂无执行记录' }"
             :custom-row="record => ({ onClick: () => openTraceDetail(record) })"
             @change="onTraceTableChange">
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'statusCol'">
          <template v-if="record.kind === 'workflow'">
            <a-tag :color="wfStatusColor(record.status)">{{ wfStatusLabel(record.status) }}</a-tag>
            <a-tag v-if="record.version != null" color="blue">v{{ record.version }}</a-tag>
          </template>
          <template v-else>
            <span class="wf-run-dot" :class="record.hasCitation === 1 ? 'rd-success' : 'rd-failed'" />
            <span class="trace-ct">{{ record.hasCitation === 1 ? '有引用' : '无引用' }}</span>
            <span v-if="record.rating === 1" title="好评">👍</span>
            <span v-else-if="record.rating === 0" title="差评">👎</span>
          </template>
        </template>
        <template v-if="column.key === 'elapsedMs'">
          <div class="dur-cell">
            <div class="dur-track"><i :style="{ width: durWidth(record.elapsedMs) }" /></div>
            <span>{{ record.elapsedMs != null ? record.elapsedMs + ' ms' : '—' }}</span>
          </div>
        </template>
        <template v-if="column.key === 'action'">
          <button class="app-link-btn" @click.stop="openTraceDetail(record)">详情</button>
        </template>
      </template>
    </a-table>
    <div class="table-hint">点击「详情」查看问题、回答、引用来源、工具调用、Token 与反馈。</div>
  </div>
</template>

<script setup>
// 页签子组件：上下文由父页 provide('dashCtx') 交出（键清单见 ./dashCtx.js）。
// 解构出的仍是 ref（父页传的是普通对象），模板顶层自动解包，读写与写在父页时一致。
import { inject } from 'vue'

const dashCtx = inject('dashCtx')
const { traceCards, traceKind, traceDays, traceDaysLabel, traceHasCitation, traceRating, traceKeyword, drillKeyword, clearDrill, traceRows, traceCols, traceLoading, tracePagination, onTraceTableChange, onTraceDaysChange, loadTraces, durWidth, openTraceDetail, wfStatusLabel, wfStatusColor, traceEl } = dashCtx
</script>
<style scoped src="./DashboardPage.css"></style>
