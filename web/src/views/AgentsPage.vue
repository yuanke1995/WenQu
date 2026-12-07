<template>
  <div class="app-page">
    <!-- ==================== 列表视图 ==================== -->
    <AgentListView v-if="!editing" />

    <!-- ==================== 配置视图（独立整页，不用弹窗） ==================== -->
    <AgentConfigView v-else />

    <!-- 配置历史版本：每次保存落一版快照（人设/知识范围/工具集等调优字段），可查字段级 diff、一键回滚 -->
    <AgentVersionsDrawer />

    <!-- 保存前检查（评测门禁，hint 口径）：有评测集且本次有变更/低于门槛时才弹；无评测集静默直存 -->
    <EvalGateModal v-model:open="gateOpen" :info="gateInfo" :saving="saving" @confirm="onGateConfirm" />

    <!-- 公开分享（/s/{token} 免登录对话 + iframe 嵌入 + MCP 端点） -->
    <AgentPublishModal />

    <!-- 委派编排视图 + 新建入口（模板先行） -->
    <AgentTopoModals />

    <!-- 技能正文查看（「指定」旁那几个「已选正文」入口）：本页没有会话上下文，
         给的是内置 + 名下那两份，与下拉看到的是同一份清单 -->
    <SkillContentModal :open="!!skillDoc" :name="skillDoc" :entry="skillDocEntry"
                       @update:open="v => { if (!v) skillDoc = '' }" />
  </div>
</template>

<script setup>
// 智能体页装配层：状态与动作按域拆到 ./agents/*（表单 / 可选项 / 默认值 / 列表模型 / 配置 UI），
// 模板拆成五个子视图（列表 / 配置 / 版本抽屉 / 发布弹窗 / 拓扑与新建）。
// 本文件只做三件事：拉数据、组合各域、把结果 provide 给子视图（配置视图对 form 是双向绑定，
// props 只读且会被代理成只读对象，所以走 provide/inject 而不是 props）。
import { computed, onMounted, ref, provide } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import {
  listAgents, deleteAgent, batchDeleteAgents, setNewSessionProject, listKnowledgeBases,
  listAvailableSkills, getMcpStatus, listSubAgents
} from '../api'
import EvalGateModal from '../components/agent/EvalGateModal.vue'
import SkillContentModal from '../components/SkillContentModal.vue'
import { ensureAuth, isAdminSync } from '../utils/auth'
import { useSaveShortcut } from '../utils/shortcuts'
import { useBatchSelect, reportBatchResult } from '../utils/useBatchSelect'
import { isDefault, isDisabledAgent, isBuiltin, isPreset, isSub, fmtTime } from '../agents/agentBasics'
import {
  CAP_GROUPS, capsOfGroup, memoryModeOptions, KB_FILE_TYPE_OPTIONS, KB_UPDATED_OPTIONS, SCOPE_OPTIONS as scopeOptions
} from './agents/agentCaps'
import { useAgentPublish } from '../agents/useAgentPublish'
import { useDelegationTopo } from '../agents/useDelegationTopo'
import { useAgentVersions } from '../agents/useAgentVersions'
import { parseJsonFile } from '../utils/json'
import { sessionStore } from './store'
import { downloadBlob } from '../utils/download'
import { useAgentOptions } from './agents/useAgentOptions'
import { useAgentDefaults } from './agents/useAgentDefaults'
import { useAgentListModel } from './agents/useAgentListModel'
import { useAgentForm } from './agents/useAgentForm'
import { useAgentConfigUi } from './agents/useAgentConfigUi'
import AgentListView from './agents/AgentListView.vue'
import AgentConfigView from './agents/AgentConfigView.vue'
import AgentVersionsDrawer from './agents/AgentVersionsDrawer.vue'
import AgentPublishModal from './agents/AgentPublishModal.vue'
import AgentTopoModals from './agents/AgentTopoModals.vue'

const route = useRoute()
const router = useRouter()

const loading = ref(false)
const agents = ref([])
const kbOptions = ref([])
// 管理员级身份：reload 里 ensureAuth 到位后刷新（localStorage 兜底仅在已拉取过时可靠）
const isAdmin = ref(isAdminSync())

