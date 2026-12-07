<template>
    <a-tab-pane key="pool">
  <template #tab>
    <span class="tab-label">采样标注<em v-if="counts.pool" class="tab-badge">{{ counts.pool }}</em></span>
  </template>
  <div class="app-card">
    <div class="app-card-title">采样闭环漏斗 <span class="card-sub">入池 → 处置 → 回流评测集</span>
      <button class="app-btn ghost small" style="margin-left:auto" :disabled="sampling" @click="doSample">立即采样</button>
    </div>
    <div class="funnel">
      <template v-for="(s, i) in funnel" :key="s.label">
        <div class="f-stage">
          <div class="f-num">{{ s.value }}</div>
          <div class="f-label">{{ s.label }}</div>
          <div class="f-pct">{{ s.pct }}%</div>
        </div>
        <div v-if="i < funnel.length - 1" class="f-arrow">→</div>
      </template>
    </div>
    <div class="table-hint">
      入池 {{ poolStats.pending + poolStats.labeled + poolStats.dismissed }} 条，已处置
      {{ poolStats.labeled + poolStats.dismissed }} 条（已忽略 {{ poolStats.dismissed || 0 }} 条）；
      待标注 {{ poolStats.pending || 0 }} 条。最近入池：{{ fmtTime(poolStats.lastSampledAt) }}
    </div>
  </div>

  <div class="app-card" style="margin-top:10px">
    <div class="app-card-title">样本队列
      <a-segmented v-model:value="poolStatus" size="small" style="margin-left:auto"
                   :options="[{ value: 'pending', label: '待标注' }, { value: 'labeled', label: '已回流' }, { value: 'dismissed', label: '已忽略' }]"
                   @change="loadPool" />
    </div>
    <div v-if="poolRows.length" class="sample-grid">
      <div v-for="s in poolRows" :key="s.id" class="sample-card">
        <div class="sample-top">
          <span class="src" :class="srcClass(s.source)">{{ srcText(s.source) }}</span>
          <span class="sample-q" :title="s.question">{{ s.question || '（关联问答已删除）' }}</span>
          <span class="sample-time">{{ fmtAgo(s.createdAt) }}</span>
        </div>
        <div class="sample-a">{{ s.answerSummary || '（该轮没有回答摘要）' }}</div>
        <div class="sample-foot">
          <span class="sample-note">{{ s.note || '' }}</span>
          <div class="sample-acts">
            <template v-if="s.status === 'pending'">
              <button class="app-link-btn" @click="openLabel(s)">标注回流</button>
              <button class="app-link-btn danger" @click="doDismiss(s)">忽略</button>
            </template>
            <span v-else class="app-pill" :class="s.status === 'labeled' ? 'ok' : 'muted'">
              {{ s.status === 'labeled' ? '已回流' : '已忽略' }}
            </span>
          </div>
        </div>
      </div>
    </div>
    <a-empty v-else :image="false" description="池子里没有该状态的样本" />
    <div class="pool-pager">
      <button class="app-btn ghost small" :disabled="poolPage <= 1" @click="loadPool(poolPage - 1)">上一页</button>
      <span>第 {{ poolPage }} 页 · 共 {{ poolTotal }} 条</span>
      <button class="app-btn ghost small" :disabled="poolPage * POOL_SIZE >= poolTotal" @click="loadPool(poolPage + 1)">下一页</button>
    </div>
  </div>
</template>

<script setup>
// 页签子组件：上下文由父页 provide('dashCtx') 交出（键清单见 ./dashCtx.js）。
// 解构出的仍是 ref（父页传的是普通对象），模板顶层自动解包，读写与写在父页时一致。
import { inject } from 'vue'

const dashCtx = inject('dashCtx')
const { counts, sampling, doSample, funnel, poolStats, fmtTime, poolStatus, loadPool, poolRows, srcClass, srcText, fmtAgo, openLabel, doDismiss, poolPage, poolTotal, POOL_SIZE } = dashCtx
</script>
