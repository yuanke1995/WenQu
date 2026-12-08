<template>
  <a-spin :spinning="overviewLoading">
    <div v-if="layoutEdit" class="layout-bar">
      布局模式：用 ↑ ↓ 调整卡片顺序，顺序会自动保存
      <button class="app-link-btn" @click="resetLayout">恢复默认</button>
    </div>
    <div class="overview-sortable">
    <div class="sort-block" :style="{ order: orderOf('kpi') }">
      <div v-if="layoutEdit" class="sort-ctrls">
        <button class="sort-btn" :disabled="orderOf('kpi') === 0" @click="moveBlock('kpi', -1)">↑</button>
        <button class="sort-btn" :disabled="orderOf('kpi') === blockOrder.length - 1" @click="moveBlock('kpi', 1)">↓</button>
      </div>
    <div class="kpi-row">
      <div class="app-card health-card">
        <div class="app-card-title">问答健康度
          <a-popover placement="bottomLeft" trigger="click">
            <template #content>
              <div class="health-doc">
                <div class="hd-title">健康度口径</div>
                <div>命中率 40%：100 − 无命中率</div>
                <div>引用率 20%：有引用标注占比</div>
                <div>满意率 30%：👍 / 全部反馈（无反馈按中性 88 计）</div>
                <div>体检 10%：正常 100 / 下滑 45 / 未跑 80</div>
                <div class="hd-foot">≥80 良好 · 60–79 需关注 · &lt;60 风险</div>
              </div>
            </template>
            <span class="card-sub" style="cursor:pointer">{{ rangeLabel }} · 4 项加权 <i class="hd-i">?</i></span>
          </a-popover>
        </div>
        <div class="health-body">
          <a-progress type="circle" :percent="health.score || 0" :size="76" :stroke-width="7"
                      :stroke-color="healthColor" :format="() => String(health.score || 0)" />
          <div class="health-side">
            <span class="app-pill" :class="healthPill">{{ healthText }}</span>
            <div v-if="compare && healthDelta !== null" class="health-delta" :class="healthDelta >= 0 ? 'up' : 'down'">
              {{ healthDelta >= 0 ? '▲ +' : '▼ ' }}{{ healthDelta }} 较上期
            </div>
            <div class="health-cap">满分 100</div>
          </div>
        </div>
        <div class="health-parts">
          <span>命中 <b>{{ health.parts?.hitRate ?? '—' }}%</b></span>
          <span>引用 <b>{{ health.parts?.citationRate ?? '—' }}%</b></span>
          <span>满意 <b>{{ health.parts?.likeRate ?? '—' }}{{ health.parts?.likeRate != null ? '%' : '' }}</b></span>
          <span>体检 <b>{{ checkupLabel }}</b></span>
        </div>
      </div>

      <div v-for="m in metrics" :key="m.key" class="app-card metric-card">
        <div class="metric-label">{{ m.label }}</div>
        <div class="metric-main">
          <div class="metric-num">{{ m.value }}<i v-if="m.unit" class="metric-unit">{{ m.unit }}</i></div>
          <span v-if="compare && m.deltaText" class="metric-delta" :class="m.deltaClass">{{ m.deltaText }}</span>
        </div>
        <div class="metric-foot">
          <svg class="spark" viewBox="0 0 100 30" preserveAspectRatio="none">
            <defs>
              <linearGradient :id="'sg-' + m.key" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0" :stop-color="m.color" stop-opacity=".2" />
                <stop offset="1" :stop-color="m.color" stop-opacity="0" />
              </linearGradient>
            </defs>
            <path :d="m.area" :fill="'url(#sg-' + m.key + ')'" />
            <path :d="m.line" fill="none" :stroke="m.color" stroke-width="1.6" stroke-linejoin="round" />
          </svg>
          <span class="metric-hint">{{ m.hint }}</span>
        </div>
      </div>
    </div>
    </div>

    <div class="sort-block" :style="{ order: orderOf('charts') }">
      <div v-if="layoutEdit" class="sort-ctrls">
        <button class="sort-btn" :disabled="orderOf('charts') === 0" @click="moveBlock('charts', -1)">↑</button>
        <button class="sort-btn" :disabled="orderOf('charts') === blockOrder.length - 1" @click="moveBlock('charts', 1)">↓</button>
      </div>
    <div class="chart-row">
      <div class="app-card">
        <div class="app-card-title">问答趋势
          <div class="legend">
            <span><i style="background:var(--app-accent)" />问答量</span>
            <span><i style="background:var(--app-ok)" />有引用</span>
            <span><i style="background:var(--app-warn)" />无命中</span>
          </div>
          <span class="card-sub" style="margin-left:auto">{{ rangeLabel }}</span>
        </div>
        <div ref="trendEl" class="echart trend" />
      </div>

      <div class="app-card">
        <div class="app-card-title">命中构成 <span class="card-sub">按问答条数</span></div>
        <div class="donut-wrap">
          <div ref="donutEl" class="echart donut" />
          <div class="donut-legend">
            <div class="dl-row"><i class="dl-dot" style="background:var(--app-accent)" />
              <div><div class="dl-t">有引用命中</div><div class="dl-s">{{ fmtInt(citedCount) }} 条</div></div>
              <b>{{ citationPct }}%</b>
            </div>
            <div class="dl-row"><i class="dl-dot" style="background:#e0a44a" />
              <div><div class="dl-t">无命中</div><div class="dl-s">{{ fmtInt(noHitCount) }} 条</div></div>
              <b>{{ summary.noHitRate || 0 }}%</b>
            </div>
          </div>
        </div>
        <div class="sat-block">
          <div class="sat-head"><span>反馈满意度</span><b>{{ fb.likeRate == null ? '暂无反馈' : fb.likeRate + '%' }}</b></div>
          <div class="sat-bar"><i :style="{ width: (fb.likeRate || 0) + '%' }" /><em /></div>
          <div class="sat-foot"><span>👍 {{ fb.likes || 0 }}</span><span>👎 {{ fb.dislikes || 0 }}</span></div>
        </div>
      </div>
    </div>
    </div>

    <div class="sort-block" :style="{ order: orderOf('tops') }">
      <div v-if="layoutEdit" class="sort-ctrls">
        <button class="sort-btn" :disabled="orderOf('tops') === 0" @click="moveBlock('tops', -1)">↑</button>
        <button class="sort-btn" :disabled="orderOf('tops') === blockOrder.length - 1" @click="moveBlock('tops', 1)">↓</button>
      </div>
    <div class="two-col">
      <div class="app-card">
        <div class="app-card-title">热门问题 TOP10 <span class="card-sub">点击下钻到执行记录</span></div>
        <div v-if="(summary.topQuestions || []).length" class="rank-list">
          <div v-for="(q, i) in summary.topQuestions" :key="q.question" class="rank-row" @click="drill(q.question)">
            <span class="rank-no" :class="{ top: i < 3 }">{{ i + 1 }}</span>
            <span class="rank-q" :title="q.question">{{ q.question }}</span>
            <div class="rank-bar"><i :style="{ width: barWidth(q.count, topMax) }" /></div>
            <span class="rank-c">{{ q.count }}</span>
          </div>
        </div>
        <a-empty v-else :image="false" description="该时间范围内暂无问答" />
      </div>

      <div class="app-card">
        <div class="app-card-title">无命中问题 TOP10 <span class="card-sub">建议补充知识库</span>
          <button class="app-link-btn" style="margin-left:auto" @click="showBadTraces">查看差评执行</button>
        </div>
        <div v-if="(summary.noHitQuestions || []).length" class="rank-list">
          <div v-for="(q, i) in summary.noHitQuestions" :key="q.question" class="rank-row has-act"
               @click="drill(q.question)">
            <span class="rank-no" :class="{ top: i < 3 }">{{ i + 1 }}</span>
            <span class="rank-q" :title="q.question">{{ q.question }}</span>
            <div class="rank-bar"><i class="warm" :style="{ width: barWidth(q.count, noHitMax) }" /></div>
            <span class="rank-c">{{ q.count }}</span>
            <button class="mini-link" @click.stop="openAdd({ question: q.question })">入库</button>
          </div>
        </div>
        <a-empty v-else :image="false" description="该时间范围内没有无命中问题" />
      </div>
    </div>
    </div>

    <div class="sort-block" :style="{ order: orderOf('checkup') }">
      <div v-if="layoutEdit" class="sort-ctrls">
        <button class="sort-btn" :disabled="orderOf('checkup') === 0" @click="moveBlock('checkup', -1)">↑</button>
        <button class="sort-btn" :disabled="orderOf('checkup') === blockOrder.length - 1" @click="moveBlock('checkup', 1)">↓</button>
      </div>
    <!-- 体检条：正常时只占一行，详情按需展开 -->
    <div class="app-card checkup-strip">
      <span class="checkup-dot" :class="checkupDot" />
      <b>检索质量 · {{ checkupLabel }}</b>
      <span class="checkup-meta">
        {{ checkup ? (checkup.caseCount ? '评估集 ' + checkup.caseCount + ' 题 · ' : '')
          + fmtTime(checkup.runTime) : '暂无体检记录 —— 生成评估集后次日自动跑，或点右侧「立即体检」' }}
      </span>
      <template v-if="checkMetrics.length">
        <span v-for="row in checkMetrics.slice(0, 3)" :key="row.name" class="chip">
          {{ row.short }} <b>{{ row.value }}</b>
          <span v-if="row.delta != null" :class="row.delta < 0 ? 'down' : (row.delta > 0 ? 'up' : 'flat')">
            {{ row.delta > 0 ? '▲+' : (row.delta < 0 ? '▼' : '') }}{{ row.delta }}%
          </span>
        </span>
      </template>
      <div class="checkup-acts">
        <button v-if="checkMetrics.length" class="app-link-btn" @click="checkupOpen = !checkupOpen">
          {{ checkupOpen ? '收起' : '详情' }}
        </button>
        <button class="app-btn ghost small" :disabled="checkLoading" @click="doAutoCheck">立即体检</button>
      </div>
    </div>
    <a-alert v-if="checkup?.paramsStale" type="warning" show-icon style="margin-top:8px"
             message="这份指标是在旧参数下测的" :description="paramsDriftText" />
    <div v-if="checkupOpen && checkMetrics.length" class="app-card">
      <a-table :data-source="checkMetrics" :columns="checkCols" size="small" row-key="name"
               :pagination="false" :locale="{ emptyText: '暂无指标' }" />
    </div>
    </div>

    <div class="sort-block" :style="{ order: orderOf('actions') }">
      <div v-if="layoutEdit" class="sort-ctrls">
        <button class="sort-btn" :disabled="orderOf('actions') === 0" @click="moveBlock('actions', -1)">↑</button>
        <button class="sort-btn" :disabled="orderOf('actions') === blockOrder.length - 1" @click="moveBlock('actions', 1)">↓</button>
      </div>
    <!-- 待办闭环：差评 / 缺口 / 待标注三源合一 -->
    <div class="app-card">
      <div class="app-card-title aq-title">
        待办闭环 <span class="card-sub">差评 / 知识缺口 / 待标注合并，处置后就地减少</span>
        <div class="aq-progress">
          <div class="aq-track"><i :style="{ width: closedPct + '%' }" /></div>
          <span>本周已闭环 <b>{{ counts.closedThisWeek || 0 }}</b> / {{ (counts.closedThisWeek || 0) + (counts.total || 0) }}</span>
        </div>
      </div>
      <div class="aq-chips">
        <button v-for="c in aqChips" :key="c.key" class="aq-chip" :class="{ on: aqFilter === c.key }"
                @click="aqFilter = c.key">{{ c.label }} {{ c.count }}</button>
      </div>
      <div v-if="filteredActions.length">
        <div v-for="(row, i) in filteredActions" :key="row.type + '-' + i" class="aq-row">
          <span class="src" :class="row.type">{{ srcLabel(row.type) }}</span>
          <div class="aq-main">
            <div class="aq-q" :title="row.question">{{ row.question }}</div>
            <div class="aq-meta">{{ row.meta }}<template v-if="row.at"> · {{ fmtAgo(row.at) }}</template></div>
          </div>
          <div class="aq-acts">
            <template v-if="row.type === 'bad'">
              <a-tooltip :title="(row.knowledgeIds || []).length ? '加入评估集（问题→引用过的知识块）' : '该轮无引用块，无法加入评估集'">
                <button class="app-link-btn" :disabled="!(row.knowledgeIds || []).length" @click="addToEval(row)">加入评估集</button>
              </a-tooltip>
              <button class="app-link-btn" @click="openAdd({ question: row.question, answer: row.answer })">补知识块</button>
            </template>
            <template v-else-if="row.type === 'gap'">
              <button class="app-link-btn" @click="openAdd({ question: row.question })">入库</button>
              <button class="app-link-btn" @click="drill(row.question)">看执行</button>
            </template>
            <template v-else>
              <button class="app-link-btn"
                      @click="openLabel({ id: row.sampleId, qaLogId: row.qaLogId, question: row.question, answerSummary: row.answerSummary })">标注回流</button>
              <button class="app-link-btn danger" @click="doDismiss({ id: row.sampleId })">忽略</button>
            </template>
          </div>
        </div>
      </div>
      <a-empty v-else :image="false" :description="counts.total ? '当前筛选下没有待处理项' : '这个时间范围内没有待处理项'" />
    </div>
    </div>
    </div>
  </a-spin>
