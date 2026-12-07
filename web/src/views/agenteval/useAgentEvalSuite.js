// @ts-check
// 智能体评测「套件与用例」域（从 AgentEvalPage.vue 抽出）：评测集创建与设置、采样、
// 用例增删改/启停/采纳、前文回放裁剪。
//
// 抽出理由：约 200 行，只关心「这套用例里有什么题、怎么维护」；
// 与总览统计、运行轮询、趋势图无关。

import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import { agentEvalSuite, agentEvalSaveSuite, agentEvalMutateCases, agentEvalGenerateCases } from '../../api'
import { idsOf, idsToText, textToIds, expectedCount, caseModeText } from './agentEvalFormat'

/**
 * @param {object} deps
 * @param {any} deps.currentAgentId 当前详情智能体 id ref
 * @param {any} deps.suiteInfo 套件数据 ref
 * @param {any} deps.suiteForm 套件设置表单 ref
 * @param {() => Promise<void>} deps.loadSummary 变更后回刷总览
 */
export function useAgentEvalSuite({ currentAgentId, suiteInfo, suiteForm, loadSummary }) {
  const sampleCount = ref(10)
  const sampleOnlyBad = ref(false)
  const sampling = ref(false)
  const caseEditorOpen = ref(false)
  const caseSaving = ref(false)
  const caseForm = ref(/** @type {any} */ ({}))

  const refreshSuite = async () => {
    const x = await agentEvalSuite(currentAgentId.value)
    if (x.success) suiteInfo.value = x.data
  }

  async function doCreateSuite() {
    try {
      const r = await agentEvalSaveSuite(currentAgentId.value, {
        thresholdRate: suiteForm.value.thresholdRate, passScore: suiteForm.value.passScore
      })
      if (r.success) { message.success('评测集已创建'); await refreshSuite() }
      else message.error(r.msg || '创建失败')
    } catch (e) { message.error(e.message || '创建失败') }
  }

  async function saveSuiteSettings() {
    try {
      const r = await agentEvalSaveSuite(currentAgentId.value, {
        thresholdRate: suiteForm.value.thresholdRate, passScore: suiteForm.value.passScore
      })
      if (r.success) message.success('套件设置已保存')
      else message.error(r.msg || '保存失败')
    } catch (e) { message.error(e.message || '保存失败') }
  }

  async function doSample() {
    sampling.value = true
    try {
      const r = await agentEvalGenerateCases(currentAgentId.value, { count: sampleCount.value, onlyBad: sampleOnlyBad.value })
      if (r.success) {
        message.success(`已采样 ${r.data?.added ?? 0} 条（待复核）——展开核对原轮回答与期望引用后采纳`)
        await refreshSuite()
        loadSummary()
      } else message.error(r.msg || '采样失败')
    } catch (e) { message.error(e.message || '采样失败') }
    finally { sampling.value = false }
  }

  function openCaseEditor(c) {
    if (!suiteInfo.value?.suite) { message.warning('先创建评测集'); return }
    caseForm.value = c ? {
      id: c.id, question: c.question, note: c.note || '',
      kbIds: idsToText(c.expectedKnowledgeIds), docIds: idsToText(c.expectedDocIds),
      judgeMode: c.judgeMode || '',
      enabled: c.enabled === 1
    } : { id: '', question: '', note: '', kbIds: '', docIds: '', judgeMode: '', enabled: true }
    caseEditorOpen.value = true
  }

  async function saveCase() {
    const f = caseForm.value
    if (!String(f.question || '').trim()) { message.warning('问题不能为空'); return }
    caseSaving.value = true
    const body = f.id
      ? { update: [{ id: f.id, question: f.question.trim(), note: f.note, tags: [], enabled: f.enabled ? 1 : 0,
        judgeMode: f.judgeMode || null,
        expectedKnowledgeIds: textToIds(f.kbIds), expectedDocIds: textToIds(f.docIds) }] }
      : { add: [{ question: f.question.trim(), note: f.note || '', tags: [], source: 'manual', enabled: f.enabled ? 1 : 0,
        judgeMode: f.judgeMode || null,
        expectedKnowledgeIds: textToIds(f.kbIds), expectedDocIds: textToIds(f.docIds) }] }
    try {
      const r = await agentEvalMutateCases(currentAgentId.value, body)
      if (r.success) {
        message.success(f.id ? '用例已更新' : '用例已添加')
        caseEditorOpen.value = false
        await refreshSuite()
        loadSummary()
      } else message.error(r.msg || '保存失败')
    } catch (e) { message.error(e.message || '保存失败') }
    finally { caseSaving.value = false }
  }

  async function toggleCase(c) {
    try {
      const r = await agentEvalMutateCases(currentAgentId.value, { update: [{ id: c.id, enabled: c.enabled === 1 ? 0 : 1 }] })
      if (r.success) { c.enabled = c.enabled === 1 ? 0 : 1; loadSummary() }
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
  }

  /** 采纳待复核用例：approved + 启用，从此参与回归与门禁 */
  async function adoptCase(c) {
    try {
      const r = await agentEvalMutateCases(currentAgentId.value, { update: [{ id: c.id, reviewStatus: 'approved', enabled: 1 }] })
      if (r.success) {
        message.success('已采纳，参与回归')
        await refreshSuite()
        loadSummary()
      } else message.error(r.msg || '采纳失败')
    } catch (e) { message.error(e.message || '采纳失败') }
  }

  async function removeCase(c) {
    try {
      const r = await agentEvalMutateCases(currentAgentId.value, { delete: [c.id] })
      if (r.success) {
        message.success('用例已删除')
        await refreshSuite()
        loadSummary()
      } else message.error(r.msg || '删除失败')
    } catch (e) { message.error(e.message || '删除失败') }
  }

  const pendingCount = computed(() => (suiteInfo.value?.cases || []).filter(c => c.reviewStatus === 'pending').length)
  function originAnswer(c) {
    try { return JSON.parse(c.origin || '{}').answer || '' } catch (e) { return '' }
  }
  function expectedIds(c) {
    return idsOf(c.expectedKnowledgeIds).concat(idsOf(c.expectedDocIds))
  }

  // ==================== 前文回放：复核视图展示与裁剪 ====================
  const prefixEdits = ref(/** @type {any} */ ({}))
  function originPrefix(c) {
    try { return JSON.parse(c.origin || '{}').prefix || [] } catch (e) { return [] }
  }
  function prefixOf(c) { return prefixEdits.value[c.id] || originPrefix(c) }
  function prefixEdited(c) { return !!prefixEdits.value[c.id] }
  function trimPrefix(c, i) {
    const arr = [...prefixOf(c)]
    arr.splice(i, 1)
    prefixEdits.value = { ...prefixEdits.value, [c.id]: arr }
  }
  function resetPrefixTrim(c) {
    const m = { ...prefixEdits.value }
    delete m[c.id]
    prefixEdits.value = m
  }
  async function savePrefixTrim(c) {
    try {
      const r = await agentEvalMutateCases(currentAgentId.value, { update: [{ id: c.id, originPrefix: prefixEdits.value[c.id] }] })
      if (r.success) {
        message.success('前文裁剪已保存')
        resetPrefixTrim(c)
        await refreshSuite()
      } else message.error(r.msg || '保存失败')
    } catch (e) { message.error(e.message || '保存失败') }
  }
  const prefixCaseCount = computed(() => (suiteInfo.value?.cases || []).filter(c => originPrefix(c).length > 0).length)

  return {
    sampleCount, sampleOnlyBad, sampling, caseEditorOpen, caseSaving, caseForm,
    doCreateSuite, saveSuiteSettings, doSample, openCaseEditor, saveCase,
    toggleCase, adoptCase, removeCase, refreshSuite,
    pendingCount, originAnswer, expectedIds,
    prefixEdits, originPrefix, prefixOf, prefixEdited, trimPrefix, resetPrefixTrim, savePrefixTrim, prefixCaseCount,
    // 模板直接调用的纯函数
    idsOf, expectedCount, caseModeText
  }
}
