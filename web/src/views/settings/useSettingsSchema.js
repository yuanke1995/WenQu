// @ts-check
// 系统设置页「表单与落库」域（从 SettingsPage.vue 抽出）：schema 拉取、表单回填、提交载荷、
// 脏检测、保存、恢复本组默认、部署属性只读区。
//
// 抽出理由：约 300 行，只关心「配置值怎么从后端进表单、改完怎么回去」；
// 与折叠视图、定时任务运维、索引运维无关。
//
// 两条不能丢的口径：
//   · 敏感项（password）不回填掩码，留空＝沿用已存值，提交时跳过该键（否则会把库里的 Key 清掉）；
//   · 多选名单恒为数组、提交成逗号串，空数组也要提交空串——那是「清空」的唯一通路。

import { ref, computed } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { getConfig, getConfigSchema, saveConfig, resetConfig } from '../../api'
import { FIELDS, buildDefaultForm, readForm, writeForm, applyServerSchema } from '../../configSchema'

/**
 * 快照 → 表单（从 fetchAndFill 再拆）：每项按类型归一，同时产出「来源徽标」与「敏感项占位文案」。
 * @param {any} d 后端 snapshot 原始载荷
 * @param {any} target 表单对象（就地写）
 */
/** 单个字段的原始值 → 表单值（类型归一；敏感项与多选的特殊口径都在这里） */
function valueOf(f, raw, hints) {
  // 多选名单先判：库里是逗号串、表单里恒为数组，空值也不能例外
  if (f.type === 'multiselect') {
    return String(raw ?? '').split(/[,\n\r，;；]+/).map(s => s.trim()).filter(Boolean)
  }
  // 敏感项不回填掩码：输入框留空，提交时跳过，后端保留已存值
  if (f.type === 'password' && typeof raw === 'string' && raw.startsWith('****')) {
    hints[f.backendKey] = /apikey/i.test(f.key) ? '留空以沿用当前 API Key' : '留空以沿用当前值'
    return ''
  }
  if (raw === undefined || raw === null || raw === '') {
    return f.type === 'switch' ? false : (f.type === 'number' ? f.def : (f.def ?? ''))
  }
  if (f.type === 'number') return Number(raw)
  if (f.type === 'switch') return raw === 'true' || raw === true
  return raw
}

/**
 * 快照 → 表单（从 fetchAndFill 再拆）：每项按类型归一，同时产出「来源徽标」与「敏感项占位文案」。
 * @param {any} d 后端 snapshot 原始载荷
 * @param {any} target 表单对象（就地写）
 */
function fillFromSnapshot(d, target) {
  const src = {}
  const hints = {}
  for (const f of FIELDS) {
    const cell = d[f.group]?.[f.submitKey || f.key]
    if (cell && (cell.source || cell.invalid)) {
      src[f.backendKey] = { source: cell.source, invalid: cell.invalid || null }
    }
    let v = valueOf(f, cell?.value, hints)
    if (f.factor) v = Math.round(Number(v) / f.factor)
    writeForm(target, f.path, v)
  }
  return { src, hints }
}

/** 部署属性：改一次不会迁移存量，看上去就像「数据消失」，所以只读展示当前生效值 */
const DEPLOY_ITEMS = [
  { panel: 'debug', key: 'chat.agentscopeStateDir', label: '框架引擎工作区目录' },
  { panel: 'debug', key: 'chat.agentscopeRedisPrefix', label: '框架引擎 Redis 前缀' },
  { panel: 'debug', key: 'chat.sessionLogArchive.dir', label: '会话日志归档目录' },
  { panel: 'debug', key: 'chat.scratchDir', label: '聊天档临时目录' },
  { panel: 'sandbox', key: 'workspace.sessionRootBase', label: '会话目录根（执行器上）' }
]

/**
 * @param {object} deps
 * @param {any} deps.activeFormPanel 当前实际渲染字段所属的 panel key
 * @param {(key: string) => string} deps.groupLabel 分组短名（恢复默认的确认文案要用）
 * @param {(raw: any) => void} deps.onSchemaReady schema 就绪后的深链处理
 */
