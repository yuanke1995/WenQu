// @ts-check
// 「被引用清单」域（从 ProvidersPage.vue 抽出）：额度不足 / 停用之后 / 删除被拒三处共用。
//
// 抽出理由：这是页面里最大的一块自洽逻辑（约 200 行）：实时拉引用清单、按类型给出跳转目标、
// 一次清掉历史会话里的模型选择、按同名模型批量替换到另一家供应商。
// 它只依赖「供应商列表」与 router，与卡片/表格渲染无关。
//
// 依赖注入：api / message / Modal / router / list / me。

import { ref, computed } from 'vue'

/**
 * 清单里的引用处数；**拉失败时返回 null 而不是 0**。
 * 把「没拉到」当成「没有引用」会让停用报出一句「没有地方在引用它的模型」，
 * 而卡片上那条本该出现的提醒也会一起消失——失败被读成干净。
 */
export const refTotalOf = d => (d && !d.error ? (d.total || 0) : null)

/** 引用类型的标签配色（按后果分档：直接失败=红，静默降质/个人范围=橙，全平台=紫，可忽略=灰） */
export const refKindColor = kind => ({
  kbEmbedding: 'error', kbGraph: 'error', kbParseVision: 'error', kbParseOcr: 'error',
  scheduledJob: 'error', workflow: 'error', agentShare: 'error',
  kbRerank: 'warning', docVision: 'warning', userDefault: 'warning',
  configSlot: 'purple', userConfig: 'default', session: 'default'
}[kind] || 'default')

/**
 * 知识库四类模型槽 → 配置弹窗里的定位键（与 KnowledgeBaseEditModal 上的 data-fix 同名）。
 * 光跳到达标页不算送到：落点页要吃 ?kbcfg=1&fix=<槽位> 自己把弹窗开起来、把那一组展开、亮那一项。
 */
export const KB_FIX = {
  kbEmbedding: 'embeddingRef', kbGraph: 'graphModelRef', kbRerank: 'rerankModel',
  kbParseVision: 'visionRef', kbParseOcr: 'ocrRef'
}

/**
 * 逐条引用的跳转目标。**只给真能改的地点**：无管理入口的（历史会话覆盖、已下线入口的遗留行、
 * 只能在重新上传时才清得掉的文档级覆盖）不给按钮，给了跳不过去比不给更让人困惑。
 * 注意这里与后端 `editable` **不是同一个问题**：editable 问「这处算不算还没清干净」（决定删不删得掉），
 * 这里问「能不能一键把人送到改的地方」。文档级覆盖就是两者不一致的那一类——算引用、但给不了按钮，
 * 于是必须在 refNoteOf 里把唯一改法写清楚，不能只留一句「无管理入口」。
 * 个人默认模型与历史个人配置那两类如果 uid 不是自己，是别人的配置，本界面改不了，故只对本人给入口。
 */
export const refJumpOf = (r, me) => {
  const fix = KB_FIX[r.kind]
  if (fix) return r.id ? { path: `/knowledge/${r.id}/docs`, query: { kbcfg: '1', fix } } : null
  // 系统配置槽位带的是它所属设置面板 key（后端 panelOf 解析），fix 用配置键本身：
  // 开到对的那一组、展开装着它的那一节、再亮那一行
  if (r.kind === 'configSlot') {
    return r.id ? { path: '/settings', query: { panel: r.id, fix: r.name } } : null
  }
  if (r.kind === 'scheduledJob') {
    return r.id ? { path: '/agents', query: { tab: 'scheduled', jobId: r.id } } : null
  }
  if (r.kind === 'workflow') {
    return r.id ? { path: '/agents', query: { tab: 'workflow', wf: r.id, wfedit: '1' } } : null
  }
  if (r.kind === 'agentShare') {
    return r.id ? { path: '/agents', query: { tab: 'agents', agentId: r.id, pub: '1' } } : null
  }
  if (r.kind === 'userDefault' && r.id && r.id === me) {
    return { path: '/profile', query: { panel: 'chat' } }
  }
  return null
}