// ==================== 各域组合 ====================
const {
  editing, editingId, editingPreset, editingUpdatedAt, scopeMode, runMode, advOpen, iconOpen,
  saving, disabledBusy, form, identityLocked, runModeOptions, runModeHint, modeChip, onRunModeChange,
  canShowStar, kbTagOptions, kbTagFetchFailed,
  openCreate, openEdit, closeEdit, save, gateOpen, gateInfo, onGateConfirm, openEvalTab,
  toggleDisabled, onEnabledSwitch, doSetDefault, applyConfigDeepLink
} = useAgentForm({ route, router, agents, reload, refreshAgentsQuiet, isAdmin, reloadSkills: () => reloadSkillOptions() })

const {
  denyOptions, toolCatalogError, loadToolCatalog,
  presetOptions, presetError, loadPermissionPresets,
  defaultPresetLabel, presetPlaceholder, approvalOptions, presetHint,
  agentDefaults, agentDefaultsError, loadAgentDefaults,
  skillOptions, skillDoc, applySkillList, reloadSkillOptions, skillRefName, openSkillDoc, skillDocEntry,
  subOptions, applyMcpStatus, applySubAgents, optionsOf, visibleSubOptions
} = useAgentOptions({ form, agents })

const {
  rawOf, isOn, globalMaxToolSteps, maxToolStepsPh, globalText, globalSuffix,
  capState, capOn, capOff, capFollowTri, capOverridden, needsPick, setCapState,
  capsOverriddenCount, recentSavedText, summaryScope, summaryCapsList,
  summaryExecution, summaryDelegation, advOverriddenCount, overrideCount
} = useAgentDefaults({
  agentDefaults, form, scopeMode, runMode, editingUpdatedAt, presetOptions, approvalOptions, defaultPresetLabel
})

const {
  FILTERS, keyword, filter, sortBy,
  scopeText, capSummary, capSummaryTitle, delegText, updatedAgo, showPubDot, canSetDefault,
  typeCounts, sections
} = useAgentListModel({ agents, kbOptions, isAdmin })

const {
  mdToolbars, mdTheme, promptPane, iconOptions, rerankOptions,
  capSegValue, capSegItems, resetOverrides, saveKeyLabel
} = useAgentConfigUi({ form, globalSuffix })

// ==================== 委派编排 / 公开发布 / 历史版本 ====================
const {
  topoOpen, topoMode, topoQuery, topoFilter, topoFocusId, topoHover, topoListEl, TOPO,
  topoRows, topoSummary, topoOrphanNames, topoOrphanTitle,
  topoFilters, topoFiltered, onTopoScroll, topoWin, topoFocus, topoMainOptions, openTopo, focusTopo,
  topoGraph, subMeta, trunc, MAIN_NAME, MAIN_LINE, SUB_NAME, SUB_LINE, toWfLoading, toWorkflow, edgeCls, nodeCls
} = useDelegationTopo({ agents, editingId, route, router })

const {
  pubVisible, pubAgentName, pubAgent, pubEnabled, pubMcpEnabled,
  pubAgentApprovalOff, pubModelRef, pubToken, pubGuestImages, pubGuestFiles,
  pubVariables, pubGuestMcp, myMcpServerChoices, myMcpServers,
  pubVisionWarn, pubVisitCount, pubLastVisitAt, pubTab,
  pubFrameW, pubFrameH, shareUrl, mcpUrl, mcpJson, iframeSnippet,
  applyPubDeepLink, openPublish, savePublish, saveMcpChecks, doRevoke
} = useAgentPublish({ agents, route, router })

const { verOpen, verLoading, verList, verExpanded, verRolling, openVersions, toggleVer, doRollback }
  = useAgentVersions({ editingId, agents, reload, openEdit })

// ==================== 复制 / 导出 / 导入（前端整包搬运，创建仍走既有保存链路） ====================
/** 导出只带配置面字段：id/发布态/管理权等运行时信息带出去只会误导导入方 */
const EXPORT_KEYS = ['name', 'icon', 'description', 'systemPrompt', 'knowledgeBaseIds', 'knowledgeTags', 'knowledgeFilter', 'knowledgeDisabled',
  'toolKnowledge', 'toolBuiltin', 'toolArtifact', 'toolWebsearch', 'toolHttp', 'httpTools',
  'toolWorkflow', 'workflowTools', 'toolMcp', 'mcps', 'toolSkill', 'skills',
  'goalEnabled', 'toolApprovalMode', 'permissionPreset', 'toolDeny', 'maxToolSteps', 'memoryMode',
  'callbackUrl', 'queryParams', 'isSubagent', 'subAgentIds']
