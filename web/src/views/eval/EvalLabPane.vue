<template>
  <!-- 调参实验：参数组编辑 + 运行进度 + 逐组结果 + 分段统计 -->
    <!-- ==================== 调参实验 ==================== -->
    <div v-show="activeTab === 'lab'" class="ev-pane">
      <div class="app-card">
        <div class="ev-exp-bar">
          <span class="ev-label">用例范围</span>
          <span class="ev-seg">
            <button :class="{ on: experiment.scope === 'full' }" @click="experiment.scope = 'full'">
              全量 {{ caseCount }}<template v-if="runnableCount < caseCount">（可执行 {{ runnableCount }}）</template>
            </button>
            <button :class="{ on: experiment.scope === 'miss' }" @click="experiment.scope = 'miss'">仅落空 {{ overview?.issues?.miss?.length || 0 }}</button>
            <button :class="{ on: experiment.scope === 'selected' }" @click="experiment.scope = 'selected'">选中 {{ selectedCaseIds.length }}</button>
          </span>
          <span class="ev-label">K 值</span>
          <span class="ev-kchips">
            <button v-for="k in [5, 10, 20]" :key="k" class="ev-chip" :class="{ on: experiment.kList.includes(k) }"
                    @click="toggleK(k)">{{ k }}</button>
          </span>
          <span class="ev-label">充分性评判</span>
          <a-switch v-model:checked="experiment.includeJudge" size="small" />
          <span class="ev-sp"></span>
          <span class="ev-muted">{{ experimentEstimate }}</span>
        </div>

        <div class="ev-group-grid">
          <div v-for="(g, gi) in groups" :key="gi" class="ev-group" :class="{ base: gi === 0, off: g.enabled === false }">
            <div class="ev-group-h">
              <a-input v-model:value="g.name" size="small" class="ev-group-name" :bordered="false" />
              <span class="tag" :class="gi === 0 ? 'blue' : 'grey'">{{ gi === 0 ? '基线' : '挑战 ' + gi }}</span>
              <a-dropdown :trigger="['click']">
                <button class="ev-icon-btn">···</button>
                <template #overlay>
                  <a-menu @click="({ key }) => groupMenu(key, gi)">
                    <a-menu-item key="copy">复制</a-menu-item>
                    <a-menu-item key="toggle">{{ g.enabled === false ? '启用' : '停用' }}</a-menu-item>
                    <a-menu-item v-if="gi > 0" key="delete" danger>删除</a-menu-item>
                  </a-menu>
                </template>
              </a-dropdown>
            </div>
            <div class="ev-group-mode">
              <a-select v-model:value="g.mode" size="small" style="width:100%" :options="[
                { value: 'normal', label: '单路 normal' },
                { value: 'multi', label: '多路 multi' }
              ]" />
            </div>
            <div class="ev-params">
              <label>向量权重 <a-input-number v-model:value="g.vectorWeight" size="small" :step="0.05" :placeholder="cur('retrieval.vectorWeight')" /></label>
              <label>关键词权重 <a-input-number v-model:value="g.keywordWeight" size="small" :step="0.05" :placeholder="cur('retrieval.keywordWeight')" /></label>
              <label>向量阈值 <a-input-number v-model:value="g.vecThreshold" size="small" :step="0.05" :placeholder="cur('retrieval.vecThreshold')" /></label>
              <label>关键词上限 <a-input-number v-model:value="g.keywordLimit" size="small" :min="1" :placeholder="cur('retrieval.keywordLimit')" /></label>
              <label>召回条数 <a-input-number v-model:value="g.topK" size="small" :min="1" :placeholder="cur('retrieval.vectorTopK')" /></label>
              <label>低置信策略
                <a-select v-model:value="g.lowConfidencePolicy" size="small" allow-clear :placeholder="cur('retrieval.lowConfidencePolicy')" :options="[
                  { value: 'top1', label: 'top1 保底' }, { value: 'off', label: 'off 严格门' }
                ]" />
              </label>
              <label>保底分 <a-input-number v-model:value="g.top1Floor" size="small" :step="0.01" :placeholder="cur('retrieval.top1Floor')" /></label>
              <label class="ev-param-switch">重排
                <a-switch size="small" :checked="g.rerankEnabled == null ? true : false"
                          @change="v => g.rerankEnabled = v ? null : false" />
                <span v-if="g.rerankEnabled == null" class="ev-muted">跟随（库绑模型才重排）</span>
                <span v-else class="ev-muted">强制关</span>
              </label>
            </div>
            <div class="ev-group-diff" :class="{ none: gi === 0 }">{{ diffOf(g, gi) }}</div>
          </div>
          <button class="ev-group-add" :disabled="groups.length >= 8" @click="addGroup('blank')">
            <span class="ev-plus">＋</span>
            <span>添加参数组</span>
            <span class="ev-muted">关键词优先 / 向量优先 / 向量+重排 / 多路</span>
            <span class="ev-muted">最多 8 组</span>
          </button>
        </div>

        <div class="ev-run-row">
          <button v-if="!experiment.running" class="app-btn" :disabled="!canWrite" @click="runExperiment">
            <thunderbolt-outlined /> 运行实验
          </button>
          <button v-else class="app-btn ghost" @click="stopExperiment">取消运行</button>
          <span class="ev-muted">上次运行 {{ lastRunText }}</span>
          <span v-if="experiment.running" class="ev-progress">
            <span class="ev-progress-track"><i :style="{ width: progressPct + '%' }"></i></span>
            {{ experiment.progress.done || 0 }} / {{ experiment.progress.total || 0 }}
          </span>
        </div>

        <template v-if="experiment.detail">
          <div v-if="experiment.detail.run?.warning" class="ev-banner warn">
            <span class="tag warn">运行提示</span><span>{{ experiment.detail.run.warning }}</span>
          </div>
          <div v-if="experiment.detail.run?.error" class="ev-banner danger">
            <span class="tag err">运行失败</span><span>{{ experiment.detail.run.error }}</span>
          </div>
          <div v-if="Array.isArray(experiment.detail.timedOutGroups) && experiment.detail.timedOutGroups.length" class="ev-banner warn">
            <span class="tag warn">超时组</span><span>{{ experiment.detail.timedOutGroups.join('、') }}</span>
          </div>
          <div v-if="experiment.detail.run?.staleExpected" class="ev-banner">
            <span class="tag grey">失效标签</span>
            <span>{{ experiment.detail.run.staleExpected }} 个期望块已失效，已从本轮指标中剔除。</span>
            <button class="app-link-btn" @click="openCases('stale')">去修复</button>
          </div>

          <div v-if="conclusion" class="ev-conclusion">
            <div>{{ conclusion }}</div>
          </div>

          <a-table size="small" row-key="name" :data-source="experiment.detail.groups || []"
                   :columns="resultColumns" :pagination="false" :locale="{ emptyText: '没有组结果' }">
            <template #bodyCell="{ column, record, index }">
              <template v-if="column.key === 'name'">
                <span :class="{ 'ev-ok': index === bestIndex }">{{ record.name }}</span>
                <span v-if="index === bestIndex" class="tag ok" style="margin-left:6px">最佳</span>
              </template>
              <template v-else-if="column.key === 'mode'">
                <span class="tag grey">{{ record.mode }}</span>
              </template>
              <template v-else-if="column.key === 'delta'">
                <span v-if="index === 0" class="ev-muted">—</span>
                <span v-else :class="deltaOf(record) > 0 ? 'ev-ok' : (deltaOf(record) < 0 ? 'ev-danger' : 'ev-muted')">
                  {{ deltaOf(record) > 0 ? '+' : '' }}{{ deltaOf(record).toFixed(2) }}
                </span>
              </template>
              <template v-else-if="column.key === 'judgeScore'">
                <span>{{ record.judgeScore == null ? '—' : fmtPct(record.judgeScore) }}</span>
              </template>
              <template v-else-if="column.key === 'ops'">
                <button class="app-link-btn" @click="loadExperimentResults(record.name)">明细</button>
              </template>
              <template v-else>
                <span>{{ column.metric ? fmtMetric(record.metrics?.[column.metric], 3) : '—' }}</span>
                <div v-if="column.ci && record.ci?.[column.metric]?.length" class="ev-ci">
                  [{{ record.ci[column.metric][0] }}, {{ record.ci[column.metric][1] }}]
                </div>
              </template>
            </template>
          </a-table>

          <div class="ev-exp-foot">
            <span>逐题明细：</span>
            <a-select v-model:value="experiment.group" size="small" style="width:180px"
                      :options="(experiment.detail.groups || []).map(g => ({ value: g.name, label: g.name }))"
                      @change="loadExperimentResults" />
            <span class="ev-muted">按失败优先排序，展示前 {{ experimentResults.length }} 条</span>
            <span class="ev-sp"></span>
            <button v-if="experiment.runId && !experiment.running" class="app-link-btn"
                    :disabled="regression.saving" @click="regressRun">失败样本纳入回归</button>
            <button class="app-link-btn" @click="exportCurrentRun">导出报告</button>
          </div>

          <div class="ev-case-results">
            <div v-for="r in experimentResults" :key="r.id" class="ev-case-result">
              <span class="tag" :class="caseTone(r)">
                {{ caseTag(r) }}
              </span>
              <div class="ev-case-result-main">
                <div class="ev-case-q">{{ r.question }}</div>
                <div v-if="isAnswerableResult(r)" class="ev-muted">
                  期望 {{ r.expectedCount }} 块 · 命中 {{ r.hitCount }} · recall@5 {{ fmtMetric(r.recallAtK?.['recall@5'], 2) }} · MRR {{ fmtMetric(r.mrr, 2) }}
                  <template v-if="r.judgeCovered != null"> · 充分性 {{ r.judgeCovered ? '足以回答' : '不足' }}</template>
                </div>
                <div v-else class="ev-muted">
                  {{ answerabilityText(r.answerability) }} · 检索候选 {{ (r.hits || []).length }} 个
                  · 期望行为 {{ expectedActionText(r.expectedAction) }}
                </div>
              </div>
              <div class="ev-case-hits">
                <a-tag v-for="h in (r.hits || []).slice(0, 3)" :key="h.knowledgeId"
                       :color="(r.expectedIds || []).includes(h.knowledgeId) ? 'green' : 'default'">
                  {{ h.title || h.knowledgeId }}
                </a-tag>
              </div>
              <button v-if="canWrite && isFailureResult(r)" class="app-link-btn"
                      :disabled="regression.saving" @click="regressOne(r)">纳入回归</button>
            </div>
            <a-empty v-if="!experimentResults.length" :image="false" description="该组还没有逐题结果" />
          </div>

          <div v-if="activeLayers" class="app-card ev-segments">
            <div class="ev-card-h">分层指标 <span class="card-sub">检索侧代理口径，无答案/越界不拉低 recall</span></div>
            <div class="ev-layer-grid">
              <div v-for="m in layerMeta" :key="m.key" class="ev-layer">
                <div class="ev-layer-h">
                  <span class="tag" :class="m.tone">{{ m.label }}</span>
                  <span class="ev-muted">{{ activeLayers[m.key]?.caseCount || 0 }} 条</span>
                </div>
                <div class="ev-layer-num">{{ layerMetric(activeLayers, m) || '—' }}</div>
                <div class="ev-muted">{{ m.metricLabel }} · {{ m.desc }}</div>
              </div>
            </div>
          </div>

          <div v-if="activeSegments?.length" class="app-card ev-segments">
            <div class="ev-card-h">分群指标 <span class="card-sub">看哪个库/哪类问题在退化</span></div>
            <a-collapse ghost :bordered="false">
              <a-collapse-panel key="tag" header="按标签">
                <div v-for="s in activeSegmentsByTag" :key="s.segment" class="ev-seg-row">
                  <span>{{ s.segment }}</span><span class="ev-muted">{{ s.caseCount }} 条</span>
                  <b>recall@5 {{ fmtMetric(s.metrics?.['recall@5'], 2) }}</b>
                  <b>MRR {{ fmtMetric(s.metrics?.MRR, 2) }}</b>
                </div>
              </a-collapse-panel>
              <a-collapse-panel key="kb" header="按知识库">
                <div v-for="s in activeSegmentsByKb" :key="s.segment" class="ev-seg-row">
                  <span>{{ s.segment }}</span><span class="ev-muted">{{ s.caseCount }} 条</span>
                  <b>recall@5 {{ fmtMetric(s.metrics?.['recall@5'], 2) }}</b>
                  <b>MRR {{ fmtMetric(s.metrics?.MRR, 2) }}</b>
                </div>
              </a-collapse-panel>
              <a-collapse-panel key="docType" header="按文档类型">
                <div v-for="s in activeSegmentsByDocType" :key="s.segment" class="ev-seg-row">
                  <span>{{ s.segment }}</span><span class="ev-muted">{{ s.caseCount }} 条</span>
                  <b>recall@5 {{ fmtMetric(s.metrics?.['recall@5'], 2) }}</b>
                  <b>MRR {{ fmtMetric(s.metrics?.MRR, 2) }}</b>
                </div>
              </a-collapse-panel>
            </a-collapse>
          </div>
        </template>
        <a-empty v-else :image="false" description="配置参数组后运行实验，结果会落库并出现在历史趋势里" />
      </div>
    </div>
