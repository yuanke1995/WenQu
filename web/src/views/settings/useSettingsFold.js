// @ts-check
// 系统设置页「折叠视图」域（从 SettingsPage.vue 抽出）：工程参数开关、分节折叠、
// 参数搜索、超时档位卡落点、深链定位。
//
// 抽出理由：约 300 行，只关心「这一堆参数怎么摆、哪一节收着」；
// 与表单取数、定时任务运维、索引运维无关。

import { ref, computed, watch, nextTick } from 'vue'
import { FIELDS, PANELS, blocksOf, isEngineField, isVisible } from '../../configSchema'
import { locateField } from '../../utils/fieldLocate'
import { groupLabelOf } from './settingsFormat'

/**
 * @param {object} deps
 * @param {any} deps.route
 * @param {any} deps.router
 * @param {any} deps.current 当前面板 key ref
 * @param {any} deps.activeFormPanel 当前实际渲染字段所属 panel
 * @param {any} deps.toolTab 工具族页签 ref
 * @param {any} deps.form 表单 ref
 * @param {any} deps.isMaintConfig 是否「定时任务 → 参数配置」页签
 * @param {any} deps.taskOwnedKeys 已被运行状态表收走的配置键 Set
 * @param {any} deps.scheduleTasks 任务快照 ref
 */
/**
 * 深链（从 useSettingsFold 再拆）：?panel= 选组、?fix= 定位字段。
 * 必须在字段定义到位后调用——navPanels 空表时任何面板都判不出可见。
 * @param {object} deps
 * @param {any} deps.route
 * @param {any} deps.router
 * @param {any} deps.current 当前面板 ref
 * @param {any} deps.toolTab 工具族页签 ref
 * @param {any} deps.navPanels 导航面板 computed
 * @param {any} deps.showEngine 工程参数开关 ref
 * @param {any} deps.closedFolds 收起的节标题 ref
 * @param {(title: string) => void} deps.toggleFold
 */
function createDeepLink({ route, router, current, toolTab, navPanels, showEngine, closedFolds, toggleFold }) {
  const PANEL_CHILD_TAB = { webSearch: 'tool' }

  const applyPanelDeepLink = raw => {
    const key = typeof raw === 'string' ? raw : ''
    if (!key) return
    const host = PANEL_CHILD_TAB[key]
    const panel = host || key
    if (!navPanels.value.some(p => p.key === panel)) return
    if (host === 'tool') toolTab.value = key
    current.value = panel
    // 全工程参数的面板（「调试设置」整组都是 tier3）落点会是一片空白：这一组本来就没有常规参数，直接铺开
    if (!FIELDS.some(f => f.panel === panel && !isEngineField(f))
      && FIELDS.some(f => f.panel === panel && isEngineField(f))) showEngine.value = true
  }

  /** 字段所属节的标题（折叠状态按标题记，与 cfgGroups 同一份口径） */
  const fieldFoldTitle = f => {
    if (!f) return ''
    const p = PANELS.find(x => x.key === f.panel)
    return f.section >= 0 ? (p?.sections[f.section] || '') : '其他'
  }

  /** ?fix=<backendKey>：目标字段多半在收起的参数组里，先摊开再定位 */
  const applyFieldDeepLink = async () => {
    const key = typeof route.query.fix === 'string' ? route.query.fix : ''
    if (!key) return
    const f = FIELDS.find(x => x.backendKey === key)
    if (f && isEngineField(f)) showEngine.value = true
    const title = fieldFoldTitle(f)
    if (title && closedFolds.value.includes(title)) toggleFold(title)
    await nextTick()
    await locateField(key)
    router.replace({ path: route.path, query: { ...route.query, fix: undefined } })
  }

  return { applyPanelDeepLink, applyFieldDeepLink, fieldFoldTitle }
}

