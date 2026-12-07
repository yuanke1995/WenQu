<template>
<div v-if="superadmin" class="tx-settings">
  <div class="tx-setting-row">
    <div>
      <div class="tx-setting-title">域名白名单自动开通</div>
      <div class="tx-setting-desc">开启后，联系邮箱或企业域名命中白名单的申请会立即开通并发送凭据；默认关闭，建议只对已签约客户开启。</div>
    </div>
    <a-switch v-model:checked="autoForm.enabled" />
  </div>
  <a-textarea v-model:value="autoForm.domains" :rows="3" :maxlength="2000"
              placeholder="company.com, subsidiary.com（逗号分隔）" />
  <div class="tx-invite-actions">
    <a-button type="primary" :loading="autoBusy" @click="saveAuto">保存设置</a-button>
    <span class="form-tip">白名单只做「是否自动放行」判断，仍会走建租户 + 建管理员 + 邮件交付。</span>
  </div>
</div>
<a-empty v-else description="开通设置仅平台级管理员可用" />
</template>

<script setup>
import { inject } from 'vue'

// 开通设置（从 TenantsPage.vue 抽出）：域名白名单自动开通。
// 只做渲染；读写与提示在 useTenantInvites。
const {
  superadmin, autoForm, autoBusy, saveAuto
} = inject('txPageCtx')
</script>

<style scoped src="./TenantsPage.css"></style>
