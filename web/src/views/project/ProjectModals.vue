<template>
      <a-modal v-model:open="wmOpen" title="编辑工作区记忆" :footer="null"
         :width="mobileShell ? '92vw' : 560" @cancel="wmOpen = false">
  <a-spin :spinning="wmLoading">
    <a-textarea v-model:value="wmDraft" :rows="14" :disabled="wmSaving"
                placeholder="记录这个工作区的稳定事实：约定、决策、结构、坑、偏好…" />
    <div class="pj-modal-foot">
      <button class="app-btn ghost" type="button" @click="wmOpen = false">取消</button>
      <button class="app-btn" type="button" :disabled="wmSaving" @click="saveMemory">
        {{ wmSaving ? '保存中…' : '保存' }}
      </button>
    </div>
  </a-spin>
      </a-modal>

      <a-modal v-model:open="amOpen" title="编辑工作区智能体（.wenqu/AGENTS.md）" :footer="null"
         :width="mobileShell ? '92vw' : 560" @cancel="amOpen = false">
  <a-spin :spinning="amLoading">
    <a-textarea v-model:value="amDraft" :rows="14" :disabled="amSaving"
                placeholder="写清本工作区智能体的人设与行为约定…" />
    <div class="pj-modal-foot">
      <button class="app-btn ghost" type="button" @click="amOpen = false">取消</button>
      <button class="app-btn" type="button" :disabled="amSaving" @click="saveAgent">
        {{ amSaving ? '保存中…' : '保存' }}
      </button>
    </div>
  </a-spin>
      </a-modal>

      <SshBrowseModal v-model:open="sshAliasBrowseOpen" :executor-id="executorId"
                :alias-name="form.sshAlias" @picked="onSshAliasRootPicked" />
</template>

<script setup>
// @ts-check
// 工作区页弹窗（从 ProjectPage.vue 抽出）：编辑工作区记忆 + SSH 远端目录选择。

import { inject } from 'vue'
import SshBrowseModal from '../../components/SshBrowseModal.vue'

const ctx = inject('pjPageCtx')
const {
  wmOpen, wmLoading, wmSaving, wmDraft, saveMemory,
  amOpen, amLoading, amSaving, amDraft, saveAgent,
  sshAliasBrowseOpen, executorId, form, onSshAliasRootPicked, mobileShell
} = ctx
</script>

<style scoped src="./ProjectPage.css"></style>
