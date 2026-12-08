<template>
  <!-- 定时任务列表：页头统计 / 筛选 / 即将运行 / 卡片列表 / 批量栏 / 撤销条 -->
  <div class="app-page sched-page">
<div class="app-page-head">
  <span class="head-stats">
    共 <b>{{ stats.total }}</b> 个任务 · 启用 <b>{{ stats.enabled }}</b>
    · 今日已跑 <b>{{ stats.todayRuns }}</b><span class="slash">/</span>待跑 <b>{{ stats.todayDue }}</b>
    · 近 7 天 <b>{{ stats.runs7d }}</b> 次 · 成功率 <b>{{ rateText }}</b>
  </span>
  <span v-if="attentionCount" class="attn-chip" role="button" tabindex="0"
        @click="setFilter('attention')" @keydown.enter="setFilter('attention')">
    <warning-outlined /> {{ attentionCount }} 个需关注
  </span>
  <div class="head-r">
    <a-input v-model:value="keyword" class="sched-search" size="small" allow-clear
             placeholder="搜索名称或指令">
      <template #prefix><search-outlined /></template>
    </a-input>
    <a-tooltip title="刷新">
      <button class="app-icon-btn" :disabled="loading" @click="load()"><reload-outlined /></button>
    </a-tooltip>
    <button class="app-btn" @click="openCreate()"><plus-outlined /> 新建任务</button>
    <div v-if="rows.length" class="batch-group">
      <button class="app-btn ghost small" :class="{ 'batch-on': batchMode }" @click="toggleBatchMode">
        {{ batchMode ? '退出管理' : '批量管理' }}
      </button>
    </div>
  </div>
</div>

<div class="filter-row">
  <button v-for="f in filters" :key="f.key" class="fchip" :class="{ on: statusFilter === f.key, warn: f.warn }"
          @click="setFilter(f.key)">
    {{ f.label }} <b>{{ f.count }}</b>
  </button>
  <a-dropdown :trigger="['click']" class="sort-dd">
    <button class="sort">{{ sortLabel }} <down-outlined /></button>
    <template #overlay>
      <a-menu @click="({ key }) => { sortBy = key }">
        <a-menu-item key="next">按下次运行</a-menu-item>
        <a-menu-item key="last">按最近执行</a-menu-item>
        <a-menu-item key="created">按创建时间</a-menu-item>
      </a-menu>
    </template>
  </a-dropdown>
</div>

