<template>
  <div class="app-page">
    <ProjectHead />
    <div class="app-page-body pj-body">
      <div ref="pjWrapEl" class="pj-wrap" :class="{ 'pj-single': !inlinePreview }">
        <a-skeleton v-if="firstLoad" class="pj-skeleton" active :paragraph="{ rows: 6 }" />

        <template v-else>
          <!-- 预览：桌面两栏时占左侧主区。放不下两栏（窄屏/窗口窄）时收掉，点击文件仍走「新标签 / 下载」 -->
          <ProjectPreview v-if="inlinePreview" />
          <div v-if="showSide" class="pj-side">
            <ProjectDirCard />
            <ProjectItemCard />
            <ProjectAgentCard />
            <ProjectMemCard />
          </div>
        </template>
      </div>
    </div>
    <ProjectModals />
  </div>
</template>

<script setup>
// @ts-check
// 工作区页（装配层）：页头 / 内嵌预览 / 目录卡 / 事项卡 / 记忆卡 / 弹窗六个子视图 +
// 四个域（roots 执行器与目录、files 目录内容与预览、items 事项与记忆、layout 页头与两栏）。
// 本文件只负责取数与串联，通过 pjPageCtx 下发；展示细节都在子视图里。

import { computed, onMounted, provide, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { getProject } from '../api'
import { sessionStore } from './store'
import { previewKindOf } from '../utils/artifactView'
import { mobileShell } from '../h5/mobile'
import ProjectHead from './project/ProjectHead.vue'
import ProjectPreview from './project/ProjectPreview.vue'
import ProjectDirCard from './project/ProjectDirCard.vue'
import ProjectItemCard from './project/ProjectItemCard.vue'
import ProjectMemCard from './project/ProjectMemCard.vue'
import ProjectAgentCard from './project/ProjectAgentCard.vue'
import ProjectModals from './project/ProjectModals.vue'
import { useProjectLayout } from './project/useProjectLayout'
import { useProjectRoots } from './project/useProjectRoots'
import { useProjectFiles } from './project/useProjectFiles'
import { useProjectItems } from './project/useProjectItems'
import { useProjectAgentFile } from './project/useProjectAgentFile'

const route = useRoute()
const router = useRouter()
const id = computed(() => String(route.params.id || ''))

const loading = ref(true)
const loadedOnce = ref(false)
const form = ref({
  name: '', status: 'active', memoryIsolated: 0, roots: [], icon: '', color: '',
  isSshAlias: false, sshAlias: '', backendType: 'local'
})
const isArchived = computed(() => form.value.status === 'archived')
const displayName = computed(() => form.value.name || '未命名工作区')
const firstLoad = computed(() => loading.value && !loadedOnce.value)

// 文件域要先建：目录卡的「切目录」要清预览，预览要读当前目录与列表
const files = useProjectFiles({ id, form })
const roots = useProjectRoots({ id, form, fileDir: files.fileDir, loadFiles: files.loadFiles })

const activeRoot = computed(() => {
  const alias = String(files.fileDir.value || '').split('/')[0]
  return form.value.roots.find(r => r.alias === alias)
    || form.value.roots.find(r => r.primary)
    || form.value.roots[0]
    || null
})

/** 去聊：有关联会话就接回那条；否则在本工作区新建一条，ask 只预填输入框、不自动发送 */
function chatItem(it) {
  const ask = it.title
  const bind = { itemId: it.id, itemProjectId: id.value }
  if (it.sessionId) {
    router.push({ path: '/chat', query: { sid: it.sessionId, ask, ...bind } })
    return
  }
  // 与页头「新建对话」同一套意图：目标工作区 + 预填 ask，再跳聊天页
  sessionStore.newChatIntent = { workspaceId: id.value, agentId: null }
  sessionStore.newChatTick++
  router.push({ path: '/chat', query: { ask, ...bind } })
}

const items = useProjectItems({ id, chatItem })
const agentFile = useProjectAgentFile({ id })
const layout = useProjectLayout({ id, form, router })
// provide 不会回灌给提供者自己：本文件模板也要用到的名字必须本地可见
const { pjWrapEl, inlinePreview, showSide } = layout

const { executorId, ensureFileDir } = roots

// ---------- 生命周期 ----------
async function load() {
  loading.value = true
  try {
    const r = await getProject(id.value)
    const p = (r && r.data) || {}
    if (p.isConversation) {
      router.replace('/chat')
      return
    }
    form.value = {
      name: p.name || '',
      status: p.status || 'active',
      memoryIsolated: p.memoryIsolated || 0,
      roots: Array.isArray(p.roots) ? p.roots.map(x => ({ ...x })) : [],
      icon: p.icon || '',
      color: p.color || '',
      isSshAlias: !!p.isSshAlias,
      sshAlias: p.sshAlias || '',
      backendType: p.backendType || 'local'
    }
    executorId.value = p.executorId || ''
    roots.executorPick.value = undefined
    ensureFileDir()
    loadedOnce.value = true
    await Promise.all([files.loadFiles(), items.loadMemory(), items.loadItems(), agentFile.loadAgent()])
  } catch (e) {
    message.error('工作区加载失败：' + (e.message || '请重试'))
  } finally {
    loading.value = false
  }
}

watch(id, () => {
  loadedOnce.value = false
  layout.nameEditing.value = false
  layout.lookOpen.value = false
  files.fileDir.value = ''
  files.fileEntries.value = []
  files.fileKw.value = ''
  files.fileTotal.value = 0
  files.fileError.value = ''
  files.clearPreview()
  items.resetForSwitch()
  agentFile.resetForSwitch()
  load()
})

onMounted(() => {
  roots.loadExecutors()
  load()
})

const pageCtx = {
  form, displayName, isArchived, firstLoad, activeRoot, mobileShell,
  // 页头与布局
  ...layout,
  // 执行器与源文件夹
  ...roots,
  // 目录内容与预览
  ...files,
  // 事项与记忆
  ...items,
  // 工作区智能体文件（AGENTS.md）编辑/折叠态
  ...agentFile,
  // 模板要用的纯函数 / 常量
  previewKindOf
}
provide('pjPageCtx', pageCtx)
</script>

<style scoped src="./project/ProjectPage.css"></style>
