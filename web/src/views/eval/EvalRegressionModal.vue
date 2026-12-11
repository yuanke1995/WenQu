<template>
  <!-- P3-6 失败样本纳入回归集：先预览，再确认打标/补建；同问题不复制用例。 -->
  <a-modal v-model:open="regression.open" title="失败样本纳入回归集" width="860px" :footer="null"
           @cancel="closeRegression">
    <a-spin :spinning="regression.loading">
      <template v-if="regression.preview">
        <div class="ev-banner">
          <span class="tag blue">运行 {{ shortId(regression.preview.runId) }}</span>
          <span>参数组 {{ regression.preview.group || '—' }}</span>
          <span>目标评估集 {{ regression.preview.setId ? `v${regression.preview.setVersion}` : '将新建' }}</span>
          <span>范围 {{ scopeText }}</span>
          <span v-if="regression.preview.truncated" class="tag warn">仅显示前 200 条</span>
        </div>
        <div class="ev-compare-counts">
          <span class="tag ok">将新建 {{ regression.preview.created || 0 }}</span>
          <span class="tag blue">将纳入回归 {{ regression.preview.tagged || 0 }}</span>
          <span class="tag grey">已在回归集 {{ regression.preview.alreadyTagged || 0 }}</span>
          <span v-if="regression.preview.blocked" class="tag warn">需先修复 {{ regression.preview.blocked }}</span>
        </div>
        <p class="ev-muted">
          失败样本按运行快照加入当前范围的评估集；同问题已存在时只补「回归」标签，不复制用例。
          纳入后可在评估集「回归」筛选里集中复核。
        </p>

        <a-table class="ev-reg-table" size="small" row-key="caseId" :data-source="regression.preview.items || []"
                 :columns="columns" :pagination="{ pageSize: 8, size: 'small', hideOnSinglePage: true }"
                 :scroll="{ x: 760 }"
                 :row-selection="{ selectedRowKeys: regression.selected, onChange: onRegressionSelect, getCheckboxProps: rowCheckbox }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'question'">
              <div class="ev-reg-q">{{ record.question }}</div>
              <div class="ev-case-tags">
                <span class="tag" :class="answerabilityTone(record.answerability)">{{ answerabilityText(record.answerability) }}</span>
                <span v-if="record.warning" class="ev-muted">{{ record.warning }}</span>
              </div>
            </template>
            <template v-else-if="column.key === 'failure'">
              <span class="tag" :class="record.failureKind === 'false_answer' ? 'warn' : 'err'">
                {{ failureKindText(record) }}
              </span>
            </template>
            <template v-else-if="column.key === 'expected'">
              <div>{{ record.expectedCount }} 块</div>
              <div class="ev-muted">命中 {{ record.hitCount }}</div>
            </template>
            <template v-else-if="column.key === 'status'">
              <span class="tag" :class="regressionStatusTone(record.status)">
                {{ regressionStatusText(record.status) }}
              </span>
            </template>
          </template>
        </a-table>

        <div v-if="regression.result" class="ev-banner" style="margin-top:10px">
          <span class="tag ok">完成</span>
          <span>
            新建 {{ regression.result.created || 0 }} 条 · 纳入 {{ regression.result.tagged || 0 }} 条
            · 已在回归集 {{ regression.result.alreadyTagged || 0 }} 条
          </span>
        </div>

        <div class="ev-diag-acts">
          <span class="ev-muted">已选 {{ regression.selected.length }} 条</span>
          <span class="ev-sp"></span>
          <button class="app-btn ghost" @click="closeRegression">关闭</button>
          <button v-if="regression.result" class="app-btn ghost" @click="openRegressionCases">查看回归用例</button>
          <button class="app-btn" :disabled="!regression.selected.length || regression.saving" @click="submitRegression">
            {{ regression.saving ? '处理中…' : '纳入所选' }}
          </button>
        </div>
      </template>
      <a-empty v-else-if="!regression.loading" :image="false"
               :description="regression.error || '本次运行没有需要回流的失败样本'" />
    </a-spin>
  </a-modal>
</template>

<script setup>
// 失败样本回流弹窗：只读预览由 useEvalRegression 管，组件只负责表格与确认。
import { computed, inject } from 'vue'
import {
  answerabilityText, answerabilityTone, failureKindText,
  regressionStatusText, regressionStatusTone
} from './evalFormat'

const ctx = inject('evalPageCtx')
const { regression, closeRegression, onRegressionSelect, submitRegression, openRegressionCases, kbs } = ctx

const columns = [
  { title: '问题', key: 'question', width: 380 },
  { title: '失败类型', key: 'failure', width: 110 },
  { title: '期望 / 命中', key: 'expected', width: 110 },
  { title: '处理', key: 'status', width: 130 }
]

const scopeText = computed(() => {
  const id = regression.preview?.scopeKbId
  if (!id) return '全部知识库'
  return (kbs.value || []).find(k => k.id === id)?.name || id
})
const rowCheckbox = record => ({ disabled: !record.selectable })
const shortId = id => (id && id.length > 8 ? id.slice(0, 8) : id || '—')
</script>

<style scoped src="./EvaluationPage.css"></style>
