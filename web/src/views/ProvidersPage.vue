<template>
  <!-- 页面骨架与「智能体 / 技能 / MCP 外部工具」Tab 完全一致：标题栏（页名 sr-only + 说明 + 主操作）+ 带内边距的内容区 -->
  <div class="app-page">
    <!-- 配置引导深链：交代「从哪来、做完回哪去」，保存后自动回跳，用户不必自己找路 -->
    <div v-if="setupMode" class="pv-setup-bar">
      <InfoCircleOutlined />
      <span>正在完成配置引导 · 添加并保存模型后会自动返回对话页</span>
      <button class="app-link-btn" type="button" @click="backToGuide">返回配置引导</button>
    </div>
    <div class="app-page-head pv-page-head">
      <!-- 页名与 Tab 名重复，标题仅保留给读屏器（sr-only），视觉上从统计起头 -->
      <h1 class="app-page-title sr-only">模型供应商</h1>
      <span class="head-count">共 <b>{{ list.length }}</b> 个供应商 · 已启用 <b>{{ enabledCount }}</b> · 模型 <b>{{ modelTotal }}</b> 个</span>
      <template v-if="list.length">
        <!-- 健康度分段筛选：先看「有几家红了」比看总数更有行动价值，数字常驻在标签里 -->
        <a-segmented v-model:value="healthFilter" :options="filterOptions" size="small" />
        <a-select v-model:value="sortKey" size="small" :options="sortOptions" style="width:128px" />
        <a-input v-model:value="searchKw" size="small" allow-clear placeholder="搜索供应商或模型" class="pv-search">
          <template #prefix><search-outlined /></template>
        </a-input>
      </template>
      <div class="pv-head-acts">
        <!-- 图标工具组：矩阵（懒加载对比）与全部重新核验（对可见启用供应商批量探测） -->
        <a-tooltip title="模型矩阵：同名模型跨供应商比价与备份">
          <button class="app-icon-btn" @click="openMatrix"><partition-outlined /></button>
        </a-tooltip>
        <a-tooltip title="全部重新核验（当前筛选可见的启用供应商）">
          <button class="app-icon-btn" :disabled="verifyAllBusy" @click="doVerifyVisible"><reload-outlined :spin="verifyAllBusy" /></button>
        </a-tooltip>
        <button class="app-icon-btn" :class="{ 'pv-view-on': view === 'card' }" title="卡片视图" @click="setView('card')"><appstore-outlined /></button>
        <button class="app-icon-btn" :class="{ 'pv-view-on': view === 'table' }" title="表格视图" @click="setView('table')"><table-outlined /></button>
        <button class="app-btn" @click="openCreate">
          <plus-outlined /> 新建供应商
        </button>
        <!-- 批量区（分隔线独立成区，不与常规按钮挤作一堆）。默认收起，点「批量管理」进入批量模式；
             开关放最右：进出模式自身位置不动；列表里的供应商都是自己可管理的，可勾选 -->
        <div v-if="list.length" class="batch-group">
          <template v-if="batchMode">
            <a-checkbox :checked="allChecked" :indeterminate="someChecked" @change="toggleAll">全选</a-checkbox>
            <button class="app-btn ghost small" :disabled="!selected.length || batchBusy" @click="doBatchEnabled(true)">启用</button>
            <button class="app-btn ghost small" :disabled="!selected.length || batchBusy" @click="doBatchEnabled(false)">停用</button>
            <button class="app-btn ghost small" :disabled="!selected.length || batchBusy" @click="doBatchVerify">批量核验</button>
            <button class="app-btn ghost small batch-del" :disabled="!selected.length || batchBusy" @click="doBatchDelete">删除</button>
          </template>
          <button class="app-btn ghost small" :class="{ 'batch-on': batchMode }" @click="toggleBatchMode">{{ batchMode ? '退出管理' : '批量管理' }}</button>
        </div>
      </div>
    </div>

    <div class="app-page-body">
      <!-- 列表（卡片 / 表格 / 空态）：见 ./providers/ProviderListView.vue -->
      <ProviderListView :list="list" :filtered-list="filteredList" :loading="loading" :first-load="firstLoad"
                        :view="view" :batch-mode="batchMode" :selected="selected" :verifying-ids="verifyingIds"
                        :me="me" :table-cols="tableCols" :type-summary="typeSummary"
                        @toggle="onToggle" @verify="doVerify" @open-refs="openRefs" @open-matrix="openMatrix"
                        @open-models="openModels" @edit="openEdit" @confirm-delete="confirmDelete"
                        @create="openCreate" @reset-filters="resetFilters" @toggle-select="toggleSelect" />
    </div>

    <!-- 新建/编辑供应商：见 ./providers/ProviderEditModal.vue -->
    <ProviderEditModal v-model:show-edit="showEdit" v-model:icon-url="iconUrl"
                       :editing="editing" :form="form" :saving="saving" :testing="testing" :test-result="testResult"
                       :api-key-visible="apiKeyVisible" :api-key-type="apiKeyType"
                       :picked-brand="pickedBrand" :icon-expanded="iconExpanded" :icon-keys="iconKeys"
                       :icon-row-text="iconRowText" :name-error="nameError" :url-error="urlError"
                       @pick-brand="onPickBrand" @pick-icon="onPickIcon" @toggle-key="apiKeyVisible = !apiKeyVisible"
                       @toggle-icons="iconExpanded = !iconExpanded" @touch-name="nameTouched = true"
                       @touch-url="urlTouched = true" @test="onTest" @save="save" />

    <!-- 管理模型：见 ./providers/ProviderModelsModal.vue -->
    <ProviderModelsModal :show-models="showModels" :model-provider="modelProvider" :models="models"
                         :candidates="candidates" :candidate-keyword="candidateKeyword" :fetching="fetching"
                         :saving-models="savingModels" :filtered-candidates="filteredCandidates"
                         :in-models="inModels" :row-changed="rowChanged" :test-state="testState"
                         @cancel="onModelsCancel" @fetch="onFetch" @add-model="openModelAdd()"
                         @import-all="importAllCandidates" @add-candidate="addCandidate"
                         @edit-model="openModelEdit" @test-model="doTestModel" @remove-row="removeRow"
                         @save="saveModels" @collapse-candidates="candidates = []"
                         @update:candidate-keyword="v => candidateKeyword = v" />

    <!-- 添加/编辑模型配置：见 ./providers/ModelConfigModal.vue -->
    <ModelConfigModal :edit-open="editOpen" :edit-is-new="editIsNew" :edit-id-locked="editIdLocked"
                      :edit-form="editForm" :edit-levels="editLevels" :default-level-options="defaultLevelOptions"
                      :budget-conflict="budgetConflict" :edit-cap-applies="editCapApplies"
                      :edit-tool-applies="editToolApplies" :edit-chat-only="editChatOnly"
                      :dialect-options="dialectOptions" :resolved-label="resolvedLabel" :dialect-warn="dialectWarn"
                      :dialect-has-effort="dialectHasEffort" :dialect-has-budget="dialectHasBudget"
                      :builtin-effort="builtinEffort" :builtin-budget="builtinBudget" :overridden="overridden"
                      @cancel="onEditCancel" @reset="resetEditForm" @apply="applyModelEdit"
                      @toggle-level="toggleEditLevel"
                      @clear-override="clearOverride" />

    <!-- 被引用清单：见 ./providers/ProviderRefsModal.vue -->
    <ProviderRefsModal v-model:show-refs="showRefs" v-model:replace-target="replaceTarget"
                       :refs-title="refsTitle" :refs-loading="refsLoading" :refs-data="refsData"
                       :refs-off="refsOff" :refs-provider="refsProvider" :me="me"
                       :replace-options="replaceOptions" :replaceable-count="replaceableCount"
                       :replacing="replacing" :clearing="clearing" :re-enabling="reEnabling"
                       @replace-all="doReplaceAllRefs" @jump="jumpRef" @clear-sessions="clearSessionModels"
                       @re-enable="reEnableFromRefs" />

    <!-- 模型矩阵：见 ./providers/ProviderMatrixModal.vue -->
    <ProviderMatrixModal v-model:show-matrix="showMatrix" :matrix-loading="matrixLoading"
                         :matrix-data="matrixData" :entry-health="entryHealth" :entry-price-text="entryPriceText" />
  </div>
