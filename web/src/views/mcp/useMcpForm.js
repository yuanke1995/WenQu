// @ts-check
// MCP 面板「编辑表单」域（从 McpPanel.vue 抽出）：添加/编辑弹窗、认证请求头的逐键合并、
// URL 自动识别传输类型、名称查重、先测后存。
//
// 抽出理由：约 220 行，只关心「一个服务怎么填、怎么存」；与列表状态、批量操作、统计无关。
//
// 认证口径：编辑态没动认证区 = 用已保存凭据（只传 serverId）；动了 = 服务端逐键合并后测；
// 清除 = 显式不带。值加密入库、不回显，留空即沿用。

import { ref, computed } from 'vue'
import { message } from 'ant-design-vue'
import { probeMcp, addMcpServer, updateMcpServer } from '../../api'
import { inferType } from './mcpFormat'

/**
 * @param {object} deps
 * @param {any} deps.servers 服务清单 ref（查重与保存后刷新要用）
 * @param {(retry?: boolean) => Promise<void>} deps.loadStatus 状态重载
 */
/** 认证请求头（从 useMcpForm 再拆）：编辑态 chips + 空白行 + 逐键合并口径 */
function useMcpHeaders() {
  const savedHeaderKeys = ref([])
  const headerRows = ref(/** @type {any[]} */ ([]))
  const removedKeys = ref([])
  const clearHeaders = ref(false)
  const authOpen = ref(false)

  const resetHeaderState = () => {
    savedHeaderKeys.value = []
    headerRows.value = []
    removedKeys.value = []
    clearHeaders.value = false
    authOpen.value = false
  }
  const addHeaderRow = (key = '', value = '') => headerRows.value.push({ key, value })
  const toggleRemovedKey = k => {
    removedKeys.value = removedKeys.value.includes(k)
      ? removedKeys.value.filter(x => x !== k)
      : [...removedKeys.value, k]
  }
  /** 编辑行 → 请求头对象；没有任何键时返回 null（新增态=不带凭据） */
  const headersObject = () => {
    const out = {}
    let any = false
    for (const r of headerRows.value) {
      const k = String(r.key || '').trim()
      if (!k) continue
      out[k] = String(r.value == null ? '' : r.value)
      any = true
    }
    return any ? out : null
  }
  /** 编辑态是否动了认证区：有键被标记移除，或任一行填了键名（值可留空=沿用） */
  const headersTouched = computed(() =>
    removedKeys.value.length > 0 || headerRows.value.some(r => String(r.key || '').trim()))
  /** 编辑行 → 逐键合并的 updates（值原样带上，空值由服务端按「沿用已存值」处理） */
  const headerUpdates = () => {
    const out = {}
    for (const r of headerRows.value) {
      const k = String(r.key || '').trim()
      if (k) out[k] = String(r.value == null ? '' : r.value)
    }
    return out
  }

  return {
    savedHeaderKeys, headerRows, removedKeys, clearHeaders, authOpen,
    resetHeaderState, addHeaderRow, toggleRemovedKey, headersObject, headersTouched, headerUpdates
  }
}

