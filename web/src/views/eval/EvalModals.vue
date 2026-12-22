<template>
  <!-- 评估页弹窗组：用例编辑 / 导入 / 运行详情 / 两次运行对比 -->
  <!-- ==================== 用例编辑 ==================== -->
  <a-modal v-model:open="caseModal.open" :title="caseModal.editing ? '编辑用例' : '新建用例'"
           width="720px" :confirm-loading="caseModal.saving" @ok="saveCase">
    <div class="ev-form">
      <div class="ev-form-row"><label>问题</label>
        <a-textarea v-model:value="caseModal.form.question" :rows="3" placeholder="用户会怎么问？" />
      </div>
      <div class="ev-form-row"><label>题目类型</label>
        <a-select v-model:value="caseModal.form.answerability" style="width:100%"
                  :options="answerabilityOptions" @change="onAnswerabilityChange" />
        <div class="ev-muted">弱监督生成默认待确认；有答案题必须有 gold，无答案/越界题不能有 gold。</div>
      </div>
      <div class="ev-form-row"><label>期望行为</label>
        <a-select v-model:value="caseModal.form.expectedAction" style="width:100%"
                  :options="expectedActionOptions" />
      </div>
      <div class="ev-form-row"><label>期望知识块</label>
        <a-select v-model:value="caseModal.form.expectedKnowledgeIds" mode="multiple" style="width:100%"
                  show-search :filter-option="false" :options="caseModal.options"
                  placeholder="搜索知识块标题，选中即作为期望命中" @search="searchChunks" />
        <div class="ev-muted">只选真正能回答该问题的知识块；标签错误会让 recall 失真。</div>
      </div>
      <div class="ev-form-row"><label>标签</label>
        <a-select v-model:value="caseModal.form.tags" mode="tags" style="width:100%" placeholder="如：Java / 权限 / 报销（分群指标用）" />
      </div>
      <div class="ev-form-row"><label>qrels</label>
        <a-textarea v-model:value="caseModal.form.qrelsText" :rows="4"
                    placeholder="[{&quot;knowledgeId&quot;:&quot;...&quot;,&quot;role&quot;:&quot;gold&quot;,&quot;relevance&quot;:2}]" />
        <div class="ev-muted">role：gold / supporting / distractor / forbidden；留空时按期望知识块生成 gold。</div>
      </div>
      <div class="ev-form-row"><label>事实点</label>
        <a-select v-model:value="caseModal.form.goldFacts" mode="tags" style="width:100%" placeholder="必须出现的事实点" />
      </div>
      <div class="ev-form-row"><label>备注</label>
        <a-input v-model:value="caseModal.form.note" placeholder="考察点 / 人工修正说明" />
      </div>
      <div class="ev-form-row inline">
        <a-checkbox v-model:checked="caseModal.form.humanVerified">人工确认标签</a-checkbox>
        <a-checkbox v-model:checked="caseModal.form.needsReview">待人工复核</a-checkbox>
        <a-checkbox v-model:checked="caseModal.form.enabled">启用该用例</a-checkbox>
      </div>
    </div>
  </a-modal>

  <!-- ==================== 导入 ==================== -->
  <a-modal v-model:open="importModal" title="导入用例" width="640px" @ok="doImport">
    <a-textarea v-model:value="importText" :rows="12" placeholder="粘贴 JSON：[{&quot;question&quot;:&quot;…&quot;,&quot;expectedKnowledgeIds&quot;:[&quot;…&quot;]}] 或 {&quot;cases&quot;:[…]}" />
    <div class="ev-muted" style="margin-top:6px">同一问题会跳过；期望块会自动剔除不存在的 ID。</div>
  </a-modal>

  <!-- ==================== 运行详情 ==================== -->
  <a-modal v-model:open="runModal.open" title="运行详情" width="860px" :footer="null">
    <a-spin :spinning="runModal.loading">
      <template v-if="runModal.detail">
        <div class="ev-run-head">
          <span class="app-pill" :class="runPillTone(runModal.detail.run.status)">{{ runStatusText(runModal.detail.run.status) }}</span>
          <span class="ev-muted">{{ fmtTime(runModal.detail.run.createTime) }} · {{ runModal.detail.run.triggerKind === 'scheduled' ? '自动体检' : '手动实验' }}</span>
          <span class="ev-scope-chip">范围 <b>{{ scopeLabel(runModal.detail.run.scopeKbId || runModal.detail.set?.scopeKbId) }}</b></span>
          <span class="ev-scope-chip">评估集 <b>v{{ runModal.detail.run.setVersion || runModal.detail.set?.version || '—' }}</b></span>
          <span class="ev-sp"></span>
          <button class="app-btn ghost" @click="exportRun(runModal.detail.run)">导出</button>
          <button v-if="canWrite && (runModal.detail.run.status === 'succeeded' || runModal.detail.run.status === 'partial')"
                  class="app-btn ghost" :disabled="regression.saving"
                  @click="regressRun(runModal.detail.run)">失败样本纳入回归</button>
          <button v-if="canWrite && (runModal.detail.run.status === 'succeeded' || runModal.detail.run.status === 'partial')"
                  class="app-btn ghost" @click="markBaseline(runModal.detail.run)">设为基线</button>
        </div>
        <div v-if="runModal.detail.run.warning" class="ev-banner warn"><span class="tag warn">提示</span><span>{{ runModal.detail.run.warning }}</span></div>
        <div v-if="runModal.detail.run.error" class="ev-banner danger"><span class="tag err">失败</span><span>{{ runModal.detail.run.error }}</span></div>
        <div v-if="runGate" class="ev-banner" :class="runGate.status === 'blocked' ? 'danger' : runGate.status === 'warn' ? 'warn' : ''">
          <span class="tag" :class="gateTone(runGate.status)">{{ gateText(runGate.status) }}</span>
          <span>{{ runGate.summary }}</span>
          <button v-if="canWrite && runGate.status === 'blocked'" class="app-btn ghost" @click="openGateExempt(runModal.detail.run)">人工豁免</button>
        </div>
        <div v-if="runGate?.exemption" class="ev-muted" style="margin-bottom:8px">
          豁免人 {{ runGate.exemption.by }} · {{ runGate.exemption.at }} · {{ runGate.exemption.reason }}
        </div>
        <div v-if="runLayers" class="ev-layer-grid" style="margin-bottom:10px">
          <div v-for="m in layerMeta" :key="m.key" class="ev-layer">
            <div class="ev-layer-h">
              <span class="tag" :class="m.tone">{{ m.label }}</span>
              <span class="ev-muted">{{ runLayers[m.key]?.caseCount || 0 }} 条</span>
            </div>
            <div class="ev-layer-num">{{ layerMetric(runLayers, m) || '—' }}</div>
            <div class="ev-muted">{{ m.metricLabel }}</div>
          </div>
        </div>
        <a-table size="small" row-key="name" :data-source="runModal.detail.groups || []" :columns="resultColumns"
                 :pagination="false">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'name'">{{ record.name }}</template>
            <template v-else-if="column.key === 'mode'"><span class="tag grey">{{ record.mode }}</span></template>
            <template v-else-if="column.key === 'delta'">—</template>
            <template v-else-if="column.key === 'ops'"><span class="ev-muted">—</span></template>
            <template v-else-if="column.metric">{{ fmtMetric(record.metrics?.[column.metric], 3) }}</template>
            <template v-else>{{ record.judgeScore == null ? '—' : fmtPct(record.judgeScore) }}</template>
          </template>
        </a-table>
        <div class="ev-muted" style="margin-top:8px">逐题结果请到实验页或历史运行的「明细」查看。</div>
      </template>
    </a-spin>
  </a-modal>

  <!-- ==================== 对比 ==================== -->
  <a-modal v-model:open="compareModal.open" title="两次运行对比" width="820px" :footer="null">
    <a-spin :spinning="compareModal.loading">
      <template v-if="compareModal.data">
        <div class="ev-conclusion">{{ compareModal.data.conclusion }}</div>
        <div v-if="compareModal.data.setChanged" class="ev-banner warn">
          <span class="tag warn">评估集不同</span><span>两次运行基于不同评估集版本，逐题对比仅供参考。</span>
        </div>
        <div class="ev-compare-counts">
          <span class="tag ok">改善 {{ compareModal.data.counts?.better || 0 }}</span>
          <span class="tag err">退化 {{ compareModal.data.counts?.worse || 0 }}</span>
          <span class="tag grey">持平 {{ compareModal.data.counts?.flat || 0 }}</span>
        </div>
        <a-table size="small" row-key="question" :data-source="compareModal.data.rows || []" :columns="compareColumns"
                 :pagination="{ pageSize: 10, size: 'small', hideOnSinglePage: true }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'aRank'">{{ record.aRank ? '#' + record.aRank : '未命中' }}</template>
            <template v-else-if="column.key === 'bRank'">{{ record.bRank ? '#' + record.bRank : '未命中' }}</template>
            <template v-else-if="column.key === 'aRecall5'">{{ fmtMetric(record.aRecall5, 2) }}</template>
            <template v-else-if="column.key === 'bRecall5'">{{ fmtMetric(record.bRecall5, 2) }}</template>
            <template v-else-if="column.key === 'verdict'">
              <span class="tag" :class="record.verdict === 'better' ? 'ok' : record.verdict === 'worse' ? 'err' : 'grey'">
                {{ record.verdict === 'better' ? '改善' : record.verdict === 'worse' ? '退化' : '持平' }}
              </span>
            </template>
          </template>
        </a-table>
      </template>
    </a-spin>
  </a-modal>

  <!-- ==================== 门禁人工豁免 ==================== -->
  <a-modal v-model:open="gateModal.open" title="人工豁免门禁" width="540px"
           ok-text="确认豁免" :confirm-loading="gateModal.saving" @ok="submitGateExempt">
    <div v-if="gateModal.gate" class="ev-banner danger">
      <span class="tag err">门禁阻断</span>
      <span>{{ gateModal.gate.summary }}</span>
    </div>
    <p class="ev-muted">豁免只改变门禁结论并留痕，不会自动修复检索质量；请写明业务原因与后续处理。</p>
    <a-textarea v-model:value="gateModal.reason" :rows="4" :maxlength="500" show-count
                placeholder="例如：本次仅调整解析参数，检索召回待重解析后复核（至少 4 个字）" />
  </a-modal>
