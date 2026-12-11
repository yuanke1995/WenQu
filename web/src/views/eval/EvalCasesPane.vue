<template>
  <!-- 评估集：用例表 + 筛选 + 增删改 + 导入导出 -->
    <!-- ==================== 评估集 ==================== -->
    <div v-show="activeTab === 'cases'" class="ev-pane">
      <div class="app-card">
        <div class="ev-card-h">
          评估集 <span class="card-sub">{{ caseState.set ? `v${caseState.set.version} · ${caseCount} 条` : '暂无' }}</span>
          <span class="ev-sp"></span>
          <button v-if="canWrite" class="app-link-btn" @click="openImport">导入</button>
          <button class="app-link-btn" @click="doExportCases">导出</button>
          <button v-if="canWrite" class="app-link-btn" @click="openCase(null)">新建用例</button>
        </div>
        <div v-if="caseState.set" class="ev-set-strip">
          <span>生成于 {{ fmtTime(caseState.set.generatedAt) }}</span><span>·</span>
          <span>来源 {{ setSourceText }}</span><span>·</span>
          <span>质量分 <b>{{ overview?.qualityScore ?? '—' }}</b></span>
          <span class="ev-sp"></span>
          <span v-if="selectedCaseIds.length">已选 {{ selectedCaseIds.length }} 条
            <button class="app-link-btn" @click="runSelectedCases">运行所选</button>
          </span>
        </div>

        <div class="ev-toolbar">
          <button v-for="f in primaryFilters" :key="f.key" class="ev-chip" :class="{ on: caseState.filter === f.key }"
                  @click="setCaseFilter(f.key)">
            {{ f.label }} <b>{{ f.count ?? 0 }}</b>
          </button>
          <a-dropdown :trigger="['click']" placement="bottomLeft">
            <button class="ev-chip" :class="{ on: activeMore }">
              {{ moreLabel }} <b v-if="activeMore">{{ activeMore.count ?? 0 }}</b>
            </button>
            <template #overlay>
              <a-menu class="ev-more-menu" @click="onMoreFilter">
                <a-menu-item v-for="f in moreFilters" :key="f.key">
                  <span>{{ f.label }}</span><span class="ev-more-count">{{ f.count ?? 0 }}</span>
                </a-menu-item>
              </a-menu>
            </template>
          </a-dropdown>
          <a-input v-model:value="caseState.keyword" size="small" allow-clear placeholder="搜索问题 / 期望知识块…"
                   class="ev-search" @press-enter="loadCases(1)" @change="onCaseSearchChange" />
          <span class="ev-sp"></span>
          <div class="ev-case-tags">已确认 + 启用的题可运行</div>
          <button v-if="canWrite" class="app-btn ghost" :disabled="generating" @click="doGenerate(false)">
            {{ generating ? '生成中…' : '重新生成评估集' }}
          </button>
        </div>

        <a-table size="small" row-key="id" :data-source="caseState.rows" :columns="caseColumns"
                 :pagination="false" :loading="loading.cases"
                 :row-selection="{ selectedRowKeys: selectedCaseIds, onChange: onSelectCases, preserveSelectedRowKeys: true }"
                 :locale="{ emptyText: caseState.set ? '没有符合条件的用例' : '还没有评估集，请先生成' }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'question'">
              <div class="ev-case-q">{{ record.question }}</div>
              <div v-if="record.tags?.length" class="ev-case-tags">
                <a-tag v-for="t in record.tags" :key="t" style="margin-right:4px">{{ t }}</a-tag>
              </div>
            </template>
            <template v-else-if="column.key === 'answerability'">
              <span class="tag" :class="answerabilityTone(record.answerability)">
                {{ answerabilityText(record.answerability) }}
              </span>
              <div v-if="record.needsReview === 1" class="ev-case-tags"><span class="tag warn">待复核</span></div>
            </template>
            <template v-else-if="column.key === 'expectedAction'">
              {{ expectedActionText(record.expectedAction) }}
            </template>
            <template v-else-if="column.key === 'expected'">
              <div class="ev-expect-tags">
                <a-tag v-for="t in (record.expectedTitles || []).slice(0, 3)" :key="t.id"
                       :color="t.missing ? 'red' : 'default'" style="margin-right:4px;margin-bottom:2px">
                  {{ t.title }}
                </a-tag>
                <span v-if="(record.expectedTitles || []).length > 3" class="ev-muted">+{{ record.expectedTitles.length - 3 }}</span>
              </div>
            </template>
            <template v-else-if="column.key === 'source'">
              <span class="tag" :class="sourceTone(record.source)">{{ sourceText(record.source) }}</span>
            </template>
            <template v-else-if="column.key === 'quality'">
              <span class="tag" :class="qualityTagTone(record.quality)">{{ qualityText(record.quality) }}</span>
            </template>
            <template v-else-if="column.key === 'last'">
              <span v-if="record.lastRecall5 == null" class="ev-muted">—</span>
              <span v-else :class="record.lastRecall5 === 0 ? 'ev-danger' : (record.lastRecall5 < 0.5 ? 'ev-warn' : 'ev-ok')">
                {{ fmtMetric(record.lastRecall5, 2) }}
              </span>
            </template>
            <template v-else-if="column.key === 'ops'">
              <button v-if="canWrite" class="app-link-btn" @click="openCase(record)">编辑</button>
              <button v-if="canWrite" class="app-link-btn danger" @click="removeCase(record)">删除</button>
              <button class="app-link-btn" @click="openDiagnosis(record)">诊断</button>
              <a-tooltip :title="caseRunHint(record)">
                <span>
                  <button class="app-link-btn" :disabled="!isEvalCaseEvaluable(record)"
                          @click="runOneCase(record)">运行</button>
                </span>
              </a-tooltip>
            </template>
          </template>
        </a-table>

        <div class="ev-pager">
          <span class="ev-muted">共 {{ caseState.total }} 条</span>
          <a-pagination size="small" :current="caseState.page" :page-size="caseState.size" :total="caseState.total"
                        :show-size-changer="false" @change="loadCases" />
        </div>
      </div>
    </div>