const agentExportConfig = a => Object.fromEntries(EXPORT_KEYS.filter(k => a[k] !== undefined).map(k => [k, a[k]]))
const downloadJson = (obj, filename) => downloadBlob(JSON.stringify(obj, null, 2), filename, 'application/json')
const exportAgent = a => downloadJson({ wenquAgentExport: 1, exportedAt: new Date().toISOString(), config: agentExportConfig(a) },
  `智能体-${a.name || a.id}.json`)
const doBatchExport = () => {
  const rows = agents.value.filter(x => selected.value.includes(x.id))
  if (!rows.length) return
  downloadJson({ wenquAgentExport: 1, exportedAt: new Date().toISOString(),
    agents: rows.map(a => agentExportConfig(a)) }, '智能体配置导出.json')
  message.success(`已导出 ${rows.length} 个智能体配置`)
}
/** 复制 = 以该智能体的配置开一张新建表单：保存即创建，公开链接与默认位不随副本走 */
const copyAgent = a => {
  createOpen.value = false
  openEdit(a)
  editingId.value = ''
  editingPreset.value = false
  editingUpdatedAt.value = ''
  form.value.name = `${a.name || '未命名'}-副本`
  form.value.isDefault = false
  form.value.disabled = 0
  // 内置标记驱动表单的名称/图标锁定与保存裁剪——复制产物是普通新建智能体，必须清掉；
  // 问渠品牌标是内置「问渠」专属图标，副本改回默认图标
  form.value.isBuiltin = 0
  if (isBuiltin(a) && form.value.icon === 'wenqu') form.value.icon = ''
}
const confirmDelete = a => Modal.confirm({
  title: '删除该智能体？',
  content: `「${a.name}」将从对话页可选项中移除；如有公开链接同时失效，配置历史版本一并删除。`,
  okText: '删除', okType: 'danger', cancelText: '取消',
  onOk: () => doDelete(a.id)
})

// ==================== 新建入口：模板先行 ====================
const createOpen = ref(false)
const importInput = ref(null)
const openCreateEntry = () => { createOpen.value = true }
const startBlank = () => { createOpen.value = false; openCreate() }
/** 可复制 = 有管理权的智能体（含内置：管理员能把它当模板，产物是自己的普通智能体） */
const copyableAgents = computed(() => agents.value.filter(a => a.manageable))
const pickImportFile = () => importInput.value && importInput.value.click()
const onImportFile = ev => {
  const f = ev.target.files && ev.target.files[0]
  ev.target.value = ''
  if (!f) return
  const rd = new FileReader()
  rd.onload = () => {
    let data = null
    try { data = parseJsonFile(rd.result) } catch (e) { message.error('不是有效的 JSON 文件'); return }
    const cfg = data && data.wenquAgentExport === 1
      ? (data.config || (Array.isArray(data.agents) ? data.agents[0] : null))
      : null
    if (!cfg || !cfg.name) { message.error('文件里没有可识别的智能体配置（请用「导出 JSON」或「批量导出」生成的文件）'); return }
    createOpen.value = false
    // 导入走与复制同一条路径：把配置载入新建表单，用户检查后再保存
    openEdit({ ...cfg, isBuiltin: 0 })
    editingId.value = ''
    editingPreset.value = false
    editingUpdatedAt.value = ''
    form.value.isDefault = false
    form.value.disabled = 0
    message.info('配置已载入，确认后点「保存」即创建为新智能体')
  }
  rd.readAsText(f)
}

/**
 * 试一试：先按「新建对话」的同一套规则开一条空白会话，再把该助手钉成这一会话下一问的作答方。
 * 走跨页 tick 而不是 ?agent=：新建会话会重写地址为 ?sid=...，query 里的兄弟参数会被抹掉；
 * 预选值交给会话落位链路（sessionStore.newChatAgent → createNewSession 的 presetAgentId）才不会丢。
 */
const tryAgent = a => {
  setNewSessionProject('')              // 试一试不继承侧栏上次选中的工作区
  sessionStore.newChatAgent = String(a.id)
  sessionStore.newChatTick++
  router.push({ path: '/chat' })
}

