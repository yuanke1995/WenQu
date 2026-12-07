// @ts-check
// MCP 面板「JSON 导入 / 导出 / 近 7 天统计」域（从 McpPanel.vue 抽出）。
//
// 抽出理由：约 200 行，三件事都是「整批进出」的旁路动作；与列表状态、编辑表单无关。
//
// 导入只认 http(s) 地址型条目（本地进程 command/stdio 型跳过并说明原因）；
// 导出纯前端构造 mcpServers JSON，带凭据的服务只列名单、不导出值。

import { ref, computed } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { importMcpServers, getMcpSelfStats } from '../../api'
import { downloadBlob } from '../../utils/download'
import { guessType, MAX_MCP_SERVERS } from './mcpFormat'

/**
 * @param {object} deps
 * @param {any} deps.servers 服务清单 ref
 * @param {(retry?: boolean) => Promise<void>} deps.loadStatus 状态重载
 * @param {any} deps.formOpen 编辑弹窗开关（导入成功后要一并关掉）
 */
/**
 * 解析并逐条校验 mcpServers JSON（从 useMcpTransfer 再拆）：只认 http(s) 地址型条目，
 * 本地进程（command/stdio）型跳过并说明原因。
 * @param {string} text
 * @param {any[]} servers 现有服务（查重与配额）
 */
function parseMcpImport(text, servers) {
  let obj
  try { obj = JSON.parse(text) } catch (e) {
    return { error: 'JSON 解析失败：' + (e.message || '') }
  }
  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
    return { error: 'JSON 顶层应为对象（或含 mcpServers 的对象）' }
  }
  const src = obj.mcpServers && typeof obj.mcpServers === 'object' ? obj.mcpServers : obj
  const existing = new Set(servers.map(s => s.name))
  let quota = Math.max(0, MAX_MCP_SERVERS - servers.length)
  const seen = new Set()
  const out = []
  let idx = 0
  for (const [rawName, cfg] of Object.entries(src)) {
    const entry = validateImportEntry(String(rawName || '').trim(), cfg, { existing, seen, quota })
    if (entry.ok) { quota--; seen.add(entry.name) }
    out.push({ key: ++idx, ...entry })
  }
  return { items: out }
}

/**
 * 单条导入条目的校验（从 parseMcpImport 再拆）：返回 ok 与原因；通过时带 url/type/headers。
 * @param {string} name
 * @param {any} cfg
 * @param {{existing: Set<string>, seen: Set<string>, quota: number}} ctx
 */
