<template>
  <!-- 详情：面包屑 + 概览卡 + 趋势 + 页内三页签（本次结果 / 历史运行 / 评测集） -->
  <div class="crumb">
    <a class="back" @click="closeAgent"><left-outlined /> 评测总览</a>
    <span class="sep">/</span>
    <span>{{ agentRow?.agentName || currentAgentId }}</span>
  </div>
  <div class="detail-head">
    <AgentAvatar :agent="{ icon: agentRow?.agentIcon, isBuiltin: agentRow?.isBuiltin }" :size="38" />
    <div class="dh-main">
      <div class="dh-title">{{ agentRow?.agentName || currentAgentId }}
        <span class="pill plain mini">v{{ agentRow?.agentVersion ?? gate?.agentVersion ?? '—' }}</span>
        <span class="pill mini" :class="gateClass(gate?.gate)">{{ gateText(gate?.gate) }}</span>
      </div>
      <div class="dh-sub">
        {{ suiteInfo?.caseCount ?? 0 }} 条用例 · 门槛 {{ pct(suiteInfo?.suite?.thresholdRate) }}
        <template v-if="detail?.run"> · 最近运行 {{ shortTime(detail.run.finishedAt || detail.run.startedAt) }}</template>
      </div>
    </div>
    <div class="dh-acts">
      <a-button size="small" @click="switchTab('suite')">评测集</a-button>
      <a-button size="small" :disabled="succeededRuns.length < 1" @click="openCompare()">对比版本</a-button>
      <a-button size="small" type="primary" :loading="starting" @click="confirmRunOf()">运行回归</a-button>
    </div>
  </div>

  <div class="app-page-body">
    <a-spin :spinning="loadingDetail">
      <!-- 概览卡 -->
      <div class="sum-grid">
        <div class="app-card score-card">
          <span class="lab">最近综合分</span>
          <span class="score" :class="scoreTone(detail?.run?.avgScore)">{{ num1(detail?.run?.avgScore) }}</span>
          <span class="sub">召回 {{ num0(avgOf('recall')) }} · 忠实 {{ num0(dimAvg('faithfulness')) }} · 相关 {{ num0(dimAvg('relevance')) }}</span>
        </div>
        <div class="app-card mini-stat">
          <span class="lab">通过率</span>
          <span class="val" :class="detail?.run?.passRate != null && gate?.gate === 'below' ? 'danger' : ''">{{ pct(detail?.run?.passRate) }}</span>
          <span class="sub">{{ detail?.run?.passed ?? '—' }} / {{ detail?.run?.total ?? '—' }} 条通过 · 门槛 {{ pct(gate?.thresholdRate) }}</span>
        </div>
        <div class="app-card mini-stat">
          <span class="lab">平均耗时</span>
          <span class="val">{{ secs(detail?.run?.avgLatencyMs) }}</span>
          <span class="sub">按最近一次运行</span>
        </div>
        <div class="app-card mini-stat">
          <span class="lab">本次消耗</span>
          <span class="val">{{ tokens(detail?.run?.totalTokens) }}</span>
          <span class="sub">{{ detail?.run?.judgeModel ? '评判 ' + judgeShort : '未配置评判模型 · 仅按引用召回计分' }}</span>
        </div>
        <div class="app-card gate-card" :class="gateCardClass(gate?.gate)">
          <div class="row1"><span class="pill mini" :class="gateClass(gate?.gate)">{{ gateText(gate?.gate) }}</span>
            <span class="row1t">{{ gateCardText(gate?.gate) }}</span></div>
          <div class="row2">通过率 ≥ <b>{{ pct(gate?.thresholdRate) }}</b> 且无 0 分严重失败 → 达标<template v-if="gate?.lastRun">；上次运行 v{{ gate.lastRun.agentVersion }} · {{ pct(gate.lastRun.passRate) }}</template></div>
        </div>
      </div>

      <!-- 趋势 -->
      <div class="app-card trend-card">
        <div class="trend-head">
          <span class="t">近 {{ trendRuns.length || 0 }} 次回归</span>
          <span class="s">通过率趋势 · 只统计成功运行</span>
          <span class="sp"></span>
          <div class="legend"><span><i class="dot ok"></i>达标</span><span><i class="dot err"></i>低于门槛</span></div>
        </div>
        <div v-if="trendRuns.length > 1" ref="trendEl" class="trend-chart"></div>
        <div v-else class="trend-empty">成功运行满 2 次后展示趋势</div>
      </div>

      <!-- 页内 Tab -->
      <div class="inner-tabs">
        <span class="inner-tab" :class="{ on: innerTab === 'results' }" @click="switchTab('results')">
          本次结果 <span class="cnt">{{ detail?.results?.length ?? 0 }}</span></span>
        <span class="inner-tab" :class="{ on: innerTab === 'history' }" @click="switchTab('history')">
          历史运行 <span class="cnt">{{ runsTotal }}</span></span>
        <span class="inner-tab" :class="{ on: innerTab === 'suite' }" @click="switchTab('suite')">
          评测集 <span class="cnt">{{ suiteInfo?.cases?.length ?? 0 }}</span></span>
        <span class="sp"></span>
        <template v-if="innerTab === 'results'">
          <span class="chip" :class="{ on: failOnly }" @click="toggleFailOnly()">仅失败 {{ failCount }}</span>
        </template>
      </div>

      <!-- 本次结果 -->
      <div v-if="innerTab === 'results'" class="app-card tbl-card results-card">
        <a-table size="small" :data-source="resultRows" :pagination="false" row-key="id"
                 :expand-row-by-click="true" :default-expand-all-rows="false"
                 :row-class-name="r => (r.passed === 1 ? 'row' : 'row fail')"
                 :locale="{ emptyText: '还没有运行结果——点右上「运行回归」跑一次' }">
          <a-table-column key="q" title="用例" :ellipsis="true">
            <template #default="{ record }"><span class="q">{{ record.question }}</span></template>
          </a-table-column>
          <a-table-column key="score" title="综合分" :width="84">
            <template #default="{ record }">
              <span :class="record.passed === 1 ? 'cell-strong' : 'cell-bad'">{{ num0(record.score) }}</span>
            </template>
          </a-table-column>
          <a-table-column key="recall" title="引用召回" :width="96">
            <template #default="{ record }">
              <span v-if="record.recall != null" :class="record.recall >= 1 ? 'cell-good' : (record.recall > 0 ? '' : 'cell-bad')">
                {{ record._hit }}/{{ record._expected }}</span>
              <span v-else class="muted">—</span>
            </template>
          </a-table-column>
          <a-table-column key="faith" title="忠实度" :width="84">
            <template #default="{ record }"><span :class="dimClass(record.faithfulness)">{{ num0(record.faithfulness) }}</span></template>
          </a-table-column>
          <a-table-column key="rel" title="相关性" :width="84">
            <template #default="{ record }"><span :class="dimClass(record.relevance)">{{ num0(record.relevance) }}</span></template>
          </a-table-column>
          <a-table-column key="lat" title="耗时" :width="80">
            <template #default="{ record }"><span class="muted">{{ record._secs }}</span></template>
          </a-table-column>
          <a-table-column key="st" title="状态" :width="82">
            <template #default="{ record }">
              <span class="pill mini" :class="record.passed === 1 ? 'ok' : 'err'">{{ record.passed === 1 ? '通过' : '失败' }}</span>
            </template>
          </a-table-column>
          <template #expandedRowRender="{ record }">
            <div class="detail-inner">
              <div class="detail-col grow">
                <div class="k">失败原因</div>
                <div class="v" :class="{ reason: record.passed !== 1 }">{{ record.failureReason || '无——本轮通过' }}</div>
                <div class="k" style="margin-top:10px">评判摘要
                  <span v-if="record.judgeMode" class="tag" style="margin-left:6px">{{ record.judgeMode === 'open' ? '考开放' : '考知识库' }}</span>
                </div>
                <div class="v">{{ record.judgeNote || '未配置评判模型，仅按引用命中计分' }}</div>
              </div>
              <div class="detail-col">
                <div class="k">期望引用 · {{ record._expected || 0 }} 条</div>
                <template v-if="record._expectedRefs?.length">
                  <div v-for="r in record._expectedRefs" :key="r.id" class="src-row">
                    <span class="tag">{{ r.kind === 'doc' ? '文档' : '知识块' }}</span>{{ refTitle(r.id) }}
                    <span v-if="!record._hitIds.includes(r.id)" class="miss">未命中</span>
                    <span v-else class="hit">已命中</span>
                  </div>
                </template>
                <div v-else class="v muted">该用例没有设置期望引用</div>
                <div class="k" style="margin-top:10px">实际引用 · {{ record._actualRefs.length }} 条</div>
                <div v-if="record._actualRefs.length">
                  <div v-for="(r, i) in record._actualRefs" :key="i" class="src-row"><span class="tag">来源</span>{{ r }}</div>
                </div>
                <div v-else class="v muted">本轮没有引用任何知识库内容</div>
              </div>
            </div>
          </template>
        </a-table>
      </div>

      <!-- 历史运行 -->
      <div v-if="innerTab === 'history'" class="app-card tbl-card">
        <a-table size="small" :data-source="runsRows" :pagination="{ total: runsTotal, pageSize: runsSize, current: runsPage, size: 'small', onChange: p => { runsPage = p; loadRuns() } }"
                 row-key="id" :locale="{ emptyText: '还没有运行历史' }">
          <a-table-column key="v" title="版本" :width="80">
            <template #default="{ record }"><span>v{{ record.agentVersion ?? '—' }}</span></template>
          </a-table-column>
          <a-table-column key="trigger" title="触发" :width="90">
            <template #default="{ record }"><span class="muted">{{ triggerText(record.trigger) }}</span></template>
          </a-table-column>
          <a-table-column key="pass" title="通过" :width="110">
            <template #default="{ record }">
              <span v-if="record.status === 'succeeded'">{{ record.passed ?? '—' }}/{{ record.total ?? '—' }}</span>
              <span v-else class="muted">{{ runStatusText(record.status) }}</span>
            </template>
          </a-table-column>
          <a-table-column key="rate" title="通过率" :width="100">
            <template #default="{ record }">
              <span v-if="record.passRate != null" :class="record.passRate >= (suiteInfo?.suite?.thresholdRate ?? 80) ? 'cell-good' : 'cell-bad'">{{ pct(record.passRate) }}</span>
              <span v-else class="muted">—</span>
            </template>
          </a-table-column>
          <a-table-column key="score" title="平均分" :width="90">
            <template #default="{ record }"><span>{{ num1(record.avgScore) }}</span></template>
          </a-table-column>
          <a-table-column key="time" title="完成时间" :width="150">
            <template #default="{ record }"><span class="muted">{{ shortTime(record.finishedAt || record.startedAt) }}</span></template>
          </a-table-column>
          <a-table-column key="ops" title="操作" :width="130">
            <template #default="{ record }">
              <a v-if="record.status === 'succeeded' || record.resultsKept" class="link" @click="viewRun(record.id)">查看结果</a>
              <a v-if="record.status === 'running'" class="link" @click="doCancelRun(record.id)">取消</a>
            </template>
          </a-table-column>
        </a-table>
      </div>

      <!-- 评测集 -->
      <div v-if="innerTab === 'suite'" class="suite-wrap">
        <div class="app-card suite-set">
          <div class="ss-title">套件设置
            <span v-if="pendingCount" class="pill warn mini" style="margin-left:8px">待复核 {{ pendingCount }} 条 · 展开核对后采纳</span>
          </div>
          <div class="ss-form">
            <label>通过率门槛(%) <a-input-number v-model:value="suiteForm.thresholdRate" :min="0" :max="100" size="small" /></label>
            <label>单条通过分 <a-input-number v-model:value="suiteForm.passScore" :min="0" :max="100" size="small" /></label>
            <a-button size="small" :disabled="!suiteInfo?.suite" @click="saveSuiteSettings">保存设置</a-button>
            <span class="sp"></span>
            <template v-if="suiteInfo?.suite">
              <a-input-number v-model:value="sampleCount" :min="1" :max="50" size="small" style="width:70px" />
              <a-checkbox v-model:checked="sampleOnlyBad" style="font-size:12px">只要差评</a-checkbox>
              <a-button size="small" :loading="sampling" @click="doSample">从会话采样</a-button>
              <a-button size="small" @click="openCaseEditor()">+ 新增用例</a-button>
            </template>
          </div>
          <div v-if="!suiteInfo?.suite" class="ss-empty">
            还没有评测集。<a class="link" @click="doCreateSuite">创建评测集</a>（门槛默认 {{ suiteForm.thresholdRate }}%），然后「从会话采样」或手动加用例。
          </div>
        </div>
        <div class="app-card tbl-card">
          <a-table size="small" :data-source="suiteInfo?.cases || []" :pagination="suiteInfo?.cases?.length > 10 ? { pageSize: 10, size: 'small' } : false"
                   row-key="id" :locale="{ emptyText: '评测集为空——从会话采样（待复核）或手动新增' }">
            <a-table-column key="q" title="用例" :ellipsis="true">
              <template #default="{ record }"><span class="q">{{ record.question }}</span></template>
            </a-table-column>
            <a-table-column key="exp" title="期望引用" :width="90">
              <template #default="{ record }">{{ expectedCount(record) || '—' }}</template>
            </a-table-column>
            <a-table-column key="jm" title="口径" :width="76">
              <template #default="{ record }"><span class="muted">{{ caseModeText(record) }}</span></template>
            </a-table-column>
            <a-table-column key="src" title="来源" :width="96">
              <template #default="{ record }"><span class="muted">{{ sourceText(record.source) }}</span></template>
            </a-table-column>
            <a-table-column key="en" title="状态" :width="76">
              <template #default="{ record }">
                <span v-if="record.reviewStatus === 'pending'" class="pill mini warn">待复核</span>
                <span v-else class="pill mini" :class="record.enabled === 1 ? 'ok' : 'muted'">{{ record.enabled === 1 ? '启用' : '停用' }}</span>
              </template>
            </a-table-column>
            <a-table-column key="ops" title="操作" :width="130">
              <template #default="{ record }">
                <template v-if="record.reviewStatus === 'pending'">
                  <a class="link" @click="adoptCase(record)">采纳</a>
                  <a class="link" @click="openCaseEditor(record)">编辑</a>
                  <a class="link danger" @click="removeCase(record)">丢弃</a>
                </template>
                <template v-else>
                  <a class="link" @click="openCaseEditor(record)">编辑</a>
                  <a class="link" @click="toggleCase(record)">{{ record.enabled === 1 ? '停用' : '启用' }}</a>
                  <a class="link danger" @click="removeCase(record)">删除</a>
                </template>
              </template>
            </a-table-column>
            <template #expandedRowRender="{ record }">
              <div class="detail-inner">
                <div class="detail-col grow">
                  <template v-if="prefixOf(record).length">
                    <div class="k">前文回放 · {{ prefixOf(record).length }} 轮（评测时前置进模型语境）
                      <template v-if="prefixEdited(record)">
                        <a class="link" style="margin-left:8px" @click="savePrefixTrim(record)">保存裁剪</a>
                        <a class="link" style="margin-left:6px" @click="resetPrefixTrim(record)">还原</a>
                      </template>
                    </div>
                    <div v-for="(t, i) in prefixOf(record)" :key="i" class="src-row">
                      <span class="tag">{{ t.role === 'user' ? '用户' : '助手' }}</span>
                      <span class="prefix-content" :title="t.content">{{ t.content }}</span>
                      <a class="link danger" @click="trimPrefix(record, i)">移除</a>
                    </div>
                  </template>
                  <div class="k" style="margin-top:10px">原轮回答（采样快照）<span v-if="record.reviewStatus === 'pending'" class="tag" style="margin-left:6px">复核依据</span></div>
                  <div class="v origin-answer">{{ originAnswer(record) || '手动用例，无原轮快照' }}</div>
                </div>
                <div class="detail-col">
                  <div class="k">期望引用 · {{ expectedCount(record) }} 条</div>
                  <template v-if="expectedCount(record)">
                    <div v-for="id in expectedIds(record)" :key="id" class="src-row"><span class="tag">引用</span>{{ refTitle(id) }}</div>
                  </template>
                  <div v-else class="v muted">无期望引用</div>
                </div>
              </div>
            </template>
          </a-table>
        </div>
      </div>
    </a-spin>
  </div>