</template>

<script setup>
// 评估页弹窗组（从 EvaluationPage.vue 抽出）：四个低频弹窗共用页面上下文，收在一处便于对齐版式。
import { computed, inject } from 'vue'
import {
  ANSWERABILITY_OPTIONS, expectedActionText, fmtMetric, fmtPct, fmtTime,
  LAYER_META, layerMetric, runPillTone, runStatusText, gateText, gateTone
} from './evalFormat'

const ctx = inject('evalPageCtx')
const {
  caseModal, saveCase, searchChunks, importModal, importText, doImport,
  runModal, compareModal, compareColumns, overview,
  canWrite, exportRun, markBaseline, resultColumns, kbs,
  gateModal, submitGateExempt, openGateExempt,
  regression, openRegression
} = ctx

const scopeLabel = scopeKbId => {
  if (!scopeKbId) return '全部知识库'
  return (kbs.value || []).find(k => k.id === scopeKbId)?.name || scopeKbId
}

const answerabilityOptions = ANSWERABILITY_OPTIONS.map(item => ({ value: item.value, label: item.label }))
const layerMeta = LAYER_META
const runLayers = computed(() => runModal.detail?.groups?.[0]?.layers || null)
const runGate = computed(() => runModal.detail?.gate || runModal.detail?.run?.gate || null)
const expectedActionOptions = [...new Set(ANSWERABILITY_OPTIONS.map(item => item.action))]
  .map(value => ({ value, label: expectedActionText(value) }))
const onAnswerabilityChange = value => {
  const option = ANSWERABILITY_OPTIONS.find(item => item.value === value)
  if (option) caseModal.form.expectedAction = option.action
}
const regressRun = run => openRegression({
  runId: run?.id || run?.runId,
  group: runModal.detail?.groups?.[0]?.name
})
</script>

<style scoped src="./EvaluationPage.css"></style>