function validateImportEntry(name, cfg, ctx) {
  const bad = reason => ({ name, ok: false, reason })
  if (!cfg || typeof cfg !== 'object') return bad('配置不是对象')
  if (!cfg.url) return bad(cfg.command ? '平台暂不支持本地进程（stdio）型服务' : '缺少 url')
  const url = String(cfg.url).trim()
  if (!/^https?:\/\//i.test(url)) return bad('只支持 http(s) 地址')
  if (!name) return bad('缺少名称')
  if (name.includes('/')) return bad('名称不能包含 /')
  if (name.length > 40) return bad('名称不能超过 40 个字符')
  if (ctx.existing.has(name) || ctx.seen.has(name)) return bad('已存在同名服务')
  if (ctx.quota <= 0) return bad(`已达上限（每人最多 ${MAX_MCP_SERVERS} 个）`)
  return {
    name, ok: true, url, type: guessType(cfg, url),
    headers: cfg.headers && typeof cfg.headers === 'object' && !Array.isArray(cfg.headers) ? cfg.headers : undefined
  }
}

export function useMcpTransfer({ servers, loadStatus, formOpen }) {
  /* ==================== 导出 ==================== */
  const exportOpen = ref(false)
  const exportWithHeaders = computed(() => servers.value.filter(s => s.hasHeaders))
  const doExport = () => {
    if (!servers.value.length) return
    exportOpen.value = true
  }
  const downloadExport = () => {
    const mcpServers = {}
    servers.value.forEach(s => { mcpServers[s.name] = { url: s.url, type: s.type } })
    const payload = { mcpServers }
    const withHeaders = servers.value.filter(s => s.hasHeaders).map(s => s.name)
    if (withHeaders.length) {
      payload['x-wenqu-notes'] = `以下服务配置了请求头，导入后需重新填写：${withHeaders.join('、')}`
    }
    downloadBlob(JSON.stringify(payload, null, 2), 'wenqu-mcp-servers.json', 'application/json')
    message.success(`已导出 ${servers.value.length} 个服务`)
  }
  const confirmExport = () => {
    downloadExport()
    exportOpen.value = false
  }

  /* ==================== JSON 粘贴导入 ==================== */
  const importOpen = ref(false)
  const importText = ref('')
  const importPreview = ref([])
  const importBusy = ref(false)
  const importable = computed(() => importPreview.value.filter(x => x.ok))

  const openImport = () => {
    importText.value = ''
    importPreview.value = []
    importOpen.value = true
  }

  const parseImportText = () => {
    const res = parseMcpImport(importText.value, servers.value)
    if (res.error) { message.error(res.error); return }
    importPreview.value = res.items
    if (!res.items.length) message.warning('没有解析到任何条目')
  }

  const doImport = async () => {
    const payload = importable.value.map(x => ({ name: x.name, url: x.url, type: x.type, headers: x.headers }))
    importBusy.value = true
    try {
      const r = await importMcpServers(payload)
      if (!r.success) { message.error(r.msg || '导入失败'); return }
      const data = r.data || {}
      const added = data.added || []
      const backendSkipped = data.skipped || []
      const localSkipped = importPreview.value.filter(x => !x.ok)
      const reasons = [
        ...localSkipped.map(x => `「${x.name || '未命名'}」：${x.reason}`),
        ...backendSkipped.map(x => `「${x.name || '未命名'}」：${x.reason}`)
      ]
      if (reasons.length) {
        Modal.warning({
          title: `已导入 ${added.length} 个，跳过 ${reasons.length} 个`,
          content: reasons.join('；'),
          okText: '知道了'
        })
      } else {
        message.success(`已导入 ${added.length} 个服务，后台连接中`)
      }
      importOpen.value = false
      formOpen.value = false
      importText.value = ''
      importPreview.value = []
      await loadStatus()
    } catch (e) { message.error(e.message || '导入失败') }
    finally { importBusy.value = false }
  }

  /* ==================== 近 7 天用量 ==================== */
  const emptyStats = () => ({ total: 0, success: 0, failed: 0, avgMs: 0, byServer: [], byTool: [] })
  const stats = ref(emptyStats())
  const statsLoading = ref(false)
  const statsOpen = ref(false)
  const statsByServer = computed(() => {
    const m = {}
    for (const x of (stats.value.byServer || [])) if (x && x.server) m[x.server] = x
    return m
  })
  /** 工具裸名 → 用户起的中文名（未起名的不进表，统计里直接显示裸名） */
  const toolLabels = computed(() => {
    const m = {}
    for (const s of servers.value) {
      for (const t of (s.tools || [])) {
        if (t.label && t.label !== t.name) m[t.name] = t.label
      }
    }
    return m
  })
  const statsSummary = computed(() => {
    if (statsLoading.value && !stats.value.total) return '近 7 天统计加载中…'
    if (!stats.value.total) return '近 7 天暂无调用'
    const total = Number(stats.value.total) || 0
    const failed = Number(stats.value.failed) || 0
    return `近 7 天 ${total} 次 · 成功率 ${total ? Math.round((total - failed) / total * 100) : 0}%`
  })
  const usageOf = s => {
    const x = statsByServer.value[s.name]
    if (!x || !Number(x.calls)) return ''
    const rate = Math.round((x.calls - (x.failed || 0)) / x.calls * 100)
    return `近 7 天 ${x.calls} 次 · ${rate}%`
  }
  const usageTitle = s => {
    const x = statsByServer.value[s.name]
    return x ? `${x.calls} 次调用，失败 ${x.failed} 次，平均 ${x.avgMs}ms` : ''
  }

  const loadStats = async ({ silent = false } = {}) => {
    statsLoading.value = true
    try {
      const r = await getMcpSelfStats(7)
      if (r.success) stats.value = { ...emptyStats(), ...(r.data || {}) }
    } catch (e) {
      if (!silent) message.error(e.message || '统计加载失败')
    } finally {
      statsLoading.value = false
    }
  }
  const openStats = () => {
    statsOpen.value = true
    loadStats()
  }

  return {
    exportOpen, exportWithHeaders, doExport, confirmExport,
    importOpen, importText, importPreview, importBusy, importable, openImport, parseImportText, doImport,
    stats, statsLoading, statsOpen, toolLabels, statsSummary, usageOf, usageTitle, loadStats, openStats
  }
}
