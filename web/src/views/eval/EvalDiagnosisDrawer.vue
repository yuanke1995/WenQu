<template>
  <a-drawer v-model:open="diagnosis.open" title="用例诊断" width="560" :body-style="{ padding: '16px 20px' }">
    <a-spin :spinning="diagnosis.loading">
      <template v-if="diagnosis.record">
        <div class="ev-diag-head">
          <div class="ev-diag-q">{{ diagnosis.record.question }}</div>
          <div class="ev-diag-tags">
            <span class="tag" :class="answerabilityTone(diagnosis.record.answerability)">
              {{ answerabilityText(diagnosis.record.answerability) }}
            </span>
            <span class="tag grey">{{ expectedActionText(diagnosis.record.expectedAction) }}</span>
            <span v-if="diagnosis.record.needsReview === 1" class="tag warn">待复核</span>
            <span v-if="diagnosis.run" class="ev-muted">运行 {{ fmtTime(diagnosis.run.createTime) }}</span>
          </div>
        </div>

        <div v-if="summary" class="ev-diag-summary" :class="summary.tone">
          <span class="tag" :class="summary.tone">{{ summary.label }}</span>
          <span>{{ summary.text }}</span>
        </div>
        <a-alert v-if="diagnosis.result?.error" type="error" show-icon :message="diagnosis.result.error" style="margin:10px 0" />

        <div class="ev-diag-metrics">
          <template v-if="isAnswerable">
            <div><span>recall@5</span><b>{{ fmtMetric(diagnosis.result?.recallAtK?.['recall@5'], 2) }}</b></div>
            <div><span>MRR</span><b>{{ fmtMetric(diagnosis.result?.mrr, 2) }}</b></div>
            <div><span>首个命中</span><b>{{ diagnosis.result?.firstRank ? '#' + diagnosis.result.firstRank : '未命中' }}</b></div>
            <div><span>期望 / 命中</span><b>{{ diagnosis.result?.expectedCount ?? recordExpectedCount }} / {{ diagnosis.result?.hitCount ?? 0 }}</b></div>
          </template>
          <template v-else>
            <div><span>题目类型</span><b>{{ answerabilityText(diagnosis.record.answerability) }}</b></div>
            <div><span>期望行为</span><b>{{ expectedActionText(diagnosis.record.expectedAction) }}</b></div>
            <div><span>检索候选</span><b>{{ (diagnosis.result?.hits || []).length }}</b></div>
            <div><span>禁止块命中</span><b>{{ forbiddenHitCount }}</b></div>
          </template>
        </div>

        <div class="ev-diag-block">
          <div class="ev-diag-title">期望证据 <span class="ev-muted">qrels</span></div>
          <div v-if="qrels.length" class="ev-diag-list">
            <div v-for="q in qrels" :key="q.key" class="ev-diag-row">
              <span class="tag" :class="qrelTone(q.role)">{{ q.role }}</span>
              <span class="ev-diag-main">{{ q.title }}<i class="ev-diag-id">{{ shortId(q.id) }}</i></span>
              <span class="ev-muted">relevance {{ q.relevance ?? '—' }}</span>
            </div>
          </div>
          <a-empty v-else :image="false" description="这条题还没有期望块 / qrels" />
        </div>

        <div class="ev-diag-block">
          <div class="ev-diag-title">实际命中 <span class="ev-muted">按排名</span></div>
          <div v-if="hits.length" class="ev-diag-list">
            <div v-for="h in hits" :key="h.key" class="ev-diag-row" :class="{ expected: h.expected }">
              <span class="ev-diag-rank">#{{ h.rank }}</span>
              <span class="ev-diag-main">{{ h.title }}<i class="ev-diag-id">{{ shortId(h.id) }}</i></span>
              <span class="ev-muted">{{ h.score == null ? '—' : h.score.toFixed(3) }}</span>
              <span v-if="h.expected" class="tag ok">期望</span>
              <span v-else-if="h.forbidden" class="tag err">禁止</span>
              <span v-else-if="h.sameTitle" class="tag warn">同名不同块</span>
            </div>
          </div>
          <a-empty v-else :image="false" description="最近一次运行没有命中记录" />
        </div>

        <div v-if="diagnosis.result?.judgeCovered != null || diagnosis.result?.judgeNote" class="ev-diag-block">
          <div class="ev-diag-title">充分性评判</div>
          <div class="ev-muted">
            {{ diagnosis.result.judgeCovered == null ? '未评' : (diagnosis.result.judgeCovered ? '资料足以回答' : '资料不足') }}
            <template v-if="diagnosis.result.judgeNote"> · {{ diagnosis.result.judgeNote }}</template>
          </div>
        </div>

        <div class="ev-diag-acts">
          <button v-if="canWrite" class="app-btn ghost" @click="editCase">编辑标签</button>
          <button v-if="canWrite && diagnosis.run?.id && isFailureResult(diagnosis.result)"
                  class="app-btn ghost" :disabled="regression.saving" @click="regressDiagnosis">纳入回归集</button>
          <button class="app-btn" @click="addToExperiment(diagnosis.record.id)">加入实验台</button>
          <span class="ev-sp"></span>
          <button class="app-link-btn" @click="diagnosis.open = false">关闭</button>
        </div>
      </template>
      <a-empty v-else :image="false" description="选择一条用例查看诊断" />
    </a-spin>
  </a-drawer>
</template>

<script setup>
// 诊断抽屉：期望证据 → 实际命中 → 充分性，只呈现检索层事实。
import { computed, inject } from 'vue'
import {
  answerabilityText, answerabilityTone, expectedActionText,
  fmtMetric, fmtTime, isFailureResult
} from './evalFormat'
import { diagnosisSummary, hitRows, qrelRows } from './evalDiagnosis'

const ctx = inject('evalPageCtx')
const { diagnosis, canWrite, openCase, addToExperiment, regression, openRegression } = ctx

const hits = computed(() => hitRows(diagnosis.result, diagnosis.record))
const qrels = computed(() => qrelRows(diagnosis.record))
const summary = computed(() => diagnosisSummary(diagnosis.result, diagnosis.record))
const recordExpectedCount = computed(() => (diagnosis.record?.expectedKnowledgeIds || []).length)
const isAnswerable = computed(() => !diagnosis.record?.answerability
  || diagnosis.record.answerability === 'answerable_in_scope')
const forbiddenHitCount = computed(() => hits.value.filter(h => h.forbidden).length)

function qrelTone (role) {
  if (role === 'gold') return 'ok'
  if (role === 'forbidden') return 'err'
  if (role === 'distractor') return 'warn'
  return 'grey'
}
function shortId (id) {
  if (!id) return ''
  return id.length > 10 ? `${id.slice(0, 6)}…${id.slice(-4)}` : id
}
function editCase () {
  diagnosis.open = false
  openCase(diagnosis.record)
}
function regressDiagnosis () {
  // 抽屉与回归弹窗同为 z-index:1000，后开的抽屉会盖住弹窗右半列；
  // 回流是一步到位的动作，先把抽屉收起再弹预览。
  diagnosis.open = false
  openRegression({
    runId: diagnosis.run?.id,
    group: diagnosis.group,
    caseIds: [diagnosis.result?.caseId || diagnosis.record.id]
  })
}
</script>

<style scoped src="./EvaluationPage.css"></style>
