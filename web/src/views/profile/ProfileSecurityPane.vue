<template>
    <div class="app-card pf-card">
      <div class="pf-panel-head">
        <h2 class="app-card-title">账号安全</h2>
        <p class="pf-panel-sub">改完需用新密码重新登录</p>
      </div>
      <a-form layout="vertical" class="pf-form">
        <a-form-item label="当前密码" required>
          <a-input-password v-model:value="pwdForm.oldPassword" autocomplete="current-password"
                            placeholder="请输入当前密码" @press-enter="submitPwd" />
        </a-form-item>
        <a-form-item label="新密码" required>
          <a-input-password v-model:value="pwdForm.newPassword" autocomplete="new-password"
                            placeholder="至少 6 位" />
        </a-form-item>
        <a-form-item label="确认新密码" required>
          <a-input-password v-model:value="pwdForm.confirm" autocomplete="new-password"
                            placeholder="再次输入新密码" @press-enter="submitPwd" />
        </a-form-item>
        <p v-if="pwdError" class="pf-err">{{ pwdError }}</p>
        <button class="app-btn" :disabled="pwdSaving" @click="submitPwd">
          {{ pwdSaving ? '提交中…' : '修改密码' }}
        </button>
      </a-form>
    </div>
</template>

<script setup>
// @ts-check
// 账号安全面板（从 ProfilePage.vue 抽出）：改密码，成功后强制重新登录。

import { inject } from 'vue'

const ctx = inject('pfPageCtx')
const { pwdForm, pwdError, pwdSaving, submitPwd } = ctx

</script>

<style scoped src="./ProfilePage.css"></style>
