<template>
  <!-- 总览：健康度环 + KPI 卡 + 质量趋势 + 最近运行 + 问题清单 -->
    <!-- ==================== 总览 ==================== -->
    <div v-show="activeTab === 'overview'" class="ev-pane">
      <div v-if="!caseCount" class="app-card ev-empty">
        <div class="ev-empty-ico">⌁</div>
        <div class="ev-empty-title">还没有可用的评估集</div>
        <p>从历史问答的真实引用回放生成 25 条左右的评估集，先完成一次体检。<br>
          弱监督标签只代表「当时引用了什么」，后续可逐条人工确认。</p>
        <div class="ev-empty-acts">
          <a-input-number v-model:value="generateCount" :min="5" :max="500" style="width:100px" />
          <span class="muted">条用例</span>
          <button class="app-btn" :disabled="generating || !canWrite" @click="doGenerate(true)">
            {{ generating ? '生成中…' : '生成评估集' }}
          </button>
          <button class="app-btn ghost" @click="switchTab('cases')">先看看用例</button>
        </div>
      </div>

      <template v-else>
        <div class="ev-kpi">
          <div class="app-card ev-health">
            <div class="ev-card-h">检索健康度 <span class="card-sub">4 项加权</span></div>
            <div class="ev-health-main">
              <svg viewBox="0 0 80 80" class="ev-ring">
                <circle cx="40" cy="40" r="31" fill="none" stroke="var(--app-border)" stroke-width="7" />
                <circle cx="40" cy="40" r="31" fill="none" :stroke="healthColor" stroke-width="7"
                        stroke-linecap="round" :stroke-dasharray="`${healthDash} 195`" transform="rotate(-90 40 40)" />
              </svg>
              <div>
                <div class="ev-health-score" :style="{ color: healthColor }">{{ health?.score ?? '—' }}<span> / 100</span></div>
                <div class="ev-health-line">
                  <span class="app-pill" :class="healthPillTone">{{ health?.label || '待体检' }}</span>
                  <span v-if="health?.delta != null" class="ev-delta" :class="health.delta >= 0 ? 'up' : 'down'">
                    {{ health.delta >= 0 ? '▲' : '▼' }} {{ Math.abs(health.delta).toFixed(1) }}
                  </span>
                </div>
                <div class="ev-muted">{{ lastRunText }}</div>
              </div>
            </div>
            <div class="ev-health-parts">
              <span>recall@5 <b>{{ fmtMetric(metrics['recall@5'], 2) }}</b></span>
              <span>MRR <b>{{ fmtMetric(metrics.MRR, 2) }}</b></span>
              <span>命中 <b>{{ fmtPct(metrics.hitRate) }}</b></span>
              <span>评估集 <b>{{ overview?.qualityScore ?? '—' }}</b></span>
            </div>
          </div>

          <div v-for="m in kpiCards" :key="m.key" class="app-card ev-metric">
            <div class="ev-metric-label">{{ m.label }}</div>
            <div class="ev-metric-num">{{ m.value }}<i v-if="m.unit">{{ m.unit }}</i></div>
            <div class="ev-metric-foot">
              <span class="ev-delta" :class="m.deltaClass">{{ m.deltaText }}</span>
              <span class="ev-muted">{{ m.hint }}</span>
            </div>
          </div>
        </div>

        <div v-if="overview?.paramsStale" class="app-card ev-stale">
          <span class="tag warn">配置已变更</span>
          <div class="ev-stale-main">
            <div class="ev-stale-title">检索参数自上次体检后已修改</div>
            <div class="ev-muted">当前指标来自旧配置；预跑完成后会自动对比变更前后逐题变化。</div>
          </div>
          <button class="app-btn" :disabled="checking || !canWrite" @click="rerunDrift">
            {{ checking ? '体检中…' : '预跑并对比' }}
          </button>
        </div>

        <div v-if="gateVisible" class="app-card ev-gate" :class="gate.status">
          <span class="tag" :class="gateTone(gate.status)">{{ gateText(gate.status) }}</span>
          <div class="ev-stale-main">
            <div class="ev-stale-title">{{ gate.summary }}</div>
            <div v-for="c in gateBreaches(gate)" :key="c.key" class="ev-muted">{{ gateCheckText(c) }}</div>
            <div v-if="gate.status === 'warn'" class="ev-muted">
              硬门禁需单库黄金集 ≥{{ gateConfig.minCases || 30 }} 条且确认率 ≥{{ gateConfig.minVerifiedPct || 80 }}%，
              当前 {{ gate.caseCount || 0 }} 条 / 确认率 {{ Math.round((gate.verifiedRate || 0) * 100) }}%，因此只告警不阻断。
            </div>
          </div>
          <button v-if="gate.status === 'blocked' && canWrite" class="app-btn" @click="openGateExempt(overview?.lastRun)">
            人工豁免
          </button>
        </div>

        <div v-if="layers" class="app-card ev-segments">
          <div class="ev-card-h">分层指标 <span class="card-sub">检索 / 拒答 / 路由 / 权限，各有独立分母</span></div>
          <div class="ev-layer-grid">
            <div v-for="m in layerMeta" :key="m.key" class="ev-layer">
              <div class="ev-layer-h">
                <span class="tag" :class="m.tone">{{ m.label }}</span>
                <span class="ev-muted">{{ layers[m.key]?.caseCount || 0 }} 条</span>
              </div>
              <div class="ev-layer-num">{{ layerMetric(layers, m) || '—' }}</div>
              <div class="ev-muted">{{ m.metricLabel }} · {{ m.desc }}</div>
            </div>
          </div>
        </div>

        <div class="ev-grid-2">
          <div class="app-card">
            <div class="ev-card-h">质量趋势
              <span class="card-sub">最近 {{ overview?.trend?.length || 0 }} 次运行</span>
            </div>
            <EvalTrendChart v-if="overview?.trend?.length" :rows="overview.trend" :series="overviewSeries" height="230px" />
            <a-empty v-else :image="false" description="还没有运行记录，点右上「立即体检」开始" />
          </div>

          <div class="app-card">
            <div class="ev-card-h">评估集质量 <span class="card-sub">这把尺子有多可信</span></div>
            <div class="ev-quality">
              <div class="ev-quality-score" :class="qualityTone">{{ overview?.qualityScore ?? 0 }}</div>
              <div class="ev-quality-main">
                <div class="ev-quality-bar"><i :style="{ width: (overview?.qualityScore || 0) + '%' }" :class="qualityTone"></i></div>
                <div class="ev-muted">正式黄金题 {{ overview?.confirmedCount || 0 }} · 待复核 {{ overview?.reviewCount || 0 }} · 弱监督 {{ overview?.weakCount || 0 }} · 失效块 {{ overview?.staleExpected || 0 }}</div>
              </div>
            </div>
            <div class="ev-quality-rows">
              <div><span>有期望标签</span><b>{{ overview?.withExpectedCount || 0 }} / {{ caseCount }}</b></div>
              <div><span>待人工确认</span><b>{{ overview?.reviewCount || overview?.weakCount || 0 }}</b></div>
              <div><span>期望块失效</span><b :class="{ danger: (overview?.staleExpected || 0) > 0 }">{{ overview?.staleExpected || 0 }}</b></div>
              <div><span>治理待处理</span><b :class="{ danger: (governance?.itemCount || 0) > 0 }">{{ governance?.itemCount || 0 }} 项</b></div>
              <div><span>质量门禁</span><b :class="gateTone(gate?.status)">{{ gateText(gate?.status) }}</b></div>
            </div>
            <div class="ev-card-foot">
              <button class="app-link-btn" @click="openCases('unverified')">去校验用例</button>
              <button class="app-link-btn" @click="openCases('stale')">修复失效标签</button>
              <button class="app-link-btn" @click="switchTab('governance')">标签治理</button>
            </div>
          </div>
        </div>

        <div class="ev-grid-2">
          <div class="app-card">
            <div class="ev-card-h">需要处理 <span class="card-sub">失败优先</span>
              <button class="app-link-btn" style="margin-left:auto" @click="openCases('miss')">查看全部</button>
            </div>
            <div v-if="issueRows.length" class="ev-issues">
              <div v-for="r in issueRows" :key="r.key" class="ev-issue-row">
                <span class="tag" :class="r.tone">{{ r.tag }}</span>
                <div class="ev-issue-main">
                  <div class="ev-issue-q">{{ r.question }}</div>
                  <div class="ev-muted">{{ r.meta }}</div>
                </div>
                <button class="app-link-btn" @click="openCaseByQuestion(r.question)">看题目</button>
                <button v-if="r.caseId" class="app-link-btn" @click="addToExperiment(r.caseId)">加入调参</button>
              </div>
            </div>
            <a-empty v-else :image="false" description="本次体检没有发现明显落空题" />
          </div>

          <div class="app-card">
            <div class="ev-card-h">最近运行 <span class="card-sub">手动与自动同列</span>
              <button class="app-link-btn" style="margin-left:auto" @click="switchTab('history')">全部运行</button>
            </div>
            <div v-if="recentRuns.length" class="ev-recent">
              <div v-for="r in recentRuns" :key="r.runId" class="ev-recent-row" @click="openRunRow(r)">
                <span class="ev-muted">{{ fmtTime(r.time) }}</span>
                <span class="tag" :class="r.trigger === 'scheduled' ? 'grey' : 'blue'">{{ r.trigger === 'scheduled' ? '自动' : '手动' }}</span>
                <span class="ev-recent-main">{{ r.bestGroupName || '当前配置' }}</span>
                <span class="ev-recent-num">{{ fmtMetric(r.recall5, 2) }}</span>
                <span class="app-pill" :class="runPillTone(r.status)">{{ runStatusText(r.status) }}</span>
              </div>
            </div>
            <a-empty v-else :image="false" description="还没有运行记录" />
          </div>
        </div>
      </template>
    </div>
</template>

<script setup>
// 总览：健康度环 + KPI 卡 + 质量趋势 + 最近运行 + 问题清单（从 EvaluationPage.vue 抽出）。
// 状态经 provide('evalPageCtx') 交进来——页面持有数据与动作，本组件只负责这一屏的渲染。
import { inject } from 'vue'
import EvalTrendChart from '../eval/EvalTrendChart.vue'
import { computed } from 'vue'
import { fmtMetric, fmtPct, fmtTime, LAYER_META, layerMetric, scoreTone, runStatusText, runPillTone,
  gateText, gateTone, gateBreaches, gateCheckText } from './evalFormat'
const ctx = inject('evalPageCtx')
const {
  activeTab, loading, overview, caseCount, generating, checking, generateCount, canWrite,
  health, healthDash, healthColor, healthPillTone, kpiCards, metrics, lastRunText, autoTone, autoText,
  overviewSeries, recentRuns, issueRows, switchTab, doGenerate, doHealth, rerunDrift, openCaseByQuestion, openCases,
  addToExperiment, openRunRow, qualityTone, layers, gate, gateVisible, gateConfig, openGateExempt,
  governance
} = ctx

const layerMeta = LAYER_META

</script>

<style scoped src="./EvaluationPage.css"></style>