<div class="app-page-body">
  <div v-if="nextRail.length" class="rail">
    <span class="lbl"><clock-circle-outlined /> 接下来</span>
    <template v-for="(r, i) in nextRail" :key="r.id">
      <span v-if="i" class="sep">·</span>
      <span class="rail-item">
        <span class="when">{{ nextLabel(r.nextRunAt, true) }}</span>
        <b>{{ r.name }}</b>
        <span class="rel">{{ relative(r.nextRunAt) }}</span>
      </span>
    </template>
    <span class="rail-all">共 {{ nextRail.length }} 条即将运行</span>
  </div>

  <a-spin :spinning="loading">
    <div v-if="!rows.length && !loading" class="app-card sched-empty">
      <p class="empty-title">还没有定时任务</p>
      <p class="head-hint-plain">选一个模板开始，也可以从空白建一条；到点自动执行，结果写进任务专属会话</p>
      <div class="tpl-grid">
        <button v-for="t in TEMPLATES.filter(x => !x.blank)" :key="t.key" class="tpl-card" @click="openCreate(t)">
          <span class="tpl-icon"><component :is="t.icon" /></span>
          <span class="tpl-name">{{ t.label }}</span>
          <span class="tpl-desc">{{ t.desc }}</span>
        </button>
      </div>
    </div>

    <div v-else-if="filteredRows.length" class="sched-list">
      <div v-for="r in filteredRows" :key="r.id" class="sched-card"
           :class="cardClass(r)" :title="batchMode ? '点击选择' : '点击查看执行历史'"
           @click="batchMode ? toggleSelect(r.id) : openRuns(r)">
        <div class="tc-top">
          <span v-if="batchMode" class="check" :class="{ on: selected.includes(r.id) }"
                @click.stop="toggleSelect(r.id)" />
          <i class="dot" :class="dotClass(r)" />
          <span class="tc-name">{{ r.name }}</span>
          <span v-if="r.running" class="tag run"><i class="pulse" />运行中 {{ elapsed(r) }}</span>
          <span v-if="isAttention(r)" class="tag attn">需关注</span>
          <span v-if="!r.enabled && !r.running" class="tag off">已停用</span>
          <span v-if="r.projectName" class="chip"><folder-outlined />{{ r.projectName }}</span>
          <span v-if="r.agentName" class="chip"><robot-outlined />{{ r.agentName }}</span>
          <div class="tc-right" @click.stop>
            <a-switch size="small" :checked="r.enabled" :loading="busyId === r.id"
                      @change="v => onToggle(r, v)" />
            <a-dropdown :trigger="['click']">
              <button class="more" aria-label="更多操作">⋯</button>
              <template #overlay>
                <a-menu @click="({ key }) => menuAction(key, r)">
                  <a-menu-item key="clone"><copy-outlined /> 复制任务</a-menu-item>
                  <a-menu-item key="skip" :disabled="!r.enabled || r.running"><step-forward-outlined /> 跳过下一次</a-menu-item>
                  <a-menu-divider />
                  <a-menu-item key="delete" danger><delete-outlined /> 删除</a-menu-item>
                </a-menu>
              </template>
            </a-dropdown>
          </div>
        </div>

        <div class="tc-sched">
          <clock-circle-outlined />
          <span class="sched-main">{{ humanCron(r.cron) }}</span>
          <span class="tz">{{ zoneLabel(r.timezone) }}</span>
          <code class="cron">{{ r.cron }}</code>
          <span v-if="r.running" class="next">本轮 <b>{{ fmtTime(r.lastRun?.startedAt) }} 开始</b> · 已运行 {{ elapsed(r) }}</span>
          <span v-else-if="r.enabled && r.nextRunAt" class="next">下次 <b>{{ nextLabel(r.nextRunAt) }}</b><span class="rel">（{{ relative(r.nextRunAt) }}）</span></span>
          <span v-else-if="!r.enabled" class="next">已停用 · 启用后从下个周期开始</span>
          <span v-else class="next">—</span>
        </div>

        <div class="tc-prompt">
          <span class="prompt-text">{{ r.prompt }}</span>
          <span class="tc-meta">
            <span>{{ r.deepThink ? '深度思考 开' : '深度思考 关' }}</span>
            <span class="sep">·</span>
            <span>{{ r.modelRef ? '指定模型' : '模型 跟随个人' }}</span>
            <span v-if="r.endAt" class="sep">·</span>
            <span v-if="r.endAt">到期 {{ fmtDate(r.endAt) }}</span>
          </span>
        </div>

        <div v-if="isAttention(r) && r.lastRun?.error" class="tc-alert">
          <warning-outlined />
          <span class="txt">上次失败：{{ shortError(r.lastRun.error) }}<template v-if="r.health?.consecutiveFailures > 1"> · 已连续 {{ r.health.consecutiveFailures }} 次</template></span>
          <span class="sp" />
          <button class="link" @click.stop="openRuns(r)">查看原因</button>
          <button class="link" @click.stop="doRun(r)">重试</button>
        </div>

        <div class="tc-foot">
          <span v-if="r.running" class="last" style="color:var(--app-accent)">
            <loading-outlined /> 正在检索与整理，可查看实时进度
          </span>
          <span v-else-if="r.lastRun" class="last" :class="lastClass(r.lastRun.status)">
            <check-circle-outlined v-if="r.lastRun.status === 'succeeded'" />
            <close-circle-outlined v-else-if="r.lastRun.status === 'failed'" />
            <history-outlined v-else />
            上次 {{ fmtDateTime(r.lastRun.startedAt) }} · {{ runLabel(r.lastRun.status) }} · {{ durationText(r.lastRun) }}
          </span>
          <span v-else class="last">还没有运行过</span>
          <button v-if="r.sessionId" class="link" @click.stop="openSession(r.sessionId)">
            {{ r.running ? '查看实时 →' : '查看结果 →' }}
          </button>
          <span class="health" :title="healthTitle(r)">
            <i v-for="(s, i) in dotsOf(r)" :key="i" class="hd" :class="s" />
          </span>
          <span class="hsum">{{ healthText(r) }}</span>
          <div class="ops" @click.stop>
            <button class="app-btn ghost small run" :disabled="r.running || busyId === r.id" @click="doRun(r)">
              <loading-outlined v-if="r.running || busyId === r.id" />
              <play-circle-outlined v-else />
              {{ r.running ? '执行中…' : '立即执行' }}
            </button>
            <button class="app-btn ghost small" @click="openRuns(r)">执行历史</button>
            <button class="app-btn ghost small" @click="openEdit(r)">编辑</button>
          </div>
        </div>
      </div>
    </div>

    <div v-else-if="!loading" class="app-card sched-empty">
      <p class="empty-title">没有匹配的任务</p>
      <p class="head-hint-plain">换个关键词或筛选条件试试</p>
    </div>
  </a-spin>
