// @ts-check
// MCP 面板「服务列表」域（从 McpPanel.vue 抽出）：状态拉取与轮询、单服务启停/重连/删除、
// 批量操作、失败卡复测、工具中文名。
//
// 抽出理由：约 300 行，只关心「服务连没连上、怎么让它连上」；与编辑表单、JSON 导入、统计无关。

import { ref, computed, onBeforeUnmount } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { writeClipboard } from '../../utils/clipboard'
import { useBatchSelect, reportBatchResult } from '../../utils/useBatchSelect'
import {
  getMcpStatus, reloadMcp, probeMcp, setMcpServerEnabled, deleteMcpServer,
  reconnectMcpServer, batchDeleteMcpServers, batchSetMcpServersEnabled, setMcpToolLabel
} from '../../api'
import { openTaskStream } from '../../api/taskEvents.js'
import { isFailed, expandable } from './mcpFormat'

/**
 * @param {object} deps
 * @param {any} deps.isPlatform 平台内置服务判定
 * @param {() => void} deps.onLoaded 每次状态拉取成功后的回调（统计等旁路刷新）
 */
/**
 * 批量操作（从 useMcpServers 再拆）：勾选、启停、重连、删除。
 * @param {object} deps
 * @param {any} deps.filtered 过滤后的列表
 * @param {any} deps.servers 服务清单 ref
 * @param {any} deps.isPlatform 平台内置服务判定
 * @param {(retry?: boolean) => Promise<void>} deps.loadStatus 状态重载
 */
function useMcpBatch({ filtered, servers, isPlatform, loadStatus }) {
  const batchBusy = ref(false)
  const selectableIds = computed(() => filtered.value.filter(s => !isPlatform(s)).map(s => s.id))
  const batch = useBatchSelect(selectableIds)
  const { batchMode, selected, allChecked, someChecked, toggleSelect, toggleBatchMode, toggleAll } = batch

  /** 批量结果汇报：全成功走 message；有失败逐条弹 Modal 列出原因（不静默吞） */
  const reportBatch = (r, verb) => reportBatchResult(r, verb, '个服务', { message, Modal })

  const doBatchEnabled = async on => {
    batchBusy.value = true
    try {
      const r = await batchSetMcpServersEnabled([...selected.value], on)
      reportBatch(r, on ? '启用' : '停用')
      await loadStatus()
    } catch (e) {
      message.error((on ? '批量启用' : '批量停用') + '失败：' + (e.message || ''))
    } finally {
      batchBusy.value = false
    }
  }

  /** 批量重连：逐个调单服务重连，结果按 reportBatch 口径汇报 */
  const doBatchReconnect = async () => {
    if (!selected.value.length) return
    batchBusy.value = true
    const succeeded = []
    const failed = []
    try {
      for (const id of selected.value) {
        const s = servers.value.find(x => x.id === id)
        try {
          const r = await reconnectMcpServer(id)
          if (r && r.success) succeeded.push(s ? s.name : id)
          else failed.push({ name: s ? s.name : id, error: (r && r.msg) || '重连失败' })
        } catch (e) {
          failed.push({ name: s ? s.name : id, error: e.message || '重连失败' })
        }
      }
      reportBatch({ data: { succeeded, failed } }, '重连')
      await loadStatus()
    } finally {
      batchBusy.value = false
    }
  }

  const doBatchDelete = () => {
    Modal.confirm({
      title: `删除选中的 ${selected.value.length} 个服务？`,
      content: '删除后其工具将不再可用（连接池统一重建）。',
      okText: '删除', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        batchBusy.value = true
        try {
          const r = await batchDeleteMcpServers([...selected.value])
          reportBatch(r, '删除')
          await loadStatus()
        } catch (e) {
          message.error('批量删除失败：' + (e.message || ''))
        } finally {
          batchBusy.value = false
        }
      }
    })
  }

  return {
    selectableIds, batchMode, selected, allChecked, someChecked, toggleSelect, toggleBatchMode, toggleAll,
    batchBusy, doBatchEnabled, doBatchReconnect, doBatchDelete
  }
}