export function useMcpForm({ servers, loadStatus }) {
  const saving = ref(false)
  const formOpen = ref(false)
  const form = ref(/** @type {any} */ ({ id: '', name: '', url: '', type: 'streamable', hasHeaders: false, scope: 'personal', originalName: '' }))
  const probe = ref(/** @type {any} */ ({ loading: false, done: false, available: false, error: '', tools: [] }))
  const resetProbe = () => {
    probe.value = { loading: false, done: false, available: false, error: '', tools: [] }
  }

  const formSub = computed(() => {
    const scope = form.value.scope === 'platform' ? '平台服务，凭据仅管理员可见' : '个人服务，凭据仅你自己可见'
    return form.value.id ? `${form.value.originalName} · ${scope}` : scope
  })

  const hdr = useMcpHeaders()
  const {
    savedHeaderKeys, headerRows, removedKeys, clearHeaders, authOpen,
    addHeaderRow, toggleRemovedKey, headersObject, headersTouched, headerUpdates, resetHeaderState
  } = hdr

  /* ==================== 名称查重与类型推断 ==================== */
  const typeTouched = ref(false)
  const autoTypeHint = ref(false)
  const nameError = computed(() => {
    const n = form.value.name.trim().toLowerCase()
    if (!n) return ''
    const hit = servers.value.some(s => String(s.name || '').trim().toLowerCase() === n && s.id !== form.value.id)
    return hit ? '已存在同名服务' : ''
  })
  const onUrlBlur = () => {
    if (typeTouched.value) return
    const t = inferType(form.value.url)
    if (t !== form.value.type) {
      form.value.type = t
      autoTypeHint.value = true
    }
  }
  const onTypeChange = () => { typeTouched.value = true; autoTypeHint.value = false }
  const pickType = t => { form.value.type = t; onTypeChange() }

  /* ==================== 打开弹窗 ==================== */
  const openAdd = () => {
    form.value = { id: '', name: '', url: '', type: 'streamable', hasHeaders: false, scope: 'personal', originalName: '' }
    typeTouched.value = false
    autoTypeHint.value = false
    resetHeaderState()
    addHeaderRow()
    resetProbe()
    formOpen.value = true
  }
  const openEdit = s => {
    form.value = {
      id: s.id, name: s.name, url: s.url || '', type: s.type || 'streamable',
      hasHeaders: !!s.hasHeaders, scope: s.scope || 'personal', originalName: s.name
    }
    typeTouched.value = false
    autoTypeHint.value = false
    resetHeaderState()
    savedHeaderKeys.value = Array.isArray(s.headerKeys) ? [...s.headerKeys] : []
    addHeaderRow()
    authOpen.value = !!s.hasHeaders
    resetProbe()
    formOpen.value = true
  }

  /* ==================== 先测后存 ==================== */
  const testForm = async () => {
    if (!form.value.url.trim()) { message.warning('请先填写服务地址'); return }
    // 编辑态没动认证区 = 用已保存凭据（只传 serverId）；动了 = 服务端逐键合并后测；清除 = 显式不带
    let headers, merge
    if (!form.value.id) headers = headersObject() || undefined
    else if (clearHeaders.value) headers = {}
    else if (headersTouched.value) {
      headers = headerUpdates()
      merge = { removedHeaderKeys: [...removedKeys.value] }
    } else headers = undefined
    probe.value = { loading: true, done: false, available: false, error: '', tools: [] }
    try {
      const r = await probeMcp(form.value.url.trim(), form.value.type, headers, form.value.id || undefined, merge)
      const d = r.success ? r.data : null
      probe.value = {
        loading: false, done: true, available: !!(d && d.available),
        error: (d && d.error) || (r.success ? '未知错误' : r.msg) || '测试失败', tools: (d && d.tools) || []
      }
    } catch (e) {
      probe.value = { loading: false, done: true, available: false, error: e.message || '测试失败', tools: [] }
    }
  }

  const submitForm = async () => {
    const name = form.value.name.trim()
    const url = form.value.url.trim()
    if (!name) { message.warning('请填写名称'); return }
    if (nameError.value) { message.warning(nameError.value); return }
    if (!url) { message.warning('请填写服务地址'); return }
    const payload = submitPayloadOf()
    saving.value = true
    try {
      const r = form.value.id
        ? await updateMcpServer(form.value.id, payload)
        : await addMcpServer({ ...payload, enabled: true })
      if (r.success) {
        message.success(form.value.id ? '已保存，后台连接中' : '已添加，后台连接中')
        formOpen.value = false
        await loadStatus()
      } else message.error(r.msg || '保存失败')
    } catch (e) { message.error(e.message || '保存失败') }
    finally { saving.value = false }
  }

  /** 提交载荷：编辑态按「清除 / 逐键合并 / 不动」三态，新增态带整份 headers */
  const submitPayloadOf = () => {
    const payload = { name: form.value.name.trim(), url: form.value.url.trim(), type: form.value.type }
    if (form.value.id) {
      if (clearHeaders.value) payload.clearHeaders = true
      else if (headersTouched.value) {
        payload.mergeHeaders = true
        payload.headers = headerUpdates()
        payload.removedHeaderKeys = [...removedKeys.value]
      }
    } else {
      const headers = headersObject()
      if (headers) payload.headers = headers
    }
    return payload
  }

  return {
    saving, formOpen, form, probe, formSub,
    savedHeaderKeys, headerRows, removedKeys, clearHeaders, authOpen,
    addHeaderRow, toggleRemovedKey,
    typeTouched, autoTypeHint, nameError, onUrlBlur, onTypeChange, pickType,
    openAdd, openEdit, testForm, submitForm
  }
}
