<template>
  <!-- 市场：发现 → 一键安装；技能 / 应用模板（智能体）/ 工作流 / MCP 服务。
       核心语义「安装即复制」：技能=复制进本人目录（同名可整包替换）；应用模板/工作流=每次安装都 fork 一份新副本。 -->
  <div class="app-page">
    <h1 class="app-page-title sr-only">市场</h1>
    <MarketHead />

    <!-- 页签形态对齐成员/权限管理页：a-tabs 只当导航条，内容在下方按 tab 渲染。
         类型页签各读 counts.byType[类型]，「我的上架」读跨类型的 counts.mine；
         页签状态落 URL(?tab=mine)，刷新/回退/分享可还原 -->
    <a-tabs v-model:active-key="tab" class="mk-tabs" :class="{ 'is-searching': searching && !drill }">
      <a-tab-pane v-for="t in TYPE_TABS" :key="t.key">
        <template #tab><span class="mk-tab">{{ t.label }}<i v-if="counts" class="mk-badge">{{ counts.byType[t.key] }}</i></span></template>
      </a-tab-pane>
      <a-tab-pane key="installed">
        <template #tab><span class="mk-tab">我安装的<i v-if="counts" class="mk-badge">{{ counts.installed }}</i></span></template>
      </a-tab-pane>
      <a-tab-pane key="mine">
        <template #tab><span class="mk-tab">我的上架<i v-if="counts" class="mk-badge">{{ counts.mine }}</i></span></template>
      </a-tab-pane>
    </a-tabs>

    <div class="app-page-body">
      <MarketBody />
    </div>

    <MarketModals />
  </div>
</template>

<script setup>
// 市场页（2026-12 拆分）：974 → 装配层 + 三个子视图 + 两个域模块 + 一份口径表。
// 子视图只做渲染；列表筛选与安装动作各自成域。
import { ref, computed, provide } from 'vue'
import MarketHead from './market/MarketHead.vue'
import MarketBody from './market/MarketBody.vue'
import MarketModals from './market/MarketModals.vue'
import { useMarketList } from './market/useMarketList'
import { useMarketActions } from './market/useMarketActions'
import {
  TYPE_TABS, SORT_OPTIONS, typeIcon, stateOf, versionLabel, fmtVersion, fmtDate,
  installLabel, actionOfOf, barHeight, initialOf
} from './market/marketFormat'

/* ==================== MCP 目录（管理员入口） ==================== */
const isAdmin = ref(false)
const mcpModalOpen = ref(false)
const mcpEditItem = ref(/** @type {any} */ (null))
const openMcpModal = it => {
  mcpEditItem.value = it || null
  mcpModalOpen.value = true
}

/* ==================== 两个域模块 ==================== */
const list = useMarketList({ isAdmin })
const { counts, tab, refresh } = list
const actions = useMarketActions({ refresh })

/** MCP 个人配额（counts.mcpQuota 后端随列表下发，与四态判定同源） */
const mcpQuota = computed(() => counts.value?.mcpQuota || { used: 0, max: 10 })

/** 非作者的唯一主操作；返回 {label, run, disabled} 或 {label, text:true} */
const actionOf = it => actionOfOf(it, {
  tab: tab.value,
  mcpQuota: mcpQuota.value,
  busy: actions.busy,
  doInstall: actions.doInstall,
  install: actions.install,
  installCopy: actions.installCopy,
  openUpdate: actions.openUpdate,
  goMcpPanel: actions.goMcpPanel
})

/** 上架成功的提示写的是「市场 → 我的上架」，这里就落在那一页，别让用户自己找 */
const publishOpen = ref(false)
const onPublished = () => {
  // 发布完成直接落到「我的上架」：清掉搜索/标签，避免新条目被过滤条件挡住
  list.keyword.value = ''
  list.appliedKeyword.value = ''
  list.drill.value = false
  list.tag.value = ''
  if (tab.value !== 'mine') tab.value = 'mine'
  else list.reload(true)
}

// ==================== 子视图上下文 ====================
// provide 不会回灌给提供者自己：本文件模板用到的名字（tab/searching/drill/counts）必须本地可见。
const { searching, drill } = list

provide('mkCtx', {
  // 口径表
  TYPE_TABS, SORT_OPTIONS, typeIcon, stateOf, versionLabel, fmtVersion, fmtDate, installLabel,
  barHeight, initialOf,
  // 页面级
  isAdmin, mcpModalOpen, mcpEditItem, openMcpModal, mcpQuota, publishOpen, onPublished, actionOf,
  // 两域
  ...list, ...actions
})
</script>

<style scoped src="./market/MarketplacePage.css"></style>