/**
 * 不给跳转按钮的那几类，说清「为什么改不了、怎么办」——
 * 统一写「无管理入口」等于把用户指到一扇没把手的门：既然点不动，得说明替代路径或能不能不管。
 */
export const refNoteOf = r => {
  if (r.kind === 'session') return '逐条进该会话切一次模型即可覆盖；点右侧按钮可一次清干净'
  if (r.kind === 'userConfig') return '个人设置入口已下线，这一行是历史存量，不影响当前问答，可不管'
  if (r.kind === 'userDefault') return `属 ${r.name} 的个人设置，需其本人修改`
  if (r.kind === 'configSlot') return '该配置项在设置页里没有可改的入口'
  // 文档级图片理解模型只在上传那一刻选过，之后界面上没有再改它的地方——
  // 与其给一个打不开的按钮，不如把唯一能清掉它的动作说清楚
  if (r.kind === 'docVision') {
    return r.id ? '上传后没有单独改它的入口：重新上传同名文件、不选图片理解模型，覆盖即清掉回到跟随知识库'
      : '以上未列全，逐库看文档的图片理解设置'
  }
  return '无管理入口'
}

/**
 * 批量口真正写得回的引用类型（与 ProviderReferenceReplaceService 一一对应）。
 * 历史会话与系统配置槽位在清单里也算「可改」——前者用本弹窗的清除按钮、后者跳设置页——
 * 但后端批量口按设计不碰它们（会话清完是回落默认模型，不是换到目标供应商）；
 * 用 editableCount 当条数，会让只剩这两类时也亮出「一次替换这 N 处」，点下去只得到一句「没有可替换的引用」。
 */
const BATCH_REPLACE_KINDS = new Set([
  'kbEmbedding', 'kbGraph', 'kbRerank', 'kbParseVision', 'kbParseOcr',
  'docVision', 'scheduledJob', 'workflow', 'userDefault', 'agentShare'
])

/**
 * @param {object} deps
 * @param {any} deps.api 供应商接口集合
 * @param {any} deps.message antd message
 * @param {any} deps.Modal antd Modal
 * @param {any} deps.router vue-router
 * @param {any} deps.list 供应商列表 ref
 * @param {any} deps.me 当前登录人 uid computed
 * @param {() => Promise<void>} deps.reload 重拉列表（卡片上的引用数随之回落）
 */