// ==================== 数据加载 ====================
/** 只重拉智能体清单、不翻 loading：启停这类原地动作后整页会闪一次骨架屏，看不出改了什么又丢了位置 */
async function refreshAgentsQuiet () {
  try {
    const ar = await listAgents()
    if (!ar || !ar.success || !Array.isArray(ar.data)) return
    agents.value = ar.data
    // 与 reload 同一口径：已被删掉的 id 从批量勾选集合里清掉
    const alive = new Set(agents.value.map(x => x.id))
    selected.value = selected.value.filter(id => alive.has(id))
  } catch (e) { /* 静默：列表停在旧数据，下次刷新会补齐 */ }
}

async function reload () {
  loading.value = true
  try {
    // 身份先就位：本页多处按管理员身份决定给不给入口（设为默认、删除内置等）
    const me = await ensureAuth()
    isAdmin.value = me.admin
    // 全局默认值走 /agent/config-defaults（登录用户可读），不再按身份分叉拉管理端的 /config
    const [ar, dr, sr, mr, xr] = await Promise.all([
      listAgents(), listKnowledgeBases(), listAvailableSkills().catch(() => null), getMcpStatus(), listSubAgents(),
      // 能力名册：结果写进 denyOptions / toolCatalogError，失败不阻断本页其余加载
      loadToolCatalog(),
      // 权限档位名册：同上，失败写 presetError，界面上给重试入口
      loadPermissionPresets(),
      // 全局默认值：同上，失败写 agentDefaultsError，界面上给重试入口
      loadAgentDefaults()
    ])
    if (ar.success && ar.data) agents.value = ar.data
    // 批量勾选与现存列表对账：已被删掉的 id 从选中集合里清掉（避免批量操作撞「不存在」）
    const alive = new Set(agents.value.map(x => x.id))
    selected.value = selected.value.filter(id => alive.has(id))
    if (dr.success && dr.data) {
      const list = Array.isArray(dr.data) ? dr.data : (dr.data.list || [])
      kbOptions.value = list.map(k => ({
        value: k.id,
        // 选中后的标签只留库名：带文档数的长标签会把多选输入框撑成两三行
        label: k.name,
        title: k.docCount != null ? `${k.name}（${k.docCount} 个文档）` : k.name
      }))
    }
    // 技能与 MCP Server 的可选项（供「指定」模式下的多选）
    // /skill/available 直接给数组（只读清单，管理动作已由框架技能工具承担）
    // value 存**引用串**而非裸名：个人技能是个人资产，{uid}/{name} 才能精确绑定到归属人，
    // 避免别人用同名但内容不同的资源时被张冠李戴；内置技能后端给的 ref 就是裸名（人人都有）。
    if (sr && sr.success && Array.isArray(sr.data)) applySkillList(sr.data)
    if (mr && mr.success && mr.data) {
      applyMcpStatus(mr.data)
      // 发布弹窗「游客可用 MCP 工具」的候选池与弹窗共用同一个 ref（在 useAgentPublish 里持有）
      myMcpServers.value = (mr.data.servers || [])
        .filter(s => s.enabled)
        .map(s => ({ name: s.name, connected: !!s.connected }))
    }
    // 可委派的子智能体
    if (xr && xr.success && Array.isArray(xr.data)) applySubAgents(xr.data)
  } catch (e) { message.error(e.message || '加载失败') }
  finally { loading.value = false }
}

const doDelete = async id => {
  try {
    const r = await deleteAgent(id)
    if (r.success) { message.success('已删除'); await reload() }
    else message.error(r.msg || '删除失败')
  } catch (e) { message.error(e.message || '删除失败') }
}

// ==================== 批量操作：内置智能体不可删，不进勾选范围 ====================
const batchBusy = ref(false)
/** 可勾选集合 = 当前搜索过滤后的非内置智能体（两组：主 + 子；平台预置同样不可删） */
const selectableIds = computed(() =>
  sections.value.flatMap(sec => sec.members.filter(a => !isBuiltin(a) && !isPreset(a)).map(a => a.id)))
const {
  batchMode, selected, allChecked, someChecked, toggleSelect, toggleBatchMode, toggleAll
} = useBatchSelect(selectableIds)

/** 批量结果汇报：全成功走 message；有失败逐条弹 Modal 列出原因（不静默吞） */
const reportBatch = (r, verb) => reportBatchResult(r, verb, '个智能体', { message, Modal })

