<template>
  <!-- 定时任务·执行日志页签：c_ai_schedule_run 分页（只记有信息量的执行：失败/手动触发/有产出；
       高频扫描任务空跑不落行；超期由清理任务删除） -->
  <template v-if="current === 'maintenance' && maintTab === 'logs'">
    <div class="key-usage-body sched-pane">
      <div class="audit-filter">
        <a-select v-model:value="runLogFilter.taskName" size="small" style="width: 180px"
                  allow-clear placeholder="全部任务" @change="loadRunLogs(true)">
          <a-select-option v-for="t in scheduleTasks" :key="t.name" :value="t.name">{{ t.name }}</a-select-option>
        </a-select>
        <a-select v-model:value="runLogFilter.success" size="small" style="width: 100px"
                  allow-clear placeholder="全部结果" @change="loadRunLogs(true)">
          <a-select-option :value="1">成功</a-select-option>
          <a-select-option :value="0">失败</a-select-option>
        </a-select>
        <button class="app-btn small" :disabled="runLogLoading" @click="loadRunLogs(true)">查询</button>
        <a-tooltip title="刷新">
          <button class="app-icon-btn" aria-label="刷新执行日志" :disabled="runLogLoading" @click="loadRunLogs(true)">
            <reload-outlined />
          </button>
        </a-tooltip>
        <a-tooltip title="只记有信息量的执行：失败 / 手动触发 / 有产出。解析队列扫描等高频任务空跑不落行">
          <span class="key-dim">保留 {{ runLogRetentionDays }} 天</span>
        </a-tooltip>
        <button class="app-link-btn danger" :disabled="runLogLoading" @click="confirmClearRunLogs">清空</button>
      </div>
      <a-table :data-source="runLogRows" size="small" row-key="id" :pagination="false"
               :loading="runLogLoading" :scroll="{ x: 820 }">
        <a-table-column key="started" title="开始时间" width="140">
          <template #default="{ record }"><span class="key-dim">{{ fmtTs(record.startedAt) }}</span></template>
        </a-table-column>
        <a-table-column key="task" title="任务" width="170" ellipsis>
          <template #default="{ record }">{{ record.taskName }}</template>
        </a-table-column>
        <a-table-column key="trigger" title="触发" width="80">
          <template #default="{ record }">
            <span class="key-dim">{{ { startup: '启动', auto: '周期', manual: '手动' }[record.triggerType] || record.triggerType }}</span>
          </template>
        </a-table-column>
        <a-table-column key="dur" title="耗时" width="90">
          <template #default="{ record }">{{ fmtDuration(record.durationMs) }}</template>
        </a-table-column>
        <a-table-column key="ok" title="结果">
          <template #default="{ record }">
            <a-tooltip v-if="!record.success && record.errorMsg" :title="record.errorMsg">
              <span class="audit-chip fail">失败</span>
            </a-tooltip>
            <span v-else class="audit-chip pass">成功</span>
          </template>
        </a-table-column>
      </a-table>
      <div class="audit-pager">
        <span class="key-dim">共 {{ runLogTotal }} 条</span>
        <a-pagination size="small" :current="runLogPage" :page-size="runLogSize" :total="runLogTotal"
                      :show-size-changer="false" @change="onRunLogPage" />
      </div>
    </div>
  </template>
</template>

<script setup>
import { inject } from 'vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import { fmtTs, fmtDuration } from './settingsFormat'
// 定时任务·执行日志页签（从 SettingsPage.vue 抽出）：只记有信息量的执行（失败/手动触发/有产出）。
// 只做渲染；分页与清空在 useSettingsSchedule。
const {
  current, maintTab, runLogFilter, scheduleTasks, loadRunLogs,
  runLogLoading, runLogRetentionDays, confirmClearRunLogs, runLogRows,
  runLogTotal, runLogPage, runLogSize, onRunLogPage
} = inject('setPageCtx')
</script>

<style scoped src="./SettingsPage.css"></style>
