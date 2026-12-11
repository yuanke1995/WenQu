<template>
  <div v-show="activeTab === 'governance'" class="ev-pane">
    <div class="app-card ev-gov-head">
      <div>
        <div class="ev-card-h">
          标签治理
          <span class="tag" :class="govStatusTone">{{ govStatusText }}</span>
          <span class="card-sub">{{ scopeLabel }}</span>
        </div>
        <div class="ev-muted">
          每月自动扫描失效 gold、弱监督未确认与无答案误答；最近扫描
          {{ govScannedAt ? fmtTime(govScannedAt) : '尚未扫描' }}。
        </div>
      </div>
      <button class="app-btn" :disabled="govScanning || !canWrite" @click="doGovernanceScan">
        {{ govScanning ? '扫描中…' : '立即扫描' }}
      </button>
    </div>

    <div v-if="govLoading && !governance" class="app-card ev-empty">
      <div class="ev-empty-ico">⌁</div>
      <div class="ev-empty-title">正在读取治理报告</div>
    </div>

    <div v-else-if="!governance || (govStatus === 'none' && !itemCount)" class="app-card ev-empty">
      <div class="ev-empty-ico">⌁</div>
      <div class="ev-empty-title">还没有治理扫描记录</div>
      <p>扫描会找出三类需要人工处理的标签：失效 gold（期望块已不存在）、<br>
        弱监督未确认（启用中但还没人工确认）、无答案误答（非答案题仍检索到证据）。</p>
      <div class="ev-empty-acts">
        <button class="app-btn" :disabled="govScanning || !canWrite" @click="doGovernanceScan">
          {{ govScanning ? '扫描中…' : '运行首次扫描' }}
        </button>
      </div>
    </div>

    <template v-else>
      <div v-if="govStatus === 'error'" class="app-banner danger">
        <span>本次扫描失败：{{ governance?.report?.error || '未知错误' }}</span>
      </div>
      <div v-else-if="govStatus === 'empty'" class="app-banner">
        <span>扫描完成，但当前范围内还没有可用的评估集或用例。</span>
        <button class="app-link-btn" @click="switchTab('overview')">去生成评估集</button>
      </div>

      <div class="ev-gov-kpis">
        <div v-for="m in govCounts" :key="m.key" class="app-card ev-gov-kpi"
             :class="{ on: govFilter === m.key }" @click="govFilter = govFilter === m.key ? 'all' : m.key">
          <div class="ev-gov-kpi-h">
            <span class="tag" :class="m.tone">{{ m.label }}</span>
            <b>{{ m.count }}</b>
          </div>
          <div class="ev-muted">{{ m.hint }}</div>
        </div>
      </div>

      <div class="app-card ev-gov-list-card">
        <div class="ev-card-h">
          待处理清单
          <span class="card-sub">{{ govFilteredRows.length }} 项</span>
          <button v-if="govFilter !== 'all'" class="app-link-btn" style="margin-left:auto" @click="govFilter = 'all'">
            显示全部
          </button>
        </div>
        <div v-if="govFilteredRows.length" class="ev-gov-list">
          <div v-for="r in govFilteredRows" :key="r.key" class="ev-gov-row">
            <span class="tag" :class="r.tone">{{ r.tag }}</span>
            <div class="ev-gov-main">
              <div class="ev-gov-q">{{ r.question || '（问题已删除）' }}</div>
              <div class="ev-gov-meta">
                <span>{{ govScopeText(r.scopeKbId, kbs) }}</span>
                <span>评估集 v{{ r.setVersion }}</span>
                <span>{{ govDetail(r) }}</span>
                <span v-if="r.enabled === 0" class="tag grey">已停用</span>
              </div>
            </div>
            <button class="app-link-btn" @click="openGovRow(r)">去处理</button>
          </div>
        </div>
        <a-empty v-else :image="false"
                 :description="govFilter === 'all' ? '这个范围没有待处理项' : '该分类下没有待处理项'" />
      </div>

      <div class="app-card ev-gov-note">
        <b>口径说明</b>
        <span>失效 gold 只统计「期望块已不存在」；作用域外的块是刻意排除，不算失效。</span>
        <span>无答案误答使用检索证据代理：最近一次成功运行中，非 answerable 题仍返回检索块即列入复核；最终是否误答需人工判断。</span>
      </div>
    </template>
  </div>
</template>

<script setup>
// 标签治理页签：只读治理报告；扫描动作与筛选状态在 useEvalGovernance.js。
import { computed, inject } from 'vue'
const ctx = inject('evalPageCtx')
const {
  activeTab, governance, govLoading, govScanning, govFilter, govStatus, govStatusText, govStatusTone,
  itemCount, govCounts, govFilteredRows, govScannedAt, doGovernanceScan, govDetail, govScopeText,
  kbs, canWrite, scopeKbId, switchTab, openGovRow, fmtTime
} = ctx

const scopeLabel = computed(() => govScopeText(scopeKbId.value, kbs.value))
</script>

<style scoped src="./EvaluationPage.css"></style>