export function useProviderRefs({ api, message, Modal, router, list, me, reload }) {
  const showRefs = ref(false)
  const refsLoading = ref(false)
  const refsProvider = ref(/** @type {any} */ (null))
  const refsData = ref(/** @type {any} */ (null))
  // 打开时它是不是已停用：决定这份清单讲「被用在哪里」还是「停用后还剩几处没解开」。
  // 每次拉清单都按当时的开关状态重算——弹窗里点「重新启用」后标题会翻回中性口径，
  // 因为那时「你刚停用了它」这个前提已经不成立，反悔出口也该跟着撤掉
  const refsOff = ref(false)
  const replaceTarget = ref('')
  const replacing = ref(false)
  const clearing = ref(false)
  const reEnabling = ref(false)

  const refsTitle = computed(() => {
    const n = refsProvider.value?.name || ''
    const total = refTotalOf(refsData.value)
    return refsOff.value && total ? `「${n}」已停用 · 这 ${total} 处还在用它`
      : `「${n}」的模型被用在哪里`
  })

  /** 候选：启用、可管理、不是自己（后端 replace 同样要求 provider:write，只列改得动的） */
  const replaceOptions = computed(() => {
    const cur = refsProvider.value
    return list.value
      .filter((p) => p.enabled && p.manageable && (!cur || p.id !== cur.id))
      .map((p) => ({ value: p.id, label: p.name }))
  })
  const replaceableCount = computed(() => (refsData.value?.items || [])
    .filter((r) => r.editable !== false && BATCH_REPLACE_KINDS.has(r.kind)).length)

  /** 拉一次实时清单（不用列表里的缓存：引用关系随时会变，别人也可能刚改了配置） */
  const loadRefs = async (p) => {
    refsProvider.value = p
    refsOff.value = !p.enabled
    refsData.value = null
    refsLoading.value = true
    // 批量替换默认推荐第一个候选（多数时候就是「还活着的那家同源」），不满意可在下拉里换
    replaceTarget.value = replaceOptions.value[0]?.value || ''
    try {
      const r = await api.listProviderReferences(p.id)
      refsData.value = (r && r.data) || {}
    } catch (e) {
      refsData.value = { items: [], total: 0, error: '引用清单加载失败，请重试' }
    } finally {
      refsLoading.value = false
    }
    return refsData.value
  }
  const openRefs = async (p) => {
    showRefs.value = true
    await loadRefs(p)
  }
  const jumpRef = (r) => {
    const to = refJumpOf(r, me.value)
    if (!to) return
    showRefs.value = false
    router.push(to)
  }

  // ---- 一次清除历史会话里指向本供应商的模型选择 ----
  // 为什么给它一个按钮：停用供应商或把模型移出列表，都不会让历史会话里钉着的那串值自己消失。
  // 用户改完这里能看见的所有引用，回到聊天页仍会被那句「模型已停用」挡住，而且一条条会话点过去才清得掉。
  const clearSessionModels = async () => {
    const p = refsProvider.value
    if (!p) return
    clearing.value = true
    try {
      const r = await api.clearProviderSessionModels(p.id)
      const cleared = (r && r.data && r.data.cleared) || 0
      message.success(cleared ? `已清除 ${cleared} 条会话的模型选择，它们回到跟随各自的默认模型` : '没有会话还在用这个供应商的模型')
      // 清完重查一次清单：那条「历史会话」应当消失。不重查用户读成「点了没生效」
      const d = await loadRefs(p)
      const total = refTotalOf(d)
      if (total !== null) p.refCount = total
    } catch (e) {
      message.error(`清除失败：${e?.message || '请稍后重试'}`)
    } finally {
      clearing.value = false
    }
  }

  /** 弹窗里就地反悔：重新启用它，并刷新这份清单（会话那条应随启用一起消失） */
  const reEnableFromRefs = async () => {
    const p = refsProvider.value
    if (!p) return
    reEnabling.value = true
    try {
      await api.setProviderEnabled(p.id, true)
      p.enabled = true
      p.refCount = 0
      message.success('已重新启用，它的模型回到可选清单')
      await loadRefs(p)
    } catch (e) {
      message.error(e.message || '启用失败')
    } finally {
      reEnabling.value = false
    }
  }

  const doReplaceAllRefs = async () => {
    const p = refsProvider.value
    const target = replaceTarget.value
    if (!p || !target) return
    replacing.value = true
    try {
      const r = await api.replaceProviderReferences(p.id, target)
      const d = (r && r.data) || {}
      const replaced = d.replaced || []
      const failed = d.failed || []
      if (replaced.length) message.success(`已替换 ${replaced.length} 处引用`)
      if (failed.length) {
        // 失败逐条列出来：多半是目标供应商没登记同名模型，吞成一句数字会让人以为「替换没生效」
        Modal.warning({
          title: `${failed.length} 处没换掉`,
          content: failed.map((f) => `「${f.name}」：${f.error || '目标供应商未登记同名启用模型'}`).join('；'),
          okText: '知道了'
        })
      }
      if (!replaced.length && !failed.length) message.info('没有可替换的引用')
      await loadRefs(p)
      await reload()   // 卡片上的剩余引用数随之回落
    } catch (e) {
      message.error(`替换失败：${e?.message || '请稍后重试'}`)
    } finally {
      replacing.value = false
    }
  }

  return {
    showRefs, refsLoading, refsProvider, refsData, refsOff, refsTitle,
    replaceTarget, replacing, replaceOptions, replaceableCount, clearing, reEnabling,
    loadRefs, openRefs, jumpRef, clearSessionModels, reEnableFromRefs, doReplaceAllRefs
  }
}