/**
 * 分组（从 useSettingsFold 再拆）：把块列表按 schema 节切成组，处理搜索、工程参数占位行、工具条显隐。
 * @param {object} deps
 * @param {any} deps.current 当前面板 ref
 * @param {any} deps.activeFormPanel 当前渲染字段所属 panel
 * @param {any} deps.form 表单 ref
 * @param {any} deps.showEngine 工程参数开关 ref
 * @param {any} deps.isMaintConfig 是否定时任务参数配置页签
 * @param {any} deps.taskOwnedKeys 已被运行状态表收走的键
 * @param {any} deps.scheduleTasks 任务快照 ref
 * @param {any} deps.formBlocks 普通面板的块列表
 * @param {any} deps.engineHiddenCount 被收起的工程参数项数
 */
function createGroups({ current, activeFormPanel, form, showEngine, isMaintConfig, taskOwnedKeys, scheduleTasks, formBlocks, engineHiddenCount }) {
  const cfgBlocks = computed(() => {
    if (current.value === 'maintenance') {
      if (!isMaintConfig.value) return []
      // 快照未到时 owned 为空 ⇒ 会把 41 项任务专属参数全放回本页签，与运行状态页签重复
      if (!scheduleTasks.value.length) return []
      const owned = taskOwnedKeys.value
      return blocksOf('maintenance', form.value, showEngine.value)
        .filter(b => b.type !== 'field' || !owned.has(b.field.backendKey))
    }
    return formBlocks.value
  })

  const cfgGroupsAll = computed(() => {
    const out = /** @type {any[]} */ ([])
    let cur = /** @type {any} */ (null)
    for (const blk of cfgBlocks.value) {
      if (blk.type === 'sub') {
        cur = { title: blk.title, blocks: [], fields: [] }
        out.push(cur)
      } else {
        // 无节标题的字段（section=-1）归到「其他」组（兜底：后端 schema 是运行时下发的）
        if (!cur) { cur = { title: '其他', blocks: [], fields: [] }; out.push(cur) }
        cur.blocks.push(blk)
        if (blk.type === 'field') cur.fields.push(blk.field)
      }
    }
    // 有块就留：只剩「超时档位」卡的那一节字段数虽是 0，但那张卡是四个超时键唯一的入口
    const groups = out.filter(g => g.blocks.length)
    if (!showEngine.value) {
      const p = PANELS.find(x => x.key === activeFormPanel.value)
      if (p) {
        const owned = isMaintConfig.value ? taskOwnedKeys.value : null
        const present = new Set(groups.map(g => g.title))
        for (let i = 0; i < p.sections.length; i++) {
          const title = p.sections[i]
          if (present.has(title)) continue
          const fs = FIELDS.filter(f => f.panel === p.key && f.section === i && !f.groupedUnder
            && (!owned || !owned.has(f.backendKey)) && isVisible(f, form.value))
          const engine = fs.filter(f => isEngineField(f))
          if (fs.length && engine.length === fs.length) {
            groups.push({ title, blocks: [], fields: [], engineOnly: engine.length })
          }
        }
        const order = t => p.sections.indexOf(t)
        groups.sort((a, b) => order(a.title) - order(b.title))
      }
    }
    return groups
  })

  /** 点「展开本节 N 项工程参数」：摊开全局开关，并把这一节滚动到视野里 */
  const openEngineSection = async title => {
    showEngine.value = true
    await nextTick()
    const i = closedFolds.value.indexOf(title)
    if (i >= 0) closedFolds.value.splice(i, 1)
    await nextTick()
    const el = [...document.querySelectorAll('.cfg-fold')]
      .find(f => (/** @type {any} */ (f.querySelector('.cfg-fold-head'))?.innerText || '').includes(title))
    if (el && el.scrollIntoView) el.scrollIntoView({ block: 'center' })
  }

  const cfgKeyword = ref('')
  /** 记「收起的组」而不是「展开的组」：schema 新增的节天然是展开的 */
  const closedFolds = ref([])
  const isFoldOpen = title => !closedFolds.value.includes(title)
  const toggleFold = title => {
    const i = closedFolds.value.indexOf(title)
    if (i >= 0) closedFolds.value.splice(i, 1)
    else closedFolds.value.push(title)
  }

  /** 搜索同时命中参数名、配置键与分组标题——按分组标题命中时保留整组 */
  const cfgGroups = computed(() => {
    const gs = cfgGroupsAll.value
    const kw = cfgKeyword.value.trim().toLowerCase()
    if (!kw) return gs
    return gs.filter(g =>
      g.title.toLowerCase().includes(kw) ||
      g.fields.some(f => (f.label || '').toLowerCase().includes(kw) ||
                         (f.backendKey || '').toLowerCase().includes(kw)))
  })

  const cfgTotalCount = computed(() => cfgGroups.value.reduce((n, g) => n + g.fields.length, 0))
  /**
   * 工具条：多组面板一直要有；单组面板只要「工程参数还没摊开」也要有——
   * 搜索的用途之一就是找到被收起的那一项，把搜索框一起收掉等于把入口堵死。
   */
  const showCfgBar = computed(() => cfgGroupsAll.value.length > 1 || (engineHiddenCount.value > 0 && !showEngine.value))
  const allCfgOpen = computed(() => cfgGroups.value.length > 0 &&
    cfgGroups.value.every(g => !closedFolds.value.includes(g.title)))
  const toggleAllFold = () => {
    closedFolds.value = allCfgOpen.value ? cfgGroups.value.map(g => g.title) : []
  }

  // 搜索时把命中的组一并展开；命中工程参数时同时铺开它们（「搜到了却看不见」最难自查）
  watch(cfgKeyword, v => {
    const kw = v.trim().toLowerCase()
    if (!kw) return
    closedFolds.value = []
    if (!showEngine.value && FIELDS.some(f => f.panel === activeFormPanel.value && isEngineField(f)
      && isVisible(f, form.value)
      && ((f.label || '').toLowerCase().includes(kw)
        || (f.backendKey || '').toLowerCase().includes(kw)))) showEngine.value = true
  })
  // 换面板/换页签后分组会变，收起状态与搜索词整体重置
  watch(activeFormPanel, () => { closedFolds.value = []; cfgKeyword.value = '' })

  return {
    cfgBlocks, cfgGroupsAll, cfgGroups, cfgTotalCount, showCfgBar, allCfgOpen,
    cfgKeyword, closedFolds, isFoldOpen, toggleFold, toggleAllFold, openEngineSection
  }
}

