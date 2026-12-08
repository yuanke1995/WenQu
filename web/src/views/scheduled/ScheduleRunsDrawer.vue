<template>
  <!-- ==================== 执行历史抽屉 ==================== -->
  <a-drawer v-model:open="showRuns" :width="560" :closable="false" placement="right"
            :body-style="{ padding: '0 20px 16px' }" wrap-class-name="sched-drawer">
    <template #title>
      <div class="dtitle">
        <i class="dot" :class="dotClass(runsJob || {})" />
        <span class="name">{{ runsJob?.name }}</span>
        <span v-if="runsJob?.running" class="tag run"><i class="pulse" />运行中</span>
        <span v-else-if="runsJob?.enabled" class="tag on">已启用</span>
        <span v-else class="tag off">已停用</span>
      </div>
      <div v-if="runsJob" class="dsub">
        {{ humanCron(runsJob.cron) }} · {{ zoneLabel(runsJob.timezone) }}<template v-if="runsJob.agentName"> · 智能体 {{ runsJob.agentName }}</template>
      </div>
    </template>
    <template #extra>
      <div style="display:flex;align-items:center;gap:12px">
        <a-switch v-if="runsJob" size="small" :checked="runsJob.enabled" @change="v => onToggle(runsJob, v)" />
        <a-tooltip title="关闭"><button class="app-icon-btn" @click="showRuns = false"><close-outlined /></button></a-tooltip>
      </div>
    </template>

    <template v-if="runsJob">
      <div class="sumrow">
        <div class="sumcell"><div class="k">近 7 天运行</div><div class="v">{{ runsJob.health?.runs7d ?? 0 }}<small>次</small></div></div>
        <div class="sumcell"><div class="k">成功率</div><div class="v">{{ runsJob.health?.successRate7d == null ? '—' : runsJob.health.successRate7d + '%' }}</div></div>
        <div class="sumcell"><div class="k">平均耗时</div><div class="v">{{ avgDurationText }}<small v-if="avgDurationUnit">{{ avgDurationUnit }}</small></div></div>
      </div>
      <div class="nextcard">
        <clock-circle-outlined />
        <span v-if="runsJob.enabled && runsJob.nextRunAt" class="t">下次 <b>{{ nextLabel(runsJob.nextRunAt) }}</b> <span class="rel">· {{ relative(runsJob.nextRunAt) }}</span></span>
        <span v-else class="t">当前已停用，启用后从下个周期开始</span>
        <div class="ops">
          <button class="app-btn ghost small" :disabled="!runsJob.enabled || runsJob.running" @click="doSkip(runsJob)">跳过下一次</button>
          <button class="app-btn small" :disabled="runsJob.running || busyId === runsJob.id" @click="doRun(runsJob)">
            <play-circle-outlined /> 立即执行
          </button>
        </div>
      </div>

      <div class="dtabs">
        <button class="dtab" :class="{ on: drawerTab === 'runs' }" @click="drawerTab = 'runs'">执行记录</button>
        <button class="dtab" :class="{ on: drawerTab === 'config' }" @click="drawerTab = 'config'">运行配置</button>
      </div>

      <template v-if="drawerTab === 'runs'">
        <div class="dfilter">
          <button class="f" :class="{ on: runsFilter === 'all' }" @click="runsFilter = 'all'">全部 <b>{{ runs.length }}</b></button>
          <button class="f" :class="{ on: runsFilter === 'failed' }" @click="runsFilter = 'failed'">失败 <b>{{ failedCount }}</b></button>
          <button class="f" :class="{ on: runsFilter === 'manual' }" @click="runsFilter = 'manual'">手动 <b>{{ manualCount }}</b></button>
          <span class="right">最近 100 条</span>
        </div>
        <a-spin :spinning="runsLoading">
          <div v-if="!filteredRuns.length" class="head-hint-plain" style="padding:16px 0">还没有执行记录</div>
          <div v-for="g in runGroups" :key="g.label" class="dgroup-wrap">
            <div class="dgroup">{{ g.label }}</div>
            <div v-for="x in g.items" :key="x.id" class="drun">
              <div class="drun-top">
                <span class="rstatus" :class="runStatusClass(x.status)">
                  <check-outlined v-if="x.status === 'succeeded'" />
                  <close-outlined v-else-if="x.status === 'failed'" />
                  <step-forward-outlined v-else-if="x.status === 'skipped'" />
                  <loading-outlined v-else />
                </span>
                <span class="rtime">{{ fmtTime(x.startedAt) }}</span>
                <span class="rtag">{{ x.trigger === 'manual' ? '手动' : '定时' }}</span>
                <span v-if="x.attempt > 1" class="rtag warn">第 {{ x.attempt }} 次</span>
                <span class="rdur">{{ x.status === 'running' ? '执行中 · ' + runElapsed(x) : durationText(x) }}</span>
                <div class="ops">
                  <button v-if="x.sessionId" class="link" @click="openSession(x.sessionId)">查看会话 →</button>
                  <button v-if="x.status === 'failed'" class="link" @click="doRun(runsJob)">重跑</button>
                  <button v-if="x.status === 'skipped'" class="link muted" @click="toggleRun(x.id)">
                    {{ expandedRuns.includes(x.id) ? '收起' : '原因' }}
                  </button>
                </div>
              </div>

              <template v-if="x.status === 'failed' && expandedRuns.includes(x.id)">
                <div class="rerr">
                  <div class="line"><warning-outlined /><span>{{ shortError(x.error) || '执行异常，未返回原因' }}</span></div>
                  <ul class="tips">
                    <li v-for="(tip, ti) in failureTips(x.error)" :key="ti">{{ tip }}</li>
                  </ul>
                  <div v-if="x.error" class="code">
                    <code>{{ x.error }}</code>
                    <button class="link" @click="copyText(x.error)">复制</button>
                  </div>
                </div>
              </template>
              <template v-else-if="x.status === 'succeeded' && x.answer">
                <div class="ranswer" :class="{ open: expandedRuns.includes(x.id) }">{{ x.answer }}</div>
                <button v-if="x.answer.length > 80" class="answer-toggle" @click="toggleRun(x.id)">
                  {{ expandedRuns.includes(x.id) ? '收起' : '展开全文' }}
                </button>
              </template>
              <div v-else-if="x.status === 'skipped'" class="ranswer">
                {{ expandedRuns.includes(x.id) ? (x.error || '本轮跳过') : '本轮跳过；下一周期照常触发。' }}
              </div>
              <div v-else-if="x.status === 'running'" class="ranswer">本轮正在执行，结果写进任务专属会话。</div>
            </div>
          </div>
        </a-spin>
      </template>

      <div v-else class="dconfig">
        <div class="cfg-row"><span>周期</span><b>{{ humanCron(runsJob.cron) }}</b></div>
        <div class="cfg-row"><span>原始规则</span><code>{{ runsJob.cron }}</code></div>
        <div class="cfg-row"><span>时区</span><b>{{ zoneLabel(runsJob.timezone) }}</b></div>
        <div class="cfg-row"><span>智能体</span><b>{{ runsJob.agentName || '默认智能体' }}</b></div>
        <div class="cfg-row"><span>模型</span><b>{{ runsJob.modelRef ? '已指定' : '跟随个人默认' }}</b></div>
        <div class="cfg-row"><span>工作区</span><b>{{ runsJob.projectName || '不属于任何工作区' }}</b></div>
        <div class="cfg-row"><span>深度思考</span><b>{{ runsJob.deepThink ? '开' : '关' }}</b></div>
        <div class="cfg-row"><span>通知</span><b>{{ notifyLabel(runsJob.notifyOn) }}</b></div>
        <div class="cfg-row"><span>失败重试</span><b>{{ runsJob.maxRetries || 0 }} 次<template v-if="runsJob.maxRetries">，间隔 {{ runsJob.retryIntervalSec }} 秒</template></b></div>
        <div class="cfg-row"><span>单轮超时</span><b>{{ runsJob.timeoutSec ? runsJob.timeoutSec + ' 秒' : '跟随全局' }}</b></div>
        <div class="cfg-row"><span>到期时间</span><b>{{ runsJob.endAt ? fmtDateTime(runsJob.endAt) : '不设到期' }}</b></div>
        <div class="cfg-prompt">
          <div class="k">执行指令</div>
          <div class="v">{{ runsJob.prompt }}</div>
        </div>
        <button class="app-btn ghost" style="margin-top: 12px" @click="openEdit(runsJob)"><edit-outlined /> 编辑任务</button>
      </div>
    </template>
    <div class="dfoot">执行记录保留最近 100 条 / 可配置天数；完整回答在结果会话里。失败会按任务的通知偏好提醒。</div>
  </a-drawer>
</template>

<script setup>
// 执行历史抽屉：从 ScheduledPanel.vue 抽出。
// 记录、分组、筛选、展开收起都在页面侧（useScheduleRuns），本组件只负责渲染。
import { inject } from 'vue'
import {
  CheckOutlined, ClockCircleOutlined, CloseOutlined, EditOutlined, LoadingOutlined,
  PlayCircleOutlined, StepForwardOutlined, WarningOutlined
} from '@ant-design/icons-vue'
import {
  durationText, failureTips, fmtDateTime, fmtTime, humanCron, nextLabel,
  notifyLabel, relative, runElapsed, runLabel, runStatusClass, shortError, zoneLabel
} from './scheduleFormat'

const ctx = inject('schedPageCtx')
const {
  showRuns, runsJob, runs, runsLoading, runsFilter, drawerTab, expandedRuns,
  failedCount, manualCount, filteredRuns, runGroups, avgDurationText, avgDurationUnit,
  toggleRun, openSession, doRun, doSkip, onToggle, openEdit, copyText, nowTick, dotClass, busyId
} = ctx
</script>

<style scoped src="./ScheduledPanel.css"></style>