export function useSettingsSchema({ activeFormPanel, groupLabel, onSchemaReady }) {
  const loading = ref(false)
  const saving = ref(false)
  // 字段定义是否已从后端到达：定义到位前不渲染表单（blocksOf/currentPanel 都依赖字段数组）
  const schemaLoaded = ref(false)

  // 初始为空壳：字段定义来自后端 ⇒ 只有拿到定义后才能 buildDefaultForm()
  const form = ref(/** @type {any} */ ({ keyword: {} }))
  /** 每项此刻由哪一层说话（后端 snapshot 带回来的 source/invalid）：只在异常时出徽标 */
  const sources = ref(/** @type {any} */ ({}))
  /** 已存敏感项 backendKey → 占位文案（敏感项不回填掩码，留空＝沿用已存值） */
  const secretHints = ref(/** @type {any} */ ({}))

  const deployRaw = ref(/** @type {any} */ ({}))
  const deployRows = computed(() => {
    const d = deployRaw.value
    return DEPLOY_ITEMS.filter(it => it.panel === activeFormPanel.value)
      .map(it => {
        const cell = d[it.key.split('.')[0]]?.[it.key.slice(it.key.indexOf('.') + 1)]
        return { ...it, reported: Boolean(cell), value: cell?.value ?? '', isDefault: cell?.source === 'CODE_DEFAULT' }
      })
      // 只丢「后端根本没回这一项」；「回了但值是空」要留着——那是真的没配
      .filter(it => it.reported)
  })

  /* ==================== 回填 ==================== */
  const fetchAndFill = async () => {
    loading.value = true
    try {
      // 定义先行：渲染字段、构建表单默认值、以及后续提交校验提示都基于它
      const rs = await getConfigSchema()
      if (!rs || !rs.success || !rs.data) throw new Error((rs && rs.msg) || '配置字段定义加载失败')
      applyServerSchema(rs.data)
      form.value = buildDefaultForm()
      secretHints.value = {}
      schemaLoaded.value = true
      onSchemaReady()
      const r = await getConfig()
      if (r.success && r.data) {
        const { src, hints } = fillFromSnapshot(r.data, form.value)
        sources.value = src
        secretHints.value = hints
        initialPayload.value = buildPayload()
      }
    } catch (e) { message.error(e.message || '加载配置失败') }
    finally { loading.value = false }
  }

  /* ==================== 提交载荷与脏检测 ==================== */
  const buildPayload = () => {
    const out = {}
    for (const f of FIELDS) {
      let v = readForm(form.value, f.path)
      if (f.type === 'multiselect') {
        // 数组 → 后端那一个逗号串键。空数组也要提交成空串：这是「库里清空」的唯一通路
        const joined = (Array.isArray(v) ? v : []).map(s => String(s).trim()).filter(Boolean).join(',')
        ;(out[f.group] = out[f.group] || {})[f.submitKey || f.key] = joined
        continue
      }
      if (typeof v === 'string') {
        v = v.trim()
        // 敏感项留空＝沿用已存值，不发空串（否则会把库里的 Key 清掉）
        if (f.type === 'password' && !v) continue
      } else if (typeof v === 'number' || typeof v === 'boolean') {
        v = String(v)
      } else if (v === undefined || v === null) {
        continue
      }
      if (f.factor) v = String(Math.round(Number(v) * f.factor))
      ;(out[f.group] = out[f.group] || {})[f.submitKey || f.key] = v
    }
    return out
  }
  const initialPayload = ref(/** @type {any} */ (null))
  const dirtyPayload = computed(() => {
    const base = initialPayload.value
    if (!base) return {}
    const cur = buildPayload()
    const out = {}
    for (const g of Object.keys(cur)) {
      const cb = base[g] || {}
      const diff = {}
      for (const k of Object.keys(cur[g] || {})) {
        if (JSON.stringify(cur[g][k]) !== JSON.stringify(cb[k])) diff[k] = cur[g][k]
      }
      if (Object.keys(diff).length) out[g] = diff
    }
    return out
  })
  const dirtyCount = computed(() =>
    Object.values(dirtyPayload.value).reduce((n, g) => n + Object.keys(g).length, 0))

  const save = async () => {
    const payload = dirtyPayload.value
    if (!Object.keys(payload).length) { message.info('没有需要保存的改动'); return }
    saving.value = true
    try {
      const r = await saveConfig(payload)
      if (r.success) {
        const n = r.data && typeof r.data === 'object' ? Object.keys(r.data).length : 0
        if (n === 0) message.warning('没有可保存的配置项（后端未识别提交的键），请检查后重试')
        else {
          message.success('配置已保存并生效')
          initialPayload.value = buildPayload()
        }
      } else message.error(r.msg || '保存失败')
    } catch (e) { message.error(e.message || '保存失败') }
    finally { saving.value = false }
  }

  /* ==================== 恢复本组默认 ==================== */
  // 无「恢复本组默认」的分组（API Key 由数据库管理；调试组落库键前缀是 chat，按 panel 名重置匹配不到键）
  const NO_RESET = ['maintenance', 'debug']
  const resettingKey = ref('')
  const doResetGroup = async (key, label) => {
    resettingKey.value = key
    try {
      const r = await resetConfig([key])
      if (r.success) {
        message.success(`「${label}」已恢复默认`)
        await fetchAndFill()
      } else message.error(r.msg || '恢复失败')
    } catch (e) { message.error(e.message || '恢复失败') }
    finally { resettingKey.value = '' }
  }
  const onResetGroup = key => {
    const label = groupLabel(key)
    Modal.confirm({
      title: `恢复「${label}」为默认值？`,
      content: '该组当前的自定义值会被覆盖为出厂默认（模型 API Key 与向量模型组不受影响）。',
      okText: '恢复', cancelText: '取消',
      onOk: () => doResetGroup(key, label)
    })
  }

  return {
    loading, saving, schemaLoaded, form, sources, secretHints, deployRaw, deployRows,
    fetchAndFill, buildPayload, initialPayload, dirtyPayload, dirtyCount, save,
    NO_RESET, resettingKey, doResetGroup, onResetGroup
  }
}