</template>

<script setup>
// @ts-check
// 详情视图（从 AgentEvalPage.vue 抽出）：面包屑、概览卡、趋势容器、三个页内页签。
// 只负责展示与转发点击；数据与动作全部来自页面 provide 的 aePageCtx。

import { inject } from 'vue'
import { LeftOutlined } from '@ant-design/icons-vue'
import AgentAvatar from '../../components/AgentAvatar.vue'

const ctx = inject('aePageCtx')
const {
  agentRow, currentAgentId, gate, detail, suiteInfo, runsRows, runsTotal, runsPage, runsSize,
  loadingDetail, starting, innerTab, failOnly, suiteForm, compareOpen, succeededRuns,
  pendingCount, sampleCount, sampleOnlyBad, sampling, trendRuns, trendEl,
  closeAgent, openAgent, switchTab, loadRuns, viewRun, doCancelRun, confirmRunOf,
  saveSuiteSettings, doSample, doCreateSuite, openCaseEditor, saveCase,
  adoptCase, removeCase, toggleCase, savePrefixTrim, resetPrefixTrim, trimPrefix,
  prefixOf, prefixEdited, originAnswer, expectedIds, expectedCount, caseModeText,
  refTitle, avgOf, dimAvg, resultRows, failCount, judgeShort,
  openCompare, toggleFailOnly,
  pct, num0, num1, secs, tokens, shortTime, dimClass, scoreTone,
  runStatusText, triggerText, sourceText, gateClass, gateText, gateCardClass, gateCardText
} = ctx
</script>

<style scoped src="./AgentEvalPage.css"></style>