</div>

<div v-if="batchMode && rows.length" class="batch-bar">
  <span class="cnt">已选 <b>{{ selected.length }}</b> 个任务</span>
  <span class="div" />
  <button class="app-btn ghost small" :disabled="!selected.length || batchBusy" @click="doBatchEnabled(true)">启用</button>
  <button class="app-btn ghost small" :disabled="!selected.length || batchBusy" @click="doBatchEnabled(false)">停用</button>
  <button class="app-btn ghost small danger-text" :disabled="!selected.length || batchBusy" @click="doBatchDelete">删除</button>
  <span class="div" />
  <button class="app-btn ghost small" @click="toggleBatchMode">取消</button>
</div>

<div v-if="undo" class="undo-toast">
  <check-circle-outlined />
  <span>已删除 {{ undo.count }} 个任务</span>
  <button class="undo" @click="undoDelete">撤销</button>
</div>
  </div>
</template>

<script setup>
// 定时任务列表视图：从 ScheduledPanel.vue 抽出。
// 状态经 provide('schedPageCtx') 交进来（筛选、批量勾选与卡片动作都在页面侧），
// 本组件只负责列表这一屏的渲染。
import { inject } from 'vue'
import {
  SearchOutlined, ReloadOutlined, ClockCircleOutlined, DownOutlined, PlusOutlined,
  PlayCircleOutlined, HistoryOutlined, DeleteOutlined, CopyOutlined, EditOutlined,
  WarningOutlined, CheckCircleOutlined, CloseCircleOutlined, LoadingOutlined,
  FolderOutlined, RobotOutlined, StepForwardOutlined
} from '@ant-design/icons-vue'
import { TEMPLATES } from './useScheduleEditor'
import {
  dotsOf, durationText, elapsed, fmtDate, fmtDateTime, fmtTime, healthText, healthTitle,
  humanCron, isCronValid, lastClass, nextLabel, relative, runLabel, shortError, zoneLabel
} from './scheduleFormat'

const ctx = inject('schedPageCtx')
const {
  stats, rateText, attentionCount, filters, statusFilter, setFilter, keyword, loading,
  sortBy, sortLabel, nextRail, rows, filteredRows, cardClass, dotClass, isAttention,
  batchMode, selected, toggleSelect, batchBusy, toggleBatchMode,
  doBatchEnabled, doBatchDelete, undo, undoDelete,
  openCreate, openRuns, openEdit, openSession, doRun, onToggle, doSkip, menuAction,
  nowTick, load, busyId
} = ctx
</script>

<style scoped src="./ScheduledPanel.css"></style>