export function useSettingsFold({
  route, router, current, activeFormPanel, toolTab, form, isMaintConfig, taskOwnedKeys, scheduleTasks
}) {
  /* ==================== 分层统计与导航 ==================== */
  const tierStats = computed(() => {
    const live = FIELDS
    const total = live.length
    let must = 0, tuned = 0
    for (const f of live) {
      const t = Number(f.tier ?? 2)
      if (t === 1) must++
      else if (t === 2 && !f.hidden) tuned++
    }
    const visible = must + tuned
    const engine = total - visible
    return {
      total, must, tuned, visible, engine,
      pct: total ? Math.round(engine * 100 / total) : 0,
      mustPct: total ? must * 100 / total : 0,
      tunedPct: total ? tuned * 100 / total : 0,
      enginePct: total ? engine * 100 / total : 0
    }
  })

  const panelTierMap = computed(() => {
    const m = {}
    for (const f of FIELDS) {
      const o = m[f.panel] || (m[f.panel] = { visible: 0, total: 0 })
      o.total++
      if (!isEngineField(f)) o.visible++
    }
    return m
  })
  const panelTier = key => panelTierMap.value[key] || { visible: 0, total: 0 }

  // 「检索设置」在导航里时，把 RAG 链路的其余两组收进它的页签；技能组已整组退役
  const navPanels = computed(() => PANELS.filter(p => p.key !== 'webSearch'))
  const groupLabel = key => groupLabelOf(key, PANELS)

  /* ==================== 工程参数开关（视图偏好，只存 localStorage） ==================== */
  const ENGINE_KEY = 'wenqu-settings-engine'
  const readEnginePref = () => {
    try { return localStorage.getItem(ENGINE_KEY) !== '0' } catch { return true }
  }
  const showEngine = ref(readEnginePref())
  watch(showEngine, v => { try { localStorage.setItem(ENGINE_KEY, v ? '1' : '0') } catch { /* 隐私模式：偏好不落地就算了 */ } })

  /** 当前面板被工程参数收起的项数（镜像 cfgBlocks 的过滤口径） */
  const engineHiddenCount = computed(() => {
    let fs = FIELDS.filter(f => f.panel === activeFormPanel.value && isEngineField(f)
      && isVisible(f, form.value))
    if (isMaintConfig.value) {
      const owned = taskOwnedKeys.value
      fs = fs.filter(f => !owned.has(f.backendKey))
    }
    return fs.length
  })
  // 「定时任务」的非参数页签各有自己的渲染分支，那里铺开开关只会多一个按了没反应的控件
  const showEngineSwitch = computed(() => engineHiddenCount.value > 0
    && (current.value !== 'maintenance' || isMaintConfig.value))

  /* ==================== 超时档位卡落点 ==================== */
  const timeoutSectionTitle = () => {
    const f = FIELDS.find(x => x.backendKey === 'chat.sseTimeoutMs')
    const p = PANELS.find(x => x.key === 'chat')
    return f && p && f.section >= 0 ? p.sections[f.section] : null
  }
  /** 档位卡：先挂到那一节的标题块下；整节被收起时按节次把「节头 + 档位卡」插回原位 */
  const formBlocks = computed(() => {
    const panel = activeFormPanel.value
    const list = blocksOf(panel, form.value, showEngine.value)
    const anchor = timeoutSectionTitle()
    if (!anchor) return list
    const p = PANELS.find(x => x.key === panel)
    const anchorIdx = p ? p.sections.indexOf(anchor) : -1
    const out = []
    let inserted = false
    for (const blk of list) {
      if (!inserted && anchorIdx >= 0 && blk.type === 'sub'
          && p.sections.indexOf(blk.title) > anchorIdx) {
        out.push({ type: 'sub', title: anchor }, { type: 'timeoutPreset' })
        inserted = true
      }
      out.push(blk)
      if (blk.type === 'sub' && blk.title === anchor) {
        out.push({ type: 'timeoutPreset' })
        inserted = true
      }
    }
    if (!inserted && anchorIdx >= 0) out.push({ type: 'sub', title: anchor }, { type: 'timeoutPreset' })
    return out
  })

  const groups = createGroups({
    current, activeFormPanel, form, showEngine, isMaintConfig, taskOwnedKeys, scheduleTasks, formBlocks, engineHiddenCount
  })
  const {
    cfgBlocks, cfgGroupsAll, cfgGroups, cfgTotalCount, showCfgBar, allCfgOpen,
    cfgKeyword, closedFolds, isFoldOpen, toggleFold, toggleAllFold, openEngineSection
  } = groups

  const deep = createDeepLink({ route, router, current, toolTab, navPanels, showEngine, closedFolds, toggleFold })
  const { applyPanelDeepLink, applyFieldDeepLink, fieldFoldTitle } = deep

  return {
    tierStats, panelTier, navPanels, groupLabel,
    showEngine, engineHiddenCount, showEngineSwitch,
    formBlocks, cfgBlocks, cfgGroupsAll, cfgGroups, cfgTotalCount, showCfgBar, allCfgOpen,
    cfgKeyword, closedFolds, isFoldOpen, toggleFold, toggleAllFold, openEngineSection,
    applyPanelDeepLink, applyFieldDeepLink, fieldFoldTitle
  }
}