const doBatchDelete = () => {
  Modal.confirm({
    title: `删除选中的 ${selected.value.length} 个智能体？`,
    content: '对话页将不再可选；内置智能体不可删（后端逐条拒绝并给出原因）。',
    okText: '删除', okType: 'danger', cancelText: '取消',
    onOk: async () => {
      batchBusy.value = true
      try {
        const r = await batchDeleteAgents([...selected.value])
        reportBatch(r, '删除')
        await reload()
      } catch (e) {
        message.error('批量删除失败：' + (e.message || ''))
      } finally {
        batchBusy.value = false
      }
    }
  })
}

// ==================== 交给子视图 ====================
provide('agentPageCtx', {
  // 列表视图
  FILTERS, agents, sections, loading, filter, sortBy, keyword, typeCounts,
  batchMode, selected, allChecked, someChecked, toggleSelect, toggleAll, toggleBatchMode,
  batchBusy, doBatchExport, doBatchDelete, reload, openTopo, openCreateEntry, openEdit, tryAgent,
  openPublish, copyAgent, exportAgent, openVersions, doSetDefault, toggleDisabled, confirmDelete,
  isDefault, isBuiltin, isPreset, isSub, isDisabledAgent, canSetDefault, showPubDot,
  scopeText, capSummary, capSummaryTitle, delegText, updatedAgo, fmtTime,
  // 配置视图
  editing, editingId, editingPreset, form, saving, closeEdit, save, openEvalTab,
  canShowStar, identityLocked, modeChip, summaryScope, capsOverriddenCount, advOverriddenCount,
  runMode, runModeOptions, runModeHint, onRunModeChange, disabledBusy, onEnabledSwitch,
  iconOpen, iconOptions, promptPane, mdTheme, mdToolbars, saveKeyLabel,
  scopeMode, scopeOptions, kbOptions, kbTagOptions, kbTagFetchFailed, KB_FILE_TYPE_OPTIONS, KB_UPDATED_OPTIONS,
  CAP_GROUPS, capsOfGroup, capSegValue, capSegItems, globalText, globalSuffix, capOverridden, resetOverrides,
  needsPick, optionsOf, setCapState, skillRefName, openSkillDoc,
  presetOptions, presetPlaceholder, presetError, presetHint, loadPermissionPresets,
  approvalOptions, memoryModeOptions, visibleSubOptions, subOptions, toWorkflow, toWfLoading,
  advOpen, denyOptions, toolCatalogError, loadToolCatalog, maxToolStepsPh, rerankOptions,
  agentDefaultsError, loadAgentDefaults,
  summaryCapsList, summaryExecution, summaryDelegation, overrideCount, recentSavedText,
  // 版本抽屉
  verOpen, verLoading, verList, verExpanded, verRolling, toggleVer, doRollback,
  // 发布弹窗
  pubVisible, pubAgent, pubAgentName, pubEnabled, pubVisitCount, pubLastVisitAt,
  pubModelRef, pubMcpEnabled, myMcpServerChoices, pubGuestMcp, pubAgentApprovalOff,
  pubGuestImages, pubGuestFiles, pubVariables, pubVisionWarn, pubTab, pubToken,
  pubFrameW, pubFrameH, shareUrl, iframeSnippet, mcpUrl, mcpJson,
  savePublish, saveMcpChecks, doRevoke,
  // 拓扑与新建入口
  topoOpen, topoMode, topoQuery, topoFilter, topoFilters, topoRows, topoFiltered, topoSummary,
  topoOrphanTitle, topoOrphanNames, topoFocusId, topoFocus, topoMainOptions, topoHover,
  topoGraph, topoWin, topoListEl, onTopoScroll, focusTopo, edgeCls, nodeCls, subMeta, trunc,
  TOPO, MAIN_NAME, MAIN_LINE, SUB_NAME, SUB_LINE,
  createOpen, copyableAgents, startBlank, pickImportFile, onImportFile, importInput,
  // 页面模板还要的零散键
  skillDoc, skillDocEntry
})

onMounted(async () => { await reload(); applyPubDeepLink(); applyConfigDeepLink() })
useSaveShortcut(() => !!editingId.value && !identityLocked.value, save)
</script>

<style scoped src="./agents/AgentsPage.css"></style>