</template>

<script setup>
// 模型供应商页（装配层）：列表 / 新建编辑 / 管理模型 / 模型配置 / 引用清单 / 模型矩阵 六个子组件，
// 逻辑在 ./providers/ 下的域模块里。本文件只负责：持有一份供应商列表、把域模块接起来、
// 处理深链（配置引导 / ?action=new-provider|add-model）。
import { ref, computed, onMounted, provide } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import { PlusOutlined, SearchOutlined, ReloadOutlined, AppstoreOutlined, TableOutlined,
         PartitionOutlined, InfoCircleOutlined } from '@ant-design/icons-vue'
import { refreshSetupGuide } from '../utils/setupGuide'
import { useBatchSelect, reportBatchResult } from '../utils/useBatchSelect'
import {
  listProviders, createProvider, updateProvider, setProviderEnabled, deleteProvider,
  listProviderModels, saveProviderModels, fetchProviderModels, testProvider,
  listReasoningDialects, guessReasoningDialect,
  getUserPreference, setUserPreference,
  batchDeleteProviders, batchSetProvidersEnabled, listProviderReferences,
  clearProviderSessionModels,
  verifyProvider, verifyProvidersBatch, verifyStaleProviders,
  providerMatrix, replaceProviderReferences
} from '../api'
import ProviderListView from './providers/ProviderListView.vue'
import ProviderEditModal from './providers/ProviderEditModal.vue'
import ProviderModelsModal from './providers/ProviderModelsModal.vue'
import ModelConfigModal from './providers/ModelConfigModal.vue'
import ProviderRefsModal from './providers/ProviderRefsModal.vue'
import ProviderMatrixModal from './providers/ProviderMatrixModal.vue'
import { useProviderList } from './providers/useProviderList'
import { useProviderRefs, refTotalOf } from './providers/useProviderRefs'
import { useProviderModels } from './providers/useProviderModels'
import { useModelEditForm } from './providers/useModelEditForm'
import { useProviderForm } from './providers/useProviderForm'
import { useModelTestStates } from './providers/useModelTestStates'
import { TYPE_META } from './providers/providerTypes'
import { authUser } from '../utils/auth'

