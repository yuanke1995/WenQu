<template>
  <!-- 通知外发（邮件）：配置字段走 schema 通用渲染，这里只放验证动作 -->
  <div v-if="current === 'notify-mail'" class="mail-ops">
    <div class="mail-ops-head">投递验证</div>
    <div class="mail-ops-row">
      <button class="app-btn ghost" :disabled="mailTestBusy" @click="sendMailTestClick">
        {{ mailTestBusy ? '发送中…' : '发送测试邮件' }}
      </button>
      <button class="app-btn ghost" @click="openMailLog">查看投递记录</button>
      <span class="mail-ops-hint">发到你个人资料里的邮箱</span>
    </div>
    <div v-if="mailTestResult" class="mail-ops-result" :class="mailTestResult.ok ? 'ok' : 'bad'">
      {{ mailTestResult.text }}
    </div>
    <a-modal v-model:open="mailLogOpen" title="邮件投递记录" :footer="null" width="760">
      <div class="mail-log-hint">最近 50 条（含 skipped）</div>
      <a-table :data-source="mailLogs" :loading="mailLogLoading" size="small" :pagination="false"
               row-key="id" :columns="mailLogCols" :scroll="{ y: 380 }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'status'">
            <span class="mail-log-status" :class="record.status">{{ mailLogStatusText(record.status) }}</span>
          </template>
          <template v-else-if="column.key === 'time'">{{ (record.createTime || '').replace('T', ' ').slice(5, 16) }}</template>
          <template v-else-if="column.key === 'error'">
            <span class="mail-log-err" :title="record.lastError">{{ record.lastError || '—' }}</span>
          </template>
        </template>
      </a-table>
    </a-modal>
  </div>
</template>

<script setup>
import { inject } from 'vue'
import { mailLogCols, mailLogStatusText } from './settingsFormat'
// 通知外发（邮件）验证（从 SettingsPage.vue 抽出）：配置字段走 schema 通用渲染，这里只放验证动作。
const {
  current, mailTestBusy, sendMailTestClick, openMailLog, mailTestResult,
  mailLogOpen, mailLogs, mailLogLoading
} = inject('setPageCtx')
</script>

<style scoped src="./SettingsPage.css"></style>
