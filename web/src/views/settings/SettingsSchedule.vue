<template>
  <!-- 定时任务·运行状态页签：ScheduleCenter 内存快照（统计随重启归零）。
       暂停/恢复即把间隔配置写 0 / 默认值，复用既有保存链路。
       间隔与「专属参数」都可就地编辑：这两个旋钮只对本任务生效，是管理员最常调的，
       放在任务所在行里改，不必再去「参数配置」页签猜哪个参数管哪个任务 -->
  <template v-if="current === 'maintenance' && maintTab === 'status'">
    <div class="key-usage-body sched-pane">
      <div class="audit-filter">
        <span class="key-dim">共 {{ scheduleTasks.length }} 个任务 · 点间隔或「调参」可就地改，保存即生效（下一调度节拍约 10s 内）</span>
        <!-- 内置节拍扫描器：不可暂停、间隔也不可调，默认折叠成一行开关——
             它们的存在感只在「挂了」时才有价值，失败数直接标在开关旁，不展开也看得到 -->
        <a-tooltip v-if="builtinTasks.length"
                   title="内置节拍扫描器（解析队列、到期派发、重试补发等）：间隔是代码常量、不可暂停，默认折叠；最近有失败时这里会标红">
          <a-checkbox v-model:checked="showBuiltin" class="sched-builtin-toggle">
            显示内置扫描器（{{ builtinTasks.length }}）
            <span v-if="!showBuiltin && builtinFailedCount" class="sched-bad">· {{ builtinFailedCount }} 项失败</span>
          </a-checkbox>
        </a-tooltip>
        <a-tooltip title="刷新运行状态">
          <button class="app-icon-btn" aria-label="刷新定时任务状态" :disabled="schedLoading" @click="loadSchedule">
            <reload-outlined />
          </button>
        </a-tooltip>
      </div>
      <a-table :data-source="visibleScheduleTasks" size="small" row-key="name" :pagination="false"
               :loading="schedLoading" :scroll="{ x: 1020, y: tableScrollY }"
               class="sched-table"
               :expanded-row-keys="expandedTasks" @expanded-rows-change="onExpandChange">
        <a-table-column key="name" title="任务" width="190">
          <template #default="{ record }">
            <a-tooltip :title="record.desc">
              <span class="key-name">{{ record.name }}</span>
            </a-tooltip>
            <div v-if="record.configKey" class="sched-cfgkey">
              <code>{{ record.configKey }}</code>
              <!-- 共用节拍的标记：这一行的间隔/暂停会连带其余同键任务 -->
              <a-tooltip v-if="cadenceShareNote(record.configKey)" :title="cadenceShareNote(record.configKey)">
                <span class="sched-risk">共{{ (sharedCadence[record.configKey] || []).length }}</span>
              </a-tooltip>
            </div>
            <div v-else class="sched-cfgkey key-dim">内置节拍</div>
          </template>
        </a-table-column>
        <a-table-column key="interval" title="间隔" width="150">
          <template #default="{ record }">
            <!-- 间隔就地编辑：单行内改完即存，不跳页签。内置节拍（无配置键）只读 -->
            <IntervalEditor
              v-if="record.editable"
              :model-value="record.intervalMs"
              :saving="schedSavingKey === record.configKey"
              :paused="record.paused"
              @save="v => saveInterval(record, v)" />
            <span v-else-if="record.paused" class="key-dim">—</span>
            <span v-else class="key-dim">{{ fmtInterval(record.intervalMs) }}</span>
          </template>
        </a-table-column>
        <a-table-column key="state" title="状态" width="80">
          <template #default="{ record }">
            <span v-if="record.running" class="audit-chip run">执行中</span>
            <span v-else-if="record.paused" class="audit-chip paused">已暂停</span>
            <span v-else class="audit-chip idle">待触发</span>
          </template>
        </a-table-column>
        <a-table-column key="last" title="上次结果" width="180">
          <template #default="{ record }">
            <template v-if="record.lastFinishedAt">
              <span class="audit-chip" :class="record.lastSuccess ? 'pass' : 'fail'">
                {{ record.lastSuccess ? '成功' : '失败' }}
              </span>
              <a-tooltip v-if="record.lastError" :title="record.lastError">
                <span class="sched-err">!</span>
              </a-tooltip>
              <div class="key-dim">{{ fmtEpoch(record.lastFinishedAt) }} · {{ fmtDuration(record.lastDurationMs) }}</div>
            </template>
            <span v-else class="key-dim">本轮等待中</span>
          </template>
        </a-table-column>
        <a-table-column key="next" title="下次预计" width="100">
          <template #default="{ record }">
            <span v-if="record.paused || record.running" class="key-dim">—</span>
            <span v-else class="key-dim">{{ fmtCountdown(record.nextDueAt, record.now) }}</span>
          </template>
        </a-table-column>
        <a-table-column key="cnt" title="成败" width="76">
          <template #default="{ record }">
            <span class="sched-ok">{{ record.successCount }}</span>
            <span class="key-dim"> / </span>
            <span :class="{ 'sched-bad': record.failCount > 0 }">{{ record.failCount }}</span>
          </template>
        </a-table-column>
        <a-table-column key="pause" title="暂停" width="70">
          <template #default="{ record }">
            <a-tooltip v-if="record.editable"
                       :title="record.paused ? '已暂停，点击恢复默认间隔' : '暂停该任务（间隔写 0，下个节拍生效）'">
              <a-switch size="small" :checked="!record.paused"
                        :loading="schedToggling === record.name" @change="toggleTaskPause(record)" />
            </a-tooltip>
            <a-tooltip v-else :title="'间隔为内置节拍（无对应配置项），不可暂停'">
              <span class="key-dim">内置</span>
            </a-tooltip>
            <!-- 暂停代价提示：少数任务停掉后会留下不易察觉的副作用（挂起 run 不落终态、
                 Redis 断线期间配置变更丢失），在列表上直接标出，避免误关自愈机制 -->
            <a-tooltip v-if="record.pauseRisk && !record.paused" :title="record.pauseRisk">
              <span class="sched-risk">!</span>
            </a-tooltip>
          </template>
        </a-table-column>
        <a-table-column key="act" title="操作" width="90">
          <template #default="{ record }">
            <button class="app-link-btn" :disabled="record.running" @click="doTrigger(record)">
              {{ record.running ? '执行中…' : '立即执行' }}
            </button>
          </template>
        </a-table-column>

        <!-- 展开行：该任务的专属参数（只影响本任务的旋钮）。
             做成展开行而非独立列——独立列会把每行撑得很高（文档解析队列扫描有 6 项），
             且与折叠分组里的同名参数重复。展开后此处即该参数唯一的可调位置。 -->
        <template #expandedRowRender="{ record }">
          <div v-if="!taskParamsOf(record).length" class="key-dim sched-no-params">
            该任务没有专属参数（间隔已在上方可直接调整）
          </div>
          <div v-else class="sched-expanded">
            <div class="cfg-sub sched-expanded-title">
              「{{ record.name }}」的专属参数
              <span class="key-dim">（只影响这一个任务，保存后经顶部「保存配置」统一生效）</span>
            </div>
            <div class="sched-expanded-grid">
              <div v-for="f in taskParamsOf(record)" :key="f.path" class="sched-param-row">
                <a-tooltip :title="paramTip(f)">
                  <span class="sched-param-label">{{ f.label }}</span>
                </a-tooltip>
                <SchemaField :field="f" :form="form" :tips="TIPS" :secret-hints="secretHints" bare />
              </div>
            </div>
          </div>
        </template>
      </a-table>
    </div>
  </template>

</template>

<script setup>
import { inject } from 'vue'
import SchemaField from '../../components/SchemaField.vue'
import IntervalEditor from '../../components/IntervalEditor.vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import { fmtInterval, fmtEpoch, fmtDuration, fmtCountdown } from './settingsFormat'
// 定时任务·运行状态页签（从 SettingsPage.vue 抽出）：任务表 + 间隔就地编辑 + 暂停 + 专属参数展开行。
// 只做渲染；取数与写操作在 useSettingsSchedule。
const {
  current, maintTab, scheduleTasks, builtinTasks, builtinFailedCount,
  showBuiltin, visibleScheduleTasks, schedLoading, loadSchedule, tableScrollY,
  expandedTasks, onExpandChange, cadenceShareNote, sharedCadence, schedSavingKey,
  saveInterval, schedToggling, toggleTaskPause, doTrigger, taskParamsOf,
  paramTip,
  form, TIPS, secretHints
} = inject('setPageCtx')
</script>

<style scoped src="./SettingsPage.css"></style>