const route = useRoute()
const router = useRouter()

// 配置引导深链：顶部返回条 + 模型保存后自动回跳（from=setup 由引导清单带上）
const setupMode = computed(() => route.query.from === 'setup')
// 建供应商成功后要接着预选的新模型类型（深链落不到已有供应商时用）
const pendingSetupType = ref('')
const backToGuide = async () => {
  await refreshSetupGuide(true)
  router.push('/chat')
}

// 当前登录人 uid（归属提示只用它判断「这是不是别人的供应商」）
const me = computed(() => authUser.value?.user || '')

// ---- 供应商列表：唯一真源（任何增删改后矩阵缓存都作废） ----
const list = ref(/** @type {any[]} */ ([]))
const loading = ref(false)
const selectableIds = computed(() => list.value.filter((p) => p.manageable).map((p) => p.id))
const {
  batchMode, selected, allChecked, someChecked, toggleSelect, toggleBatchMode, toggleAll
} = useBatchSelect(selectableIds)
const batchBusy = ref(false)

const reload = async () => {
  loading.value = true
  try {
    const r = await listProviders()
    list.value = (r && r.data) || []
    // 勾选与现存列表对账：已被删掉的 id 从选中集合里清掉（避免批量操作撞「不存在」）
    const alive = new Set(list.value.map((x) => x.id))
    selected.value = selected.value.filter((id) => alive.has(id))
    // 列表是模型/核验/引用的唯一真源：任何增删改后矩阵缓存都作废，下次打开矩阵重新拉一次
    matrixData.value = null
  } catch (e) {
    message.error(e.message || '供应商列表加载失败')
  } finally {
    loading.value = false
  }
}