</template>

<script setup>
// 评估集：用例表 + 筛选 + 增删改 + 导入导出（从 EvaluationPage.vue 抽出）。
// 状态经 provide('evalPageCtx') 交进来——页面持有数据与动作，本组件只负责这一屏的渲染。
import { computed, inject } from 'vue'
import {
  answerabilityText, answerabilityTone, expectedActionText,
  fmtMetric, fmtPct, fmtTime, isEvalCaseEvaluable, sourceText, sourceTone, qualityText, qualityTagTone
} from './evalFormat'
const ctx = inject('evalPageCtx')
const {
  activeTab, loading, caseState, caseCount, setInfo, caseFilters, caseColumns, setCaseFilter,
  onCaseSearchChange, loadCases, openCase, removeCase, openImport, doExportCases,
  runSelectedCases, runOneCase, addToExperiment, setSourceText, openDiagnosis,
  canWrite, generating, doGenerate, overview, selectedCaseIds, onSelectCases
} = ctx
const caseRunHint = record => {
  if (record?.enabled === 0) return '用例已停用，请编辑启用后再运行'
  if (record?.needsReview !== 0) return '待人工确认：编辑勾选“人工确认标签”并取消“待人工复核”后可运行'
  if (record?.answerability !== 'answerable_in_scope') return '进入拒答/路由/权限分层，不进入 recall 分母'
  return '运行这条用例'
}

const MORE_FILTER_KEYS = new Set([
  'runnable', 'answerable_in_scope', 'unanswerable_in_scope', 'out_of_scope',
  'permission_denied', 'false_premise', 'stale', 'verified', 'disabled'
])
const primaryFilters = computed(() => caseFilters.value.filter(f => !MORE_FILTER_KEYS.has(f.key)))
const moreFilters = computed(() => caseFilters.value.filter(f => MORE_FILTER_KEYS.has(f.key)))
const activeMore = computed(() => moreFilters.value.find(f => f.key === caseState.filter))
const moreLabel = computed(() => activeMore.value ? `更多筛选 · ${activeMore.value.label}` : '更多筛选')
const onMoreFilter = ({ key }) => setCaseFilter(key)

</script>

<style scoped src="./EvaluationPage.css"></style>
