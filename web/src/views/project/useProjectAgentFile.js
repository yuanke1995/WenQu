// @ts-check
// 工作区页「工作区智能体」域：主根 .wenqu/AGENTS.md 的读取、弹窗编辑与折叠态。
// 单独成模块（useProjectItems 已接近 max-lines-per-function 上限）。

import { ref } from 'vue'
import { message } from 'ant-design-vue'
import { getWorkspaceAgents, saveWorkspaceAgents } from '../../api'
import { readCollapse, writeCollapse } from './projectFormat'

/** @param {object} deps @param {any} deps.id 工作区 id computed */
export function useProjectAgentFile({ id }) {
  const agentCollapsed = ref(readCollapse(id.value, 'agent'))
  const toggleAgentCollapsed = () => {
    agentCollapsed.value = !agentCollapsed.value
    writeCollapse(id.value, 'agent', agentCollapsed.value)
  }
  const amOpen = ref(false)
  const amLoading = ref(false)
  const amSaving = ref(false)
  const amContent = ref('')
  const amDraft = ref('')
  const amError = ref('')

  async function loadAgent() {
    amLoading.value = true
    try {
      const r = await getWorkspaceAgents(id.value)
      amContent.value = (r && r.data && r.data.content) || ''
      amError.value = ''
    } catch (e) {
      amContent.value = ''
      amError.value = e.message || '读取失败'
    } finally {
      amLoading.value = false
    }
  }

  async function openAgent() {
    amOpen.value = true
    amDraft.value = amContent.value
    await loadAgent()
    amDraft.value = amContent.value
  }

  async function saveAgent() {
    amSaving.value = true
    try {
      await saveWorkspaceAgents(id.value, amDraft.value)
      amContent.value = amDraft.value
      amOpen.value = false
      message.success('已保存工作区智能体定义')
    } catch (e) {
      message.error('保存失败：' + (e.message || '请重试'))
    } finally {
      amSaving.value = false
    }
  }

  function resetForSwitch() {
    amContent.value = ''
    amError.value = ''
    agentCollapsed.value = readCollapse(id.value, 'agent')
  }

  return {
    agentCollapsed, toggleAgentCollapsed, amOpen, amLoading, amSaving, amContent, amDraft, amError,
    loadAgent, openAgent, saveAgent, resetForSwitch
  }
}
