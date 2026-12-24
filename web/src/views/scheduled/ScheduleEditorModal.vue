<template>
  <!-- 新建 / 编辑定时任务：模板行 + 表单 + 卡片预览 + 周期预览 -->
  <a-modal v-model:open="showEdit" width="800px" :footer="null" :mask-closable="false"
           :title="editing ? '编辑定时任务' : '新建定时任务'" wrap-class-name="sched-modal" @cancel="showEdit = false">
    <div class="mbody">
      <div v-if="!editing" class="tpl-row">
        <button v-for="t in TEMPLATES" :key="t.key" class="tpl" :class="{ on: templateKey === t.key }"
                @click="applyTemplate(t)">
          <component :is="t.icon" />{{ t.label }}
        </button>
      </div>

      <div class="form-grid">
        <div class="form-col">
          <div class="field">
            <div class="flabel"><span class="req">*</span>任务名称</div>
            <a-input v-model:value="form.name" :maxlength="100" placeholder="如：每早知识库巡检" />
            <div v-if="errors.name" class="ferr">{{ errors.name }}</div>
          </div>
          <div class="row2 field">
            <div>
              <div class="flabel">工作区 <span class="opt">可选</span></div>
              <a-select v-model:value="form.workspaceId" allow-clear show-search option-filter-prop="label"
                        placeholder="不属于任何工作区" :options="projectOptions" style="width: 100%" />
            </div>
            <div>
              <div class="flabel">智能体</div>
              <a-select v-model:value="form.agentId" allow-clear show-search option-filter-prop="label"
                        placeholder="默认智能体" :options="agentOptions" style="width: 100%" />
            </div>
          </div>
          <div class="field">
            <div class="flabel"><span class="req">*</span>执行指令</div>
            <a-textarea v-model:value="form.prompt" :rows="3" :maxlength="2000" show-count
                        placeholder="每轮发送给智能体的内容，如：汇总知识库里最近新增文档的要点，列成清单" />
            <div v-if="errors.prompt" class="ferr">{{ errors.prompt }}</div>
          </div>

          <div class="field">
            <div class="flabel"><span class="req">*</span>执行周期</div>
            <div class="seg">
              <button v-for="t in SCHEDULE_TYPES" :key="t.key" class="s" :class="{ on: form.scheduleType === t.key }"
                      @click="setScheduleType(t.key)">{{ t.label }}</button>
            </div>

            <div v-if="form.scheduleType === 'weekly'" class="week">
              <button v-for="d in WEEK" :key="d.v" class="wd" :class="{ on: form.weekdays.includes(d.v) }"
                      @click="toggleWeekday(d.v)">{{ d.label }}</button>
            </div>

            <div v-if="form.scheduleType === 'monthly'" class="inline-row">
              <span class="inline-label">每月</span>
              <a-input-number v-model:value="form.monthDay" :min="1" :max="31" :precision="0" style="width: 90px" />
              <span class="inline-label">日</span>
            </div>

            <div v-if="form.scheduleType === 'interval'" class="inline-row">
              <span class="inline-label">每</span>
              <a-input-number v-model:value="form.intervalValue" :min="1" :max="form.intervalUnit === 'minute' ? 59 : 23"
                              :precision="0" style="width: 90px" />
              <a-select v-model:value="form.intervalUnit" style="width: 100px"
                        :options="[{ value: 'minute', label: '分钟' }, { value: 'hour', label: '小时' }]" />
            </div>

            <div v-if="['daily', 'weekly', 'monthly'].includes(form.scheduleType)" class="timerow">
              <a-time-picker v-model:value="form.time" format="HH:mm" value-format="HH:mm"
                             :minute-step="5" placeholder="09:00" style="width: 120px" />
              <a-select v-model:value="form.timezone" show-search option-filter-prop="label"
                        class="tz-select" :options="zoneOptions" />
            </div>
            <div v-else class="timerow">
              <a-select v-model:value="form.timezone" show-search option-filter-prop="label"
                        class="tz-select" :options="zoneOptions" />
            </div>

            <div v-if="form.scheduleType === 'advanced'" class="adv-box">
              <a-input v-model:value="form.advancedCron" placeholder="5 段：分 时 日 月 周，如 0 9 * * 1-5" />
              <div class="fhint">5 段写法（分 时 日 月 周）：<code>0 9 * * 1-5</code> = 工作日 9 点；<code>*/30 * * * *</code> = 每 30 分钟</div>
            </div>
            <div v-if="errors.cron" class="ferr">{{ errors.cron }}</div>

            <div class="summary">
              <thunderbolt-outlined />
              <span><b>{{ humanSummary }}</b><span v-if="previewTimes.length" class="dim"> · 下次 {{ previewTimes[0] ? previewLabel(previewTimes[0]) : '—' }}</span></span>
            </div>
            <div v-if="previewError" class="ferr">{{ previewError }}</div>
          </div>

          <div class="setfold" role="button" tabindex="0" @click="showSettings = !showSettings"
               @keydown.enter="showSettings = !showSettings">
            <down-outlined :class="{ rotated: showSettings }" />
            <span>运行设置</span>
            <span class="vals">模型 {{ form.modelRef ? '已指定' : '跟随个人' }} · 通知 {{ notifyLabel(form.notifyOn) }} · 重试 {{ form.maxRetries }} 次</span>
          </div>
          <div v-if="showSettings" class="settings-box">
            <div class="row2">
              <div>
                <div class="flabel">模型</div>
                <ModelSelect v-model="form.modelRef" type="chat" width="100%"
                             inherit-label="跟随个人默认模型" inherit-resolve="personalDefault" />
              </div>
              <div>
                <div class="flabel">深度思考</div>
                <a-switch v-model:checked="form.deepThink" />
                <span class="fhint" style="margin-left: 8px">先思考再检索（更慢）</span>
              </div>
            </div>
            <div class="row2" style="margin-top: 10px">
              <div>
                <div class="flabel">通知</div>
                <a-select v-model:value="form.notifyOn" :options="NOTIFY_OPTIONS" />
              </div>
              <div>
                <div class="flabel">到期时间 <span class="opt">可选</span></div>
                <a-date-picker v-model:value="form.endAt" show-time value-format="YYYY-MM-DDTHH:mm:ss"
                               placeholder="不设到期" style="width: 100%" />
              </div>
            </div>
            <div class="row2" style="margin-top: 10px">
              <div>
                <div class="flabel">失败重试</div>
                <div class="inline-row">
                  <a-input-number v-model:value="form.maxRetries" :min="0" :max="5" :precision="0" style="width: 80px" />
                  <span class="inline-label">次，间隔</span>
                  <a-input-number v-model:value="form.retryIntervalSec" :min="10" :max="3600" :precision="0" style="width: 100px" />
                  <span class="inline-label">秒</span>
                </div>
              </div>
              <div>
                <div class="flabel">单轮超时 <span class="opt">秒，留空跟随全局</span></div>
                <a-input-number v-model:value="form.timeoutSec" :min="30" :max="86400" :precision="0"
                                placeholder="跟随全局" style="width: 100%" />
              </div>
            </div>
          </div>
          <div v-if="errors.endAt" class="ferr">{{ errors.endAt }}</div>
        </div>

        <aside class="preview-col">
          <div class="preview">
            <div class="ph">卡片预览</div>
            <div class="pvcard">
              <div class="pv-top">
                <i class="dot ok" />
                <span class="pv-name">{{ form.name || '未命名任务' }}</span>
                <span class="pv-tag">已启用</span>
              </div>
              <div class="pv-line"><clock-circle-outlined /><b>{{ humanCron(cronValue) }}</b><span>{{ zoneLabel(form.timezone) }}</span></div>
              <div class="pv-prompt">{{ form.prompt || '填写执行指令后在这里预览' }}</div>
              <div class="pv-foot">
                <robot-outlined /><span>{{ agentName || '默认智能体' }}</span>
                <template v-if="projectName"><span>·</span><folder-outlined /><span>{{ projectName }}</span></template>
              </div>
            </div>
            <div class="nextlist">
              <div class="t">接下来 3 次</div>
              <div v-if="previewLoading" class="nextrow dim">计算中…</div>
              <div v-else-if="!previewTimes.length" class="nextrow dim">规则生效后显示</div>
              <div v-for="t in previewTimes" :key="t" class="nextrow">
                <span class="d">{{ previewDate(t) }}</span>
                <span>{{ previewClock(t) }}</span>
                <span class="w">{{ previewWeek(t) }}</span>
              </div>
            </div>
            <div class="mtip">{{ zoneLabel(form.timezone) }}；保存后按实际触发时刻重新计算。停用不会补跑错过的轮次。</div>
          </div>
        </aside>
      </div>
    </div>
    <div class="mfoot">
      <span class="fhint">保存后立即按新周期计算下一次运行</span>
      <span class="sp" />
      <button class="app-btn ghost" @click="showEdit = false">取消</button>
      <button class="app-btn ghost" :disabled="saving" @click="save()">保存</button>
      <button class="app-btn" :disabled="saving" @click="save(true)"><check-outlined /> 保存并启用</button>
    </div>
  </a-modal>