const {
  healthFilter, sortKey, searchKw, view, setView, firstLoad, sortOptions,
  filterOptions, filteredList, resetFilters,
  verifyingIds, verifyAllBusy, doVerify, doVerifyVisible, doBatchVerify,
  showMatrix, matrixLoading, matrixData, openMatrix, entryHealth, entryPriceText
} = useProviderList({ api: { verifyProvider, verifyProvidersBatch, providerMatrix }, message, Modal, list, selected, batchBusy, reload })

const testApi = useModelTestStates()
const { testState, clearTestState } = testApi

// 编辑表单要拿到「待保存模型列表」，模型登记要拿到「编辑表单的动作」——两域互指。
// 待保存列表的 ref 由页面先建，两个域拿的就是同一个 ref（编辑「确定」写回的行必须就是保存时读到的行）。
// 注意别用「占位 ref 再回填另一个 ref」：ref 套 ref 后 models.value 是 Ref 代理而非数组，确定即崩。
const stagingModels = ref(/** @type {any[]} */ ([]))
const editFormApi = useModelEditForm({
  api: { listReasoningDialects, guessReasoningDialect },
  message, Modal, models: stagingModels, clearRowTestState: clearTestState
})
const {
  editOpen, editIsNew, editIdLocked, editForm, editLevels, defaultLevelOptions, budgetConflict,
  editCapApplies, editToolApplies, editChatOnly, onEditCancel,
  dialectOptions, resolvedLabel, dialectWarn, dialectHasEffort, dialectHasBudget,
  builtinEffort, builtinBudget, overridden, clearOverride, autoProfile,
  openModelAdd, openModelEdit, resetEditForm, toggleEditLevel, applyModelEdit
} = editFormApi

const modelsApi = useProviderModels({
  api: { listProviderModels, saveProviderModels, fetchProviderModels, testProvider },
  message, Modal, router, setupMode, reload, models: stagingModels,
  editFormApi, testApi, refreshSetupGuide,
  // 首次登记聊天模型时自动设默认：省掉「再去个人设置选一次」那一步；已有默认就不动
  onModelsSaved: async ({ providerId, chatModelIds }) => {
    if (!chatModelIds.length) return
    const pref = await getUserPreference()
    if (pref && pref.success && !(pref.data && pref.data.defaultModel)) {
      await setUserPreference({ defaultModel: `${providerId}/${chatModelIds[0]}` })
    }
  }
})
const {
  showModels, modelProvider, models, candidates, candidateKeyword, fetching, savingModels,
  filteredCandidates, inModels, openModels, onModelsCancel, onFetch, addCandidate,
  importAllCandidates, removeRow, doTestModel, saveModels, rowChanged
} = modelsApi

const {
  showEdit, editing, form, saving, testing, testResult,
  apiKeyVisible, apiKeyType, pickedBrand, iconExpanded, nameTouched, urlTouched, nameError, urlError,
  iconKeys, iconRowText, iconUrl, onPickIcon, onPickBrand, openCreate, openEdit, save, onTest
} = useProviderForm({
  api: { createProvider, updateProvider, listProviderModels, fetchProviderModels, testProvider },
  message, Modal, list, pendingSetupType, reload,
  openModels, openModelAdd
})

const {
  showRefs, refsLoading, refsProvider, refsData, refsOff, refsTitle, replaceTarget, replacing,
  replaceOptions, replaceableCount, clearing, reEnabling,
  openRefs, jumpRef, clearSessionModels, reEnableFromRefs, doReplaceAllRefs, loadRefs
} = useProviderRefs({
  api: { listProviderReferences, clearProviderSessionModels, setProviderEnabled, replaceProviderReferences },
  message, Modal, router, list, me, reload
})

// ---- 启停 / 删除（引用处置在域模块里，这里只做列表动作） ----
/**
 * 启停开关。停用不是终点：开关只让模型「不再可选」，钉着它的地方一处都不会自己解开。
 * 所以停用成功后立刻把还挂在上面的位置摊开（有引用就弹清单、没引用才报一句干净），
 * 而不是等用户回到聊天页撞一句「所在的供应商已停用」。
 */
