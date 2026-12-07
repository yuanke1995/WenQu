<template>
  <div class="app-page">
    <div class="app-page-head">
      <h3 class="app-page-title">系统设置</h3>
      <span v-if="dirtyCount" class="dirty-hint">有 {{ dirtyCount }} 项已修改未保存</span>
      <button class="app-btn" style="margin-left:auto" :disabled="!dirtyCount" :class="{ dis: !dirtyCount }" @click="save">
        <save-outlined /> 保存配置{{ dirtyCount ? `（${dirtyCount} 项改动）` : '' }}
      </button>
    </div>

    <SettingsTierStat />

    <div v-if="!schemaLoaded" class="app-card" style="margin:16px 20px">
      <span class="head-hint-plain">正在加载配置字段定义…</span>
    </div>
    <div v-else class="set-body">
      <SettingsNav />

      <!-- 右侧：当前分组表单。fill 模式（运行状态页签）整块按视口高度铺满，
           滚动交给内部表格，见 .set-panel--fill 的注释 -->
      <section class="set-content" :class="{ 'set-panel--fill': isFillPanel }">
        <a-spin :spinning="loading" :class="{ 'set-spin--fill': isFillPanel }">
          <div class="set-panel-head" :class="{ 'set-spin-fill__item': isFillPanel }">
            <h3 class="app-page-title">{{ currentPanel?.title }}</h3>
            <button v-if="!NO_RESET.includes(activeFormPanel)" class="app-btn ghost" :disabled="resettingKey === activeFormPanel" @click="onResetGroup(activeFormPanel)">
              恢复本组默认
            </button>
            <!-- 工程参数铺开开关：放面板头而不是 cfg-fold-bar——工具条只在两组以上出现，
                 「调试设置」这类全工程参数的面板会被它自己挡掉 -->
            <label v-if="showEngineSwitch" class="engine-switch" :class="{ 'engine-switch--on': showEngine }">
              <a-switch size="small" :checked="showEngine" @change="v => { showEngine = v }" />
              <span>工程参数 {{ engineHiddenCount }} 项<span class="engine-switch-hint">{{ showEngine ? '· 已展开' : '· 已收起' }}</span></span>
            </label>
          </div>

          <div class="app-card set-card">
            <!-- RAG 参数收进「检索设置」：检索参数已归各知识库（全局默认值层退役），
                 检索页签只剩关键词引擎（上下文控制页签已退役：知识块填充上限下放个人设置；
                 解析并发页签已退役：仅剩的问答对生成并发归「定时任务 → 文档解析队列」，
                 与解析并发数同节）；
                 导航仍只保留一个「检索设置」（与工具调用把「联网搜索」并进去同一个做法）。
                 pane 留空只当页签条，内容在下方按 ragTab 对应的 panel 字段渲染 -->
            <a-tabs v-if="current === 'retrieval'" v-model:active-key="ragTab" class="sched-tabs">
              <a-tab-pane key="retrieval" tab="关键词引擎" />
            </a-tabs>
            <!-- 工具相关面板的合并入口：总开关 / 联网搜索（沙盒相关设置归「沙盒」面板）——
                 避免左侧导航随工具面板膨胀；页签风格与「定时任务」一致（a-tabs），
                 pane 留空只当页签条，内容在下方按 toolTab 对应的 panel 字段渲染 -->
            <a-tabs v-if="current === 'tool'" v-model:active-key="toolTab" class="sched-tabs">
              <a-tab-pane key="tool" tab="总开关" />
              <a-tab-pane key="webSearch" tab="联网搜索" />
            </a-tabs>
            <!-- 定时任务面板内容多（参数表单 + 任务状态 + 执行日志 + 索引与健康），用页签组织避免一页滚到底。
                 页签风格与「智能体」hub 一致（a-tabs）；pane 留空只当页签条，内容在下方按 maintTab 切换。
                 「索引与健康」不跟任务表同屏：运行状态是 fill 模式（表格体按容器高限高、外层不滚），
                 把索引/健康卡塞在表格下面会被 overflow:hidden 裁掉，且两者本来就不属于周期任务 -->
            <a-tabs v-if="current === 'maintenance'" v-model:active-key="maintTab" class="sched-tabs">
              <a-tab-pane key="config" tab="参数配置" />
              <a-tab-pane key="status" tab="运行状态" />
              <a-tab-pane key="logs" tab="执行日志" />
              <a-tab-pane key="index" tab="索引与健康" />
            </a-tabs>

            <a-form :label-col="{ span: 8 }" :wrapper-col="{ span: 16 }" @submit.prevent>
              <a-alert v-if="isMaintConfig" type="info" show-icon
                       message="这里只放不属于任何定时任务的通用参数。某个任务自己的间隔与专属参数（保留期、并发、超时等），在「运行状态」页签展开对应任务就地调整。" />
              <SettingsConfigForm />
              <SettingsDeployProps />
              <SettingsMailOps />
              <SettingsSchedule />
              <SettingsIndexOps />
              <SettingsRunLogs />
            </a-form>
          </div>
        </a-spin>
      </section>
    </div>
  </div>
</template>

