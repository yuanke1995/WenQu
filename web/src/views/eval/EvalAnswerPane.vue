<template>
  <!-- 答案质量：来源与条数 + 进度 + 报告 + 历史 -->
    <!-- ==================== 答案质量 ==================== -->
    <div v-show="activeTab === 'history'" class="ev-pane">
      <div class="app-card">
        <div class="ev-card-h">答案质量评测
          <span class="card-sub">逐条检索 → 生成回答 → 评判忠实度 / 相关性；每条 2 次模型调用</span>
        </div>
        <div class="ev-exp-bar">
          <span class="ev-label">用例来源</span>
          <span class="ev-seg">
            <button :class="{ on: answer.source === 'miss' }" @click="answer.source = 'miss'">仅检索落空 {{ overview?.issues?.miss?.length || 0 }}</button>
            <button :class="{ on: answer.source === 'low' }" @click="answer.source = 'low'">低相关 {{ overview?.issues?.low?.length || 0 }}</button>
            <button :class="{ on: answer.source === 'selected' }" @click="answer.source = 'selected'">选中 {{ selectedCaseIds.length }}</button>
            <button :class="{ on: answer.source === 'all' }" @click="answer.source = 'all'">全量 {{ caseCount }}</button>
          </span>
          <span class="ev-label">数量</span>
          <a-input-number v-model:value="answer.count" size="small" :min="1" :max="50" style="width:70px" />
          <span class="ev-muted">上限 50</span>
          <span class="ev-sp"></span>
          <span class="ev-muted">评判模型 {{ overview?.judgeModel ? modelLabel(overview.judgeModel) : '未配置' }} · 预计 {{ answer.count * 2 }} 次调用</span>
          <button class="app-btn" :disabled="answer.running || !canWrite" @click="startAnswer">
            {{ answer.running ? '评测中…' : '运行答案评测' }}
          </button>
        </div>
        <div v-if="answer.running" class="ev-progress" style="margin-top:8px">
          <span class="ev-progress-track"><i :style="{ width: answerPct + '%' }"></i></span>
          {{ answer.progress.done }} / {{ answer.progress.total }}
        </div>

        <a-alert v-if="answer.report?.skippedReason" type="warning" show-icon style="margin-top:10px"
                 :message="answer.report.skippedReason" />
        <template v-if="answer.report && !answer.report.skippedReason">
          <div class="ev-score-grid">
            <div class="ev-score-box"><div class="ev-muted">忠实度均分</div><div class="ev-score-num" :class="scoreTone(answer.report.avgFaithfulness)">{{ fmtPct(answer.report.avgFaithfulness) }}</div></div>
            <div class="ev-score-box"><div class="ev-muted">相关性均分</div><div class="ev-score-num" :class="scoreTone(answer.report.avgRelevance)">{{ fmtPct(answer.report.avgRelevance) }}</div></div>
            <div class="ev-score-box"><div class="ev-muted">用例数</div><div class="ev-score-num dim">{{ answer.report.caseCount }}</div><div class="ev-muted">{{ answer.report.runTime }}</div></div>
            <div class="ev-score-box"><div class="ev-muted">耗时</div><div class="ev-score-num dim">{{ answer.report.elapsedMs }}ms</div><div class="ev-muted">{{ modelLabel(answer.report.answerModel) }}</div></div>
          </div>
          <a-table size="small" row-key="id" :data-source="answer.report.cases || []" :columns="answerColumns"
                   :pagination="{ pageSize: 10, size: 'small', hideOnSinglePage: true, showTotal: t => `共 ${t} 条` }"
                   style="margin-top:10px">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'question'"><span class="ev-case-q">{{ record.question }}</span></template>
              <template v-else-if="column.key === 'evidence'">{{ record.evidenceCount }} 块</template>
              <template v-else-if="column.key === 'faithfulness'"><span :class="scoreTone(record.faithfulness)">{{ fmtPct(record.faithfulness) }}</span></template>
              <template v-else-if="column.key === 'relevance'"><span :class="scoreTone(record.relevance)">{{ fmtPct(record.relevance) }}</span></template>
              <template v-else-if="column.key === 'issue'">{{ record.error || record.issue || '—' }}</template>
            </template>
            <template #expandedRowRender="{ record }">
              <div class="ev-answer-body">{{ record.answer || (record.error ? '（执行失败，未生成回答）' : '（无回答）') }}</div>
            </template>
          </a-table>
        </template>
        <div v-if="answer.history.length" class="ev-history-chips">
          <span>历史评测</span>
          <span v-for="(h, i) in answer.history" :key="i">{{ fmtTime(h.runTime) }}：忠实 {{ fmtPct(h.avgFaithfulness) }} / 相关 {{ fmtPct(h.avgRelevance) }}（{{ h.caseCount }} 条）</span>
        </div>
      </div>
    </div>
</template>

<script setup>
// 答案质量：来源与条数 + 进度 + 报告 + 历史（从 EvaluationPage.vue 抽出）。
// 状态经 provide('evalPageCtx') 交进来——页面持有数据与动作，本组件只负责这一屏的渲染。
import { inject } from 'vue'
import { fmtPct, fmtTime, scoreTone } from './evalFormat'
const ctx = inject('evalPageCtx')
const {
  activeTab, answer, answerColumns, answerPct, caseCount, selectedCaseIds, startAnswer,
  canWrite, modelLabel, overview
} = ctx

</script>

<style scoped src="./EvaluationPage.css"></style>