const onToggle = async (p, v) => {
  try {
    await setProviderEnabled(p.id, v)
    p.enabled = v
    if (v) {
      p.refCount = 0
      return
    }
    const d = await loadRefs(p)
    const n = refTotalOf(d)
    if (n === null) {
      // 清单没拉到就不报「没有地方在用」：重拉一次列表，让卡片上的常驻提醒按服务端口径补回来
      message.warning('已停用，但引用清单没拉到，稍后可在卡片上点「查看引用」重试')
      await reload()
      return
    }
    p.refCount = n
    if (n) showRefs.value = true
    else message.success('已停用，没有地方在引用它的模型')
  } catch (e) {
    message.error(e.message || '操作失败')
  }
}

const onDelete = async p => {
  // 确认交互由调用方承担（卡片/表格的「⋯」菜单走 Modal.confirm，文案与原先行内 popconfirm 一致）
  try {
    await deleteProvider(p.id)
    message.success('已删除')
    await reload()
    refreshSetupGuide(true)  // 删掉模型后引导清单/tag 需要回升（对账）
  } catch (e) {
    // 仍被引用时后端会列出引用类型。一次性 toast 读完就没了，等于把人挡在「删不掉、
    // 又找不到地方改」；这里留住原因并直接给清单入口
    Modal.confirm({
      title: `删不掉：「${p.name}」仍被引用`,
      content: e.message || '该供应商登记的模型还在被使用',
      okText: '查看引用', cancelText: '知道了',
      onOk: () => openRefs(p)
    })
  }
}

/** 「⋯」菜单里的删除：确认语义与原先的 a-popconfirm 完全一致，只是入口从卡片底部收进菜单 */
const confirmDelete = p => {
  Modal.confirm({
    title: '确定删除该供应商？其已登记的模型会一并删除。',
    okText: '删除', okType: 'danger', cancelText: '取消',
    onOk: () => onDelete(p)
  })
}

// ---- 批量操作 ----
/** 批量结果汇报：全成功走 message；有失败逐条弹 Modal 列出原因（不静默吞） */
const reportBatch = (r, verb) => reportBatchResult(r, verb, '个供应商', { message, Modal })

const doBatchEnabled = async on => {
  batchBusy.value = true
  try {
    const r = await batchSetProvidersEnabled([...selected.value], on)
    reportBatch(r, on ? '启用' : '停用')
    await reload()
    if (!on) reportLeftoverRefs(r)
  } catch (e) {
    message.error((on ? '批量启用' : '批量停用') + '失败：' + (e.message || ''))
  } finally {
    batchBusy.value = false
  }
}

/**
 * 批量停用后补一遍引用账：一次点掉十个供应商，最容易漏的就是「这几个还有人在用」。
 * 不逐个弹清单（弹十次只会让人直接关掉页面），只汇总哪几个还剩几处——
 * 每张卡片上已经有常驻的「查看引用」条，点进去逐处改。
 */
const reportLeftoverRefs = r => {
  const done = new Set(((r && r.data && r.data.succeeded) || []))
  const left = list.value.filter((p) => done.has(p.id) && !p.enabled && p.refCount)
  if (!left.length) return
  Modal.warning({
    title: `其中 ${left.length} 个停用后仍有地方在用它`,
    content: left.map((p) => `「${p.name}」还剩 ${p.refCount} 处`).join('；')
      + '。对应卡片上已标出「查看引用」，点进去逐处换成别的模型才会真正恢复。',
    okText: '知道了'
  })
}