<script setup>
// 系统设置页（2026-12 拆分）：1468 → 装配层 + 八个子视图 + 五个域模块 + 一份口径表。
// 子视图只做渲染；schema 表单、折叠视图、定时任务、索引健康、连接探测各自成域。
import { ref, computed, provide, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { SaveOutlined } from '@ant-design/icons-vue'
import { PANELS, TIPS } from '../configSchema'
import SettingsTierStat from './settings/SettingsTierStat.vue'
import SettingsNav from './settings/SettingsNav.vue'
import SettingsConfigForm from './settings/SettingsConfigForm.vue'
import SettingsDeployProps from './settings/SettingsDeployProps.vue'
import SettingsMailOps from './settings/SettingsMailOps.vue'
import SettingsSchedule from './settings/SettingsSchedule.vue'
import SettingsIndexOps from './settings/SettingsIndexOps.vue'
import SettingsRunLogs from './settings/SettingsRunLogs.vue'
import { useSettingsSchema } from './settings/useSettingsSchema'
import { useSettingsFold } from './settings/useSettingsFold'
import { useSettingsSchedule } from './settings/useSettingsSchedule'
import { useSettingsIndex } from './settings/useSettingsIndex'
import { useSettingsProbe } from './settings/useSettingsProbe'
import { fmtInterval, fmtEpoch, fmtDuration, fmtCountdown, fmtTs } from './settings/settingsFormat'

const route = useRoute()
const router = useRouter()

/* ==================== 面板与页签 ==================== */
const current = ref('chat')
const currentPanel = computed(() => PANELS.find(p => p.key === current.value))
const toolTab = ref('tool')
const ragTab = ref('retrieval')
// activeFormPanel = 当前实际渲染字段所属的 panel key（「恢复本组默认」按它算）
const activeFormPanel = computed(() => current.value === 'tool'
  ? toolTab.value
  : current.value === 'retrieval' ? ragTab.value : current.value)

/* ==================== 定时任务域（先建：折叠视图要用它的 taskOwnedKeys） ==================== */
// schema 域与折叠视图互相依赖（折叠要 form，schema 就绪回调要折叠的深链），
// 用可变转发器打破循环：先给空函数，两者都建好后再回填。
let onSchemaReadyNow = () => {}
const schema = useSettingsSchema({
  activeFormPanel,
  groupLabel: key => fold.groupLabel(key),
  onSchemaReady: () => onSchemaReadyNow()
})
const { form, initialPayload, buildPayload } = schema

const sched = useSettingsSchedule({ form, initialPayload, buildPayload, current })
const { maintTab, scheduleTasks } = sched

/** 已被「运行状态」页签收走的配置键（间隔键 + 各任务 relatedKeys），参数配置页签一律不再渲染 */
const taskOwnedKeys = computed(() => {
  const s = new Set()
  for (const t of scheduleTasks.value) {
    if (t.configKey) s.add(t.configKey)
    for (const k of t.relatedKeys || []) s.add(k)
  }
  return s
})

const fold = useSettingsFold({
  route, router, current, activeFormPanel, toolTab, form,
  isMaintConfig: computed(() => current.value === 'maintenance' && maintTab.value === 'config'),
  taskOwnedKeys, scheduleTasks
})
onSchemaReadyNow = () => {
  fold.applyPanelDeepLink(route.query.panel)
  fold.applyFieldDeepLink()
}

/* ==================== 索引健康 / 连接探测 ==================== */
const index = useSettingsIndex()
const probe = useSettingsProbe({ form })

// 「索引与健康」页签是索引运维卡的唯一宿主：切进来时补拉一次
watch(maintTab, v => { if (v === 'index') { index.loadIndexOps(); index.loadHealth(); index.ensureIdxKbOptions() } })
watch(() => current.value, v => {
  if (v !== 'maintenance') return
  if (maintTab.value === 'index') { index.loadIndexOps(); index.loadHealth(); index.ensureIdxKbOptions() }
})

// 进页即拉一次配置快照，避免字段清单/默认值比表单渲染晚一拍
schema.fetchAndFill()

// ==================== 子视图上下文 ====================
// provide 不会回灌给提供者自己：本文件模板用到的名字必须本地可见。
const {
  dirtyCount, save, loading, schemaLoaded, NO_RESET, resettingKey, onResetGroup, sources, secretHints, deployRows
} = schema
const {
  showEngine, engineHiddenCount, showEngineSwitch, tierStats, panelTier, navPanels, groupLabel,
  formBlocks, cfgBlocks, cfgGroupsAll, cfgGroups, cfgTotalCount, showCfgBar, allCfgOpen,
  cfgKeyword, closedFolds, isFoldOpen, toggleFold, toggleAllFold, openEngineSection
} = fold

const pageCtx = {
  // 面板与页签
  route, router, current, currentPanel, toolTab, ragTab, activeFormPanel, maintTab,
  isMaintConfig: computed(() => current.value === 'maintenance' && maintTab.value === 'config'),
  // 「定时任务」只有「参数配置」页签出表单，其余页签各走自己的分支
  showsConfigForm: computed(() => current.value !== 'maintenance' || (current.value === 'maintenance' && maintTab.value === 'config')),
  // 表单
  form, sources, secretHints, loading, save, schemaLoaded, dirtyCount, NO_RESET, resettingKey, onResetGroup,
  deployRows,
  // 折叠视图
  showEngine, engineHiddenCount, showEngineSwitch, tierStats, panelTier, navPanels, groupLabel,
  formBlocks, cfgBlocks, cfgGroupsAll, cfgGroups, cfgTotalCount, showCfgBar, allCfgOpen,
  cfgKeyword, closedFolds, isFoldOpen, toggleFold, toggleAllFold, openEngineSection,
  // 字段提示表（SchemaField 的 tips 与专属参数 tooltip 共用）
  TIPS,
  // 定时任务
  ...sched,
  // 索引健康 / 探测
  ...index, ...probe,
  // 格式化
  fmtInterval, fmtEpoch, fmtDuration, fmtCountdown, fmtTs
}
provide('setPageCtx', pageCtx)
</script>

<style scoped src="./settings/SettingsPage.css"></style>