</template>

<script setup>
// 调参实验：参数组编辑 + 运行进度 + 逐组结果 + 分段统计（从 EvaluationPage.vue 抽出）。
// 状态经 provide('evalPageCtx') 交进来——页面持有数据与动作，本组件只负责这一屏的渲染。
import { computed, inject } from 'vue'
import { ThunderboltOutlined } from '@ant-design/icons-vue'
import {
  answerabilityText, answerabilityTone, expectedActionText,
  fmtMetric, fmtPct, isFailureResult, LAYER_META, layerMetric, num, scoreTone
} from './evalFormat'
const ctx = inject('evalPageCtx')
const {
  activeTab, experiment, groups, experimentEstimate, runnableCount, addGroup, groupMenu, diffOf, toggleK,
  runExperiment, stopExperiment, progressPct, firstGroup, bestGroup, bestIndex, resultColumns,
  deltaOf, conclusion, experimentResults, loadExperimentResults, activeSegmentsByTag,
  activeSegmentsByKb, activeSegmentsByDocType, openCaseByQuestion,
  activeLayers,
  caseCount, selectedCaseIds, lastRunText, cur,
  activeSegments, exportCurrentRun, openCases, overview, canWrite,
  regression, openRegression
} = ctx

const layerMeta = LAYER_META
const isAnswerableResult = r => r?.answerability == null || r.answerability === 'answerable_in_scope'
const caseTag = r => isAnswerableResult(r)
  ? (r.firstRank ? '#' + r.firstRank : '落空')
  : answerabilityText(r.answerability)
const caseTone = r => isAnswerableResult(r)
  ? (r.firstRank ? (r.recallAtK?.['recall@5'] < 0.5 ? 'warn' : 'ok') : 'err')
  : answerabilityTone(r.answerability)
const regressRun = () => openRegression({ runId: experiment.runId, group: experiment.group })
const regressOne = r => openRegression({
  runId: experiment.runId,
  group: experiment.group,
  caseIds: [r.caseId]
})

</script>

<style scoped src="./EvaluationPage.css"></style>
