<template>
  <!-- 总览：统计条 + 质量概况 + 智能体门禁表 + 最近回归 / 需要处理 -->
  <div class="app-page-head">
    <h3 class="app-page-title">智能体评测</h3>
    <a-input v-model:value="kw" size="small" class="kw" placeholder="搜索智能体" allow-clear>
      <template #prefix><search-outlined class="ic" /></template>
    </a-input>
    <a-button size="small" type="primary" @click="openCreateSuite()">
      <template #icon><plus-outlined /></template>新建评测集
    </a-button>
  </div>

  <div class="app-page-body">
    <a-spin :spinning="loadingSummary">
      <!-- 统计条 -->
      <div class="stat-row">
        <div class="app-card stat">
          <span class="lab">已建立评测集</span>
          <span class="val">{{ s.suiteCount ?? '—' }}<em>/ {{ s.agentCount ?? '—' }} 个智能体</em></span>
          <span class="sub">{{ (s.agentCount ?? 0) - (s.suiteCount ?? 0) || '0' }} 个智能体尚未建立</span>
        </div>
        <div class="app-card stat">
          <span class="lab">本周回归</span>
          <span class="val">{{ s.weekRuns ?? 0 }}<em>次</em></span>
          <span class="sub good">近 7 天累计运行</span>
        </div>
        <div class="app-card stat">
          <span class="lab">平均通过率</span>
          <span class="val">{{ s.avgPassRate == null ? '—' : pct(s.avgPassRate) }}</span>
          <span class="sub" :class="(s.avgPassRateDelta ?? 0) >= 0 ? 'good' : 'bad'">
            {{ s.avgPassRateDelta == null ? '暂无可比的上版' : '较上版 ' + signed(s.avgPassRateDelta) + 'pp' }}</span>
        </div>
        <div class="app-card stat">
          <span class="lab">低于门槛</span>
          <span class="val" :class="{ danger: (s.belowCount ?? 0) > 0 }">{{ s.belowCount ?? 0 }}<em>个</em></span>
          <span class="sub" :class="{ bad: (s.belowCount ?? 0) > 0 }">{{ belowNames || '没有低于门槛的智能体' }}</span>
        </div>
      </div>

      <!-- 质量概况条 -->
      <div class="app-card quality-strip">
        <div class="qs-cell">
          <div>
            <div class="qs-lab">门禁分布</div>
            <div class="qs-items">
              <span class="qs-item"><i class="dot ok"></i>达标 <b>{{ s.distribution?.pass ?? 0 }}</b></span>
              <span class="qs-item"><i class="dot warn"></i>有变更 <b>{{ s.distribution?.changed ?? 0 }}</b></span>
              <span class="qs-item"><i class="dot err"></i>低于门槛 <b>{{ s.distribution?.below ?? 0 }}</b></span>
              <span class="qs-item"><i class="dot grey"></i>未评测 <b>{{ (s.distribution?.unevaluated ?? 0) + (s.distribution?.none ?? 0) }}</b></span>
              <span class="qs-item"><i class="dot blue"></i>运行中 <b>{{ s.distribution?.running ?? 0 }}</b></span>
            </div>
          </div>
        </div>
        <div class="qs-trend">
          <div class="qs-lab">近 6 周平均通过率</div>
          <svg viewBox="0 0 400 42" preserveAspectRatio="none" class="spark">
            <polygon :points="sparkArea" fill="var(--app-accent-weak)" opacity=".75"></polygon>
            <polyline :points="sparkLine" fill="none" stroke="var(--app-accent)" stroke-width="1.6"></polyline>
          </svg>
        </div>
        <div class="qs-note">
          <div class="t">本周回归 <b>{{ s.weekRuns ?? 0 }}</b> 次 · 全部智能体 {{ s.agentCount ?? 0 }} 个</div>
          <div class="s">评测消耗单列在「使用统计 · 智能体评测」</div>
        </div>
      </div>

      <!-- 智能体门禁表 -->
      <div class="app-card tbl-card">
        <a-table size="small" :data-source="filteredRows" :pagination="false" row-key="agentId"
                 :locale="{ emptyText: '还没有可见的智能体' }">
          <a-table-column key="name" title="智能体" :width="230">
            <template #default="{ record }">
              <span class="agent-cell">
                <!-- 评测 summary 行的图标字段叫 agentIcon，AgentAvatar 读 icon——调用侧对齐字段名 -->
                <AgentAvatar :agent="{ icon: record.agentIcon, isBuiltin: record.isBuiltin }" :size="22" />
                <span class="agent-name">{{ record.agentName }}</span>
                <span class="agent-sub">v{{ record.agentVersion ?? '—' }}{{ record.isBuiltin === 1 ? ' · 内置' : '' }}</span>
              </span>
            </template>
          </a-table-column>
          <a-table-column key="cases" title="评测集" :width="86">
            <template #default="{ record }">
              <span v-if="record.caseCount != null">{{ record.caseCount }} 条</span>
              <span v-else class="muted">未建立</span>
            </template>
          </a-table-column>
          <a-table-column key="rate" title="最近通过率" :width="150">
            <template #default="{ record }">
              <template v-if="record.lastRun?.passRate != null">
                <span class="bar" :class="barClass(record.lastRun.passRate, record.gate?.thresholdRate)"><i :style="{ width: Math.min(100, record.lastRun.passRate) + '%' }"></i></span>
                <span :class="rateClass(record)">{{ pct(record.lastRun.passRate) }}</span>
              </template>
              <span v-else-if="record.gate?.gate === 'running'" class="muted">
                <span class="bar blue"><i :style="{ width: runProgress(record) + '%' }"></i></span>{{ runProgressText(record) }}
              </span>
              <span v-else class="muted">—</span>
            </template>
          </a-table-column>
          <a-table-column key="delta" title="较上版" :width="86">
            <template #default="{ record }">
              <span v-if="record.deltaRate != null" :class="record.deltaRate >= 0 ? 'cell-good' : 'cell-bad'">{{ signed(record.deltaRate) }}</span>
              <span v-else class="muted">—</span>
            </template>
          </a-table-column>
          <a-table-column key="time" title="最近运行" :width="150">
            <template #default="{ record }">
              <span v-if="record.gate?.gate === 'running'" class="muted">正在运行 · {{ runProgressText(record) }}</span>
              <span v-else-if="record.lastRun" class="muted">{{ shortTime(record.lastRun.finishedAt) }}</span>
              <span v-else class="muted">—</span>
            </template>
          </a-table-column>
          <a-table-column key="gate" title="门禁状态" :width="120">
            <template #default="{ record }">
              <span class="pill" :class="gateClass(record.gate?.gate)">{{ gateText(record.gate?.gate) }}</span>
            </template>
          </a-table-column>
          <a-table-column key="ops" title="操作" :width="150">
            <template #default="{ record }">
              <template v-if="record.gate?.gate === 'running'">
                <a class="link" @click="cancelRunOf(record)">取消</a>
                <a class="link" @click="openAgent(record.agentId)">详情</a>
              </template>
              <template v-else-if="record.gate?.gate === 'none'">
                <a class="link" @click="openAgent(record.agentId, 'suite')">建立评测集</a>
              </template>
              <template v-else>
                <a class="link" @click="confirmRunOf(record)">运行回归</a>
                <a class="link" @click="openAgent(record.agentId)">详情</a>
              </template>
            </template>
          </a-table-column>
        </a-table>
      </div>

      <!-- 底部两栏 -->
      <div class="bottom-grid">
        <div class="app-card mini-card">
          <div class="h">最近回归<span class="more"><a class="link" @click="focusFirstRunningOrFirst">全部运行</a></span></div>
          <div v-if="!s.recentRuns?.length" class="empty-line">还没有运行记录</div>
          <div v-for="r in s.recentRuns" :key="r.id" class="mini-row">
            <span class="name">{{ r.agentName }} · v{{ r.agentVersion ?? '—' }}</span>
            <span class="meta">{{ r.total ?? '—' }} 条{{ r.finishedAt ? ' · ' + shortTime(r.finishedAt) : ' · 进行中' }}</span>
            <span :class="r.status === 'succeeded' ? (r.passRate >= (r._th ?? 80) ? 'cell-good' : 'cell-bad') : 'muted'">
              {{ r.status === 'succeeded' ? pct(r.passRate) : runStatusText(r.status) }}</span>
            <span class="pill mini" :class="gateClass(runGate(r))">{{ gateText(runGate(r)) }}</span>
          </div>
        </div>
        <div class="app-card mini-card">
          <div class="h">需要处理<span class="more"><span class="pill plain mini">{{ s.todos?.length ?? 0 }} 项</span></span></div>
          <div v-if="!s.todos?.length" class="empty-line">一切正常，没有需要处理的项</div>
          <div v-for="(t, i) in s.todos" :key="i" class="mini-row">
            <span class="name">{{ t.agentName }}</span>
            <span class="meta">{{ t.text }}</span>
            <a class="link" @click="openAgent(t.agentId, t.kind === 'none' ? 'suite' : '')">{{ t.kind === 'none' ? '去建立' : '去运行' }}</a>
          </div>
        </div>
      </div>

      <div class="foot-note">
        <span>门禁判定：通过率 ≥ 套件门槛且无 0 分严重失败；新建套件默认不设门槛，门槛在套件设置里随时可调。</span>
        <span class="sp"></span>
        <span>评测默认只读，不执行需要人工确认的工具</span>
        <a class="link" @click="toggleHelp()">查看评测口径</a>
      </div>
      <div v-if="helpOpen" class="app-card help-card">
        <ul>
          <li><b>评测集</b>：一个智能体一套，用例 = 问题 + 期望引用（知识块/文档）。可手动添加，也可「从会话采样」——只采有知识块/文档引用的轮次，差评优先，把该轮实际引用当作期望引用。</li>
          <li><b>运行回归</b>：每条用例跑一轮<b>真实问答</b>（检索、人设、工具、引用与网页问答完全一致），需人工确认的工具按拒绝处理，评测只读。</li>
          <li><b>指标</b>：综合分 = 引用召回×40% + 忠实度×30% + 相关性×30%（无期望引用按 0/50/50）。通过 = 综合分 ≥ 套件通过分且有期望引用时命中 ≥ 1 条。忠实度/相关性由评判模型打分，<b>模型判定仅供参考</b>；未配置评判模型时只按引用召回计分。</li>
          <li><b>忠实度口径</b>：按用例分档——<b>考知识库</b>（strict）要求事实断言有资料/工具结果依据；<b>考开放</b>（open）只判与资料/工具结果矛盾或明显错误，常识不要求出处。默认自动：有期望引用→考知识库，无→考开放，可在用例编辑里改。</li>
          <li><b>门禁</b>：保存智能体时若有变更未评测或低于门槛，会弹「保存前检查」——默认提示，管理员可在设置页（维护 · agentEval）改为阻断。</li>
        </ul>
      </div>
    </a-spin>
  </div>
</template>

<script setup>
// @ts-check
// 总览视图（从 AgentEvalPage.vue 抽出）：只负责展示，状态与动作全部由页面通过
// aePageCtx 提供——它是装配层的一部分，不是独立业务单元。

import { inject } from 'vue'
import { SearchOutlined, PlusOutlined } from '@ant-design/icons-vue'
import AgentAvatar from '../../components/AgentAvatar.vue'

const ctx = inject('aePageCtx')
const {
  kw, loadingSummary, s, helpOpen, openCreateSuite, toggleHelp,
  pct, signed, belowNames, sparkArea, sparkLine, filteredRows,
  barClass, rateClass, runProgress, runProgressText, shortTime,
  gateClass, gateText, runGate, runStatusText,
  cancelRunOf, openAgent, confirmRunOf, focusFirstRunningOrFirst
} = ctx
</script>

<style scoped src="./AgentEvalPage.css"></style>