const doBatchDelete = () => {
  Modal.confirm({
    title: `删除选中的 ${selected.value.length} 个供应商？`,
    content: '供应商及其已登记的模型会一并删除；仍被引用的条目会失败并逐条给出原因。',
    okText: '删除', okType: 'danger', cancelText: '取消',
    onOk: async () => {
      batchBusy.value = true
      try {
        const r = await batchDeleteProviders([...selected.value])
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

// ---- 页头统计与表格列 ----
const enabledCount = computed(() => list.value.filter((p) => p.enabled).length)
const modelTotal = computed(() => list.value.reduce((n, p) => n + (p.modelCount || 0), 0))
function typeChips(p) {
  const counts = p.typeCounts || {}
  return Object.keys(TYPE_META)
    .filter((k) => counts[k])
    .map((k) => ({ key: k, ...TYPE_META[k], count: counts[k] }))
}
/** 表格视图「模型」列的类型简述：数量之外的第二信息只给类型分布，够速览不抢宽 */
const typeSummary = p => typeChips(p).map((t) => `${t.label}${t.count}`).join(' · ') || '—'
// ---- 表格视图列（数据源与卡片视图同为 filteredList）----
const tableCols = [
  { title: '供应商', key: 'prov', width: 220 },
  { title: '状态', key: 'health', width: 108 },
  { title: '模型', key: 'models', width: 170 },
  { title: '最近核验', key: 'verify', width: 168 },
  { title: '近7天调用', key: 'calls', width: 96 },
  { title: '预估费用', key: 'cost', width: 96 },
  { title: '引用', key: 'refs', width: 88 },
  { title: '操作', key: 'action', width: 150 }
]

// ---- 配置引导深链落地 ----
/** 深链处理：/agents?tab=providers&action=new-provider|add-model&type=chat|embedding&from=setup
 *  type=chat：找还没登记聊天模型的供应商；type=embedding：优先找已有聊天模型、缺向量模型的供应商。
 *  找到 → 直接打开「管理模型」并弹出「添加模型」并预选类型；找不到 → 先建供应商。
 *  处理完 replace 清掉 action：本页在 a-tabs destroy-inactive-tab-pane 下切 Tab 会重挂载，
 *  不清参数会反复自动弹窗；from=setup 保留，用于顶部返回条与保存后回跳。 */
const pickProviderFor = type => {
  const usable = list.value.filter((p) => p && p.enabled !== false)
  const has = (p, k) => Boolean(p.typeCounts && p.typeCounts[k])
  // 全模态（omni）本质也是对话模型，与后端 /provider/available 的 chat 口径一致
  const hasChat = p => has(p, 'chat') || has(p, 'omni')
  const lacks = p => type === 'chat' ? !hasChat(p) : !has(p, type)
  if (type === 'embedding') {
    // 同一个网关通常同时提供聊天与向量：优先已有聊天模型的那家
    return usable.find((p) => hasChat(p) && lacks(p)) || usable.find(lacks) || null
  }
  return usable.find(lacks) || null
}
/** 深链落地：按 type 选供应商并打开新增表单；没有落点时先建供应商 */
const handleSetupAction = async () => {
  const action = route.query.action
  if (action !== 'new-provider' && action !== 'add-model') return
  const type = route.query.type === 'embedding' ? 'embedding' : 'chat'
  const fromSetup = route.query.from === 'setup'
  router.replace({ path: '/agents', query: { tab: 'providers', ...(fromSetup ? { from: 'setup' } : {}) } })
  const target = pickProviderFor(type)
  if (target) {
    await openModels(target)
    openModelAdd(type)
  } else {
    pendingSetupType.value = type
    openCreate()
  }
}

// 两个双向绑定的表单弹窗经 provide 拿状态：props 只读且被代理成只读对象，v-model 改不动。
provide('modelEditCtx', {
  editOpen, editIsNew, editIdLocked, editForm, editLevels, defaultLevelOptions, budgetConflict,
  editCapApplies, editToolApplies, editChatOnly, dialectOptions, resolvedLabel, dialectWarn,
  dialectHasEffort, dialectHasBudget, builtinEffort, builtinBudget, overridden, autoProfile
})
provide('providerFormCtx', {
  showEdit, editing, form, saving, testing, testResult, apiKeyVisible, apiKeyType,
  pickedBrand, iconExpanded, iconKeys, iconRowText, iconUrl, nameError, urlError
})

onMounted(async () => {
  editFormApi.loadDialectCatalog()
  await reload()
  handleSetupAction()
  firstLoad.value = false
  // 陈旧核验 fire-and-forget：等它回来才放行首屏，骨架屏就白做了。
  // 有实际核验结果（从未核验/超新鲜窗口的启用供应商）才补一次 load()，
  // 让状态点从「未核验」翻成绿/红；失败静默，用户仍可在卡片「⋯」里手动核验
  verifyStaleProviders().then(r => {
    if (((r && r.data) || []).length) reload()
  }).catch(() => {})
})
</script>

<style scoped src="./providers/ProvidersPage.css"></style>