</template>

<script setup>
// 页签子组件：上下文由父页 provide('dashCtx') 交出（键清单见 ./dashCtx.js）。
// 解构出的仍是 ref（父页传的是普通对象），模板顶层自动解包，读写与写在父页时一致。
import { inject } from 'vue'

const dashCtx = inject('dashCtx')
const { alerts, alertsClosed, layoutEdit, blockOrder, orderOf, moveBlock, resetLayout, rangeLabel, compare, summary, health, healthColor, healthPill, healthText, healthDelta, checkupLabel, metrics, fb, citedCount, noHitCount, citationPct, topMax, noHitMax, barWidth, fmtInt, fmtTime, fmtAgo, counts, aqChips, aqFilter, filteredActions, closedPct, srcLabel, checkup, checkupOpen, checkLoading, checkupDot, checkMetrics, checkCols, paramsDriftText, doAutoCheck, overviewLoading, goAlert, drill, showBadTraces, openAdd, openLabel, doDismiss, addToEval,
  // 图表容器：模板 ref 必须落到父页传下来的同一条 ref 上，否则父页 renderTrend 拿到 null，
  // 趋势图与命中构成永远空白（与执行记录/费用两页签同一写法）
  trendEl, donutEl } = dashCtx
</script>
<style scoped src="./DashboardPage.css"></style>
