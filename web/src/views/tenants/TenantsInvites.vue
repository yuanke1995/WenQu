<template>
<div v-if="superadmin">
  <div class="tx-invite-form">
    <div class="tx-invite-grid">
      <a-input v-model:value="inviteForm.orgName" placeholder="机构名称（可留空由客户填）" />
      <a-input v-model:value="inviteForm.desiredId" placeholder="预填标识（可留空）" />
      <a-input v-model:value="inviteForm.contactName" placeholder="联系人（可留空）" />
      <a-input v-model:value="inviteForm.contactEmail" placeholder="限定联系邮箱（必填）" />
      <a-input-number v-model:value="inviteForm.expireDays" :min="1" :max="30" addon-after="天" style="width:100%" />
    </div>
    <a-textarea v-model:value="inviteForm.note" :rows="2" :maxlength="300" placeholder="给客户的说明（可留空）" />
    <div class="tx-invite-actions">
      <a-button type="primary" :loading="inviteBusy" @click="submitInvite">生成开通邀请</a-button>
      <span class="form-tip">平台预批准；客户凭链接补齐信息后立即开通，不再进入审批队列。</span>
    </div>
  </div>

  <a-alert v-if="inviteResult" type="success" show-icon style="margin:10px 0"
           :message="'已生成邀请（' + inviteResult.tokenPrefix + '…）'">
    <template #description>
      <div class="tx-invite-result">
        <code>{{ inviteResult.link }}</code>
        <a-button size="small" @click="copyText(inviteResult.link)">复制链接</a-button>
      </div>
    </template>
  </a-alert>

  <a-table :data-source="openInvites" :columns="inviteCols" row-key="id" size="small"
           :pagination="false" table-layout="fixed" :scroll="{ x: 860 }">
    <template #bodyCell="{ column, record }">
      <template v-if="column.key === 'target'">
        <div class="tx-tenant-name">{{ record.orgName || '（客户自填）' }}</div>
        <code class="tx-tenant-id">{{ record.desiredId || '—' }}</code>
      </template>
      <template v-else-if="column.key === 'contact'">
        <div>{{ record.contactName || '—' }}</div>
        <div class="tx-sub">{{ record.contactEmail }}</div>
      </template>
      <template v-else-if="column.key === 'uses'">{{ record.usedCount }} / {{ record.maxUses || '不限' }}</template>
      <template v-else-if="column.key === 'expiresAt'">{{ fmtDate(record.expiresAt) }} {{ String(record.expiresAt || '').slice(11, 16) }}</template>
      <template v-else-if="column.key === 'status'">
        <a-tag :color="inviteStatusColor(record.status)">{{ inviteStatusLabel(record.status) }}</a-tag>
      </template>
      <template v-else-if="column.key === 'action'">
        <a-popconfirm v-if="record.status === 'active'" title="撤销后该链接无法再使用" ok-text="撤销" cancel-text="取消"
                      @confirm="doRevokeInvite(record)">
          <a-button type="link" size="small" danger>撤销</a-button>
        </a-popconfirm>
        <span v-else class="metric-sub">—</span>
      </template>
    </template>
  </a-table>
  <a-empty v-if="!openInvites.length" description="还没有开通邀请" />
</div>
<a-empty v-else description="开通邀请仅平台级管理员可用" />
</template>

<script setup>
import { inject } from 'vue'

// 开通邀请（从 TenantsPage.vue 抽出）：平台预批准邀请表单 + 邀请清单。
// 只做渲染；生成/撤销在 useTenantInvites。
const {
  superadmin, inviteForm, inviteBusy, submitInvite, inviteResult,
  copyText, openInvites, inviteCols, fmtDate, inviteStatusColor,
  inviteStatusLabel, doRevokeInvite
} = inject('txPageCtx')
</script>

<style scoped src="./TenantsPage.css"></style>