/** 工具中文名（从 useMcpServers 再拆）：手工逐条起名，没起名就展示工具原名 */
function useMcpToolLabels() {
  const toolEditing = ref('')   // `${serverId}|${toolName}`
  const toolDraft = ref('')
  const toolSaving = ref(false)
  const startToolEdit = (s, t) => {
    toolEditing.value = s.id + '|' + t.name
    toolDraft.value = t.label && t.label !== t.name ? t.label : ''
  }
  const cancelToolEdit = () => { toolEditing.value = ''; toolDraft.value = '' }
  const saveToolLabel = async (s, t) => {
    if (toolSaving.value) return
    toolSaving.value = true
    try {
      const r = await setMcpToolLabel(s.id, t.name, toolDraft.value.trim())
      if (!r.success) { message.error(r.msg || '保存失败'); return }
      t.label = r.data?.label || t.name
      cancelToolEdit()
      message.success(t.label === t.name ? '已恢复原名' : '已保存名字')
    } catch (e) {
      message.error(e.message || '保存失败')
    } finally {
      toolSaving.value = false
    }
  }
  return { toolEditing, toolDraft, toolSaving, startToolEdit, cancelToolEdit, saveToolLabel }
}

export function useMcpServers({ isPlatform }) {
  const servers = ref([])
  const toolsEnabled = ref(true)   // 平台「工具调用」总开关，关了连上也没用
  const loading = ref(false)
  const reloading = ref(false)
  const checkedAt = ref('')
  const keyword = ref('')
  const expanded = ref('')
  const rawOpenId = ref('')      // 失败卡里「错误原文与排查建议」的展开项
  const testingId = ref('')      // 失败卡「测试连接」进行中
  const togglingId = ref('')
  const reconnectingId = ref('')

  const connectedCount = computed(() => servers.value.filter(s => s.connected).length)
  const filtered = computed(() => {
    const kw = keyword.value.trim().toLowerCase()
    if (!kw) return servers.value
    return servers.value.filter(s =>
      String(s.name || '').toLowerCase().includes(kw) || String(s.url || '').toLowerCase().includes(kw))
  })

  const batchState = useMcpBatch({ filtered, servers, isPlatform, loadStatus: (...a) => loadStatus(...a) })
  const {
    selectableIds, batchMode, selected, allChecked, someChecked, toggleSelect, toggleBatchMode, toggleAll,
    batchBusy, doBatchEnabled, doBatchReconnect, doBatchDelete
  } = batchState

  /* ==================== 连接状态流 ==================== */
  /* 连接在后台进行（进页面/增删改后都有 connecting 过渡态）：订阅本人状态流，建连完成/失败推送
     到达再拉一次状态，不再按固定间隔轮询。 */
  /** @type {{ close: () => void } | null} */
  let mcpStream = null
  const hasConnecting = () => servers.value.some(s => s.enabled && s.state === 'connecting')
  const stopPoll = () => { if (mcpStream) { mcpStream.close(); mcpStream = null } }

  const apply = d => {
    toolsEnabled.value = d?.toolsEnabled !== false
    servers.value = d?.servers || []
    // 批量勾选与现存列表对账：已被删掉的 id 从选中集合里清掉（避免批量操作撞「不存在」）
    const alive = new Set(servers.value.map(x => x.id))
    selected.value = selected.value.filter(id => alive.has(id))
    checkedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
    syncStream()
  }

  function syncStream () {
    if (!hasConnecting()) { stopPoll(); return }
    if (mcpStream) return
    mcpStream = openTaskStream('/mcp/stream', {
      onEvent: ev => {
        if (ev.type === 'ready' || ev.type === 'mcp_status') {
          // 静默刷新：推送触发的对账不闪整页 loading
          loadStatus(false, true)
        }
      }
    })
  }

  /**
   * 拉状态并整体替换列表。retry=true（点「刷新」）时后端先对未连上的服务补一次重连，
   * 远端恢复的服务当场翻回绿点；进页面/增删改后的刷新走默认 false（连接本身在后台进行）。
   */
  const loadStatus = async (retry = false, quiet = false) => {
    if (!quiet) loading.value = true
    try {
      // 本页要的是「此刻真实状态」：恒带 verifyOnline=true 在线校验（别的消费方别学——智能体页只要服务清单）
      const r = await getMcpStatus(retry, true)
      if (r.success) apply(r.data)
    } catch (e) { if (!quiet) message.error(e.message || '状态加载失败') }
    finally { if (!quiet) loading.value = false }
  }

  const doReload = async () => {
    reloading.value = true
    try {
      const r = await reloadMcp()
      if (r.success) {
        apply(r.data)
        const list = r.data?.servers || []
        const pending = list.filter(s => s.enabled && s.state === 'connecting').length
        const bad = list.filter(s => s.enabled && s.state !== 'connecting' && !s.connected).length
        if (pending) message.info('重连已发起，连接完成后状态自动刷新')
        else if (bad) message.warning(`已重连，${bad} 个服务仍未连上（见状态详情）`)
        else message.success('已重连')
      } else message.error(r.msg || '重连失败')
    } catch (e) { message.error(e.message || '重连失败') }
    finally { reloading.value = false }
  }

  /** 展开/收起：已连接看工具，失败看错误详情；失败卡展开时默认把原文折叠项也打开 */
  const toggleTools = s => {
    if (!expandable(s)) return
    const willOpen = expanded.value !== s.id
    expanded.value = willOpen ? s.id : ''
    rawOpenId.value = willOpen && isFailed(s) ? s.id : ''
  }
  const toggleRaw = id => { rawOpenId.value = rawOpenId.value === id ? '' : id }

  const copyText = async text => {
    if (!text) return
    if (await writeClipboard(text)) message.success('已复制')
    else message.error('复制失败，请手动选择文本')
  }

  /** 失败卡「测试连接」：用该服务已保存的配置与凭据再探一次，结果只走 toast（不改卡片状态） */
  const testFailed = async s => {
    if (testingId.value) return
    testingId.value = s.id
    try {
      const r = await probeMcp(s.url, s.type, undefined, s.id)
      if (!r.success) { message.error(r.msg || '测试失败'); return }
      const d = r.data || {}
      if (d.available) message.success(`连接正常，提供 ${(d.tools || []).length} 个工具`)
      else message.error('连接失败：' + (d.error || '未知错误'))
    } catch (e) {
      message.error(e.message || '测试失败')
    } finally { testingId.value = '' }
  }

  /* ==================== 单服务操作 ==================== */
  const toggleEnabled = async (s, on) => {
    togglingId.value = s.id
    try {
      const r = await setMcpServerEnabled(s.id, on)
      if (r.success) { if (on) message.success('已启用，后台连接中'); await loadStatus() }
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
    finally { togglingId.value = '' }
  }
  const removeServer = async s => {
    try {
      const r = await deleteMcpServer(s.id)
      if (r.success) { message.success('已删除'); await loadStatus() }
      else message.error(r.msg || '删除失败')
    } catch (e) { message.error(e.message || '删除失败') }
  }

  /** 单个服务重连：只重连这一个，其余连接不受影响；发起后即返回，状态由后台建连 + 轮询收敛 */
  const reconnectServer = async s => {
    if (reconnectingId.value || !s.enabled) return
    reconnectingId.value = s.id
    try {
      const r = await reconnectMcpServer(s.id)
      if (r.success) {
        apply(r.data)
        message.success('已发起重连，连接完成后状态自动刷新')
      } else message.error(r.msg || '重连失败')
    } catch (e) { message.error(e.message || '重连失败') }
    finally { reconnectingId.value = '' }
  }

  const labels = useMcpToolLabels()
  const { toolEditing, toolDraft, toolSaving, startToolEdit, cancelToolEdit, saveToolLabel } = labels

  onBeforeUnmount(stopPoll) // 离开页面就别再轮询了

  return {
    servers, toolsEnabled, loading, reloading, checkedAt, keyword, expanded, rawOpenId,
    testingId, togglingId, reconnectingId, batchBusy,
    connectedCount, filtered, selectableIds,
    batchMode, selected, allChecked, someChecked, toggleSelect, toggleBatchMode, toggleAll,
    loadStatus, doReload, apply, toggleTools, toggleRaw, copyText, testFailed,
    toggleEnabled, removeServer, reconnectServer,
    doBatchEnabled, doBatchReconnect, doBatchDelete,
    toolEditing, toolDraft, toolSaving, startToolEdit, cancelToolEdit, saveToolLabel
  }
}