</template>

<script setup>
// 定时任务编辑器弹窗：从 ScheduledPanel.vue 抽出。表单对象由页面持有（provide 交进来），
// 本组件对它双向绑定（a-input / a-select / a-time-picker 直接改字段）。
import { inject } from 'vue'
import {
  CheckOutlined, ClockCircleOutlined, DownOutlined, FolderOutlined, RobotOutlined,
  ThunderboltOutlined
} from '@ant-design/icons-vue'
import ModelSelect from '../../components/ModelSelect.vue'
import { TEMPLATES, SCHEDULE_TYPES, NOTIFY_OPTIONS } from './useScheduleEditor'
import { WEEK, fmtDateTime, fmtTime, humanCron, nextLabel, notifyLabel, parseTs, zoneLabel } from './scheduleFormat'

const ctx = inject('schedPageCtx')
const {
  showEdit, editing, saving, showSettings, templateKey, agentOptions, projectOptions,
  previewTimes, previewLoading, previewError, errors, form,
  zoneOptions, agentName, projectName, cronValue, humanSummary,
  toggleWeekday, setScheduleType, applyTemplate, save
} = ctx

/** 周期预览行：日期 / 时刻 / 星期 */
const previewLabel = t => {
  const d = parseTs(t)
  return d ? `${fmtDateTime(t)} 周${'日一二三四五六'[d.getDay()]}` : '—'
}
const previewDate = t => {
  const d = parseTs(t)
  return d ? `${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}` : '—'
}
const previewClock = t => fmtTime(t)
const previewWeek = t => {
  const d = parseTs(t)
  return d ? `周${'日一二三四五六'[d.getDay()]}` : ''
}
</script>

<style scoped src="./ScheduledPanel.css"></style>
