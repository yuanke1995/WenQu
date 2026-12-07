// @ts-check
// 文档页「知识块」域（从 DocumentsPage.vue 抽出）：切片列表/过滤/结构导图、详情、
// 行内展开直读、问答对懒加载、搜索词高亮。
//
// 抽出理由：这一域是「一份切片列表 + 派生的树/统计 + 若干懒加载缓存」，与文档列表、
// 解析队列、版本抽屉互不相干；摊在 2000 行 SFC 里时，改一条过滤口径要在模板与四个
// 弹窗之间翻找。
//
// 拆成两个状态工厂：列表/树（纯派生，只依赖 estimateTokens 与渲染函数）、
// 问答对/展开（带异步缓存，需要 api 与检索弹窗句柄）。外层只做装配。

import { ref, computed, nextTick } from 'vue'

/** 图片数（images 列可能是 JSON 串或数组；坏数据按 0 计） */
const imgCountOf = r => {
  try {
    const im = typeof r.images === 'string' ? JSON.parse(r.images || '[]') : (r.images || [])
    return Array.isArray(im) ? im.length : 0
  } catch (e) { return 0 }
}

// 章节路径唯一口径：后端只在标题层级≥2 时才写 titlePath（单层标题/MinerU h1 平铺时为空），
// 此时树回退用 title 当路径——建树与点章节名过滤必须同源，否则点过去永远匹配不上
const normPath = r => String(r.titlePath || r.title || '未分类')
  .split('>').map(s => s.trim()).filter(Boolean).join(' > ')

/** 切片列表 / 过滤 / 结构导图 / 统计 / 详情（纯派生，无异步） */
function createKbListState({ estimateTokens, renderMd, prepKnowledgeContent }) {
  const kbVisible = ref(false)
  const kbLoading = ref(false)
  const kbList = ref([])
  const kbDocName = ref('')
  const kbDocId = ref('')
  const kbSearch = ref('')
  const kbPathFilter = ref('')
  // 知识块列表表体滚动高度：随视口自适应（一页 20 条在矮屏会超出屏幕；下限 200，上限 520）
  const kbScrollY = Math.max(200, Math.min(520, window.innerHeight - 400))
  const kbView = ref('list')
  const kbCollapsed = ref(new Set())

  const kbFilteredList = computed(() => {
    const path = kbPathFilter.value
    const kw = kbSearch.value.trim().toLowerCase()
    return kbList.value.filter(k => {
      if (path) {
        const p = normPath(k)
        if (p !== path && !p.startsWith(path + ' > ')) return false
      }
      if (!kw) return true
      return (k.title || '').toLowerCase().includes(kw) || (k.content || '').toLowerCase().includes(kw)
    })
  })

  // 结构导图（3.3 知识导图 / 3.5 文件元数据导图）：按 titlePath 聚合成章节树，
  // 每节点带块数/token/图片数。纯前端派生，元数据来自已加载的切片，故与搜索过滤同步。
  const kbTreeRows = computed(() => {
    const mk = (name, path) => ({ name, path, children: new Map(), own: [], tokens: 0, imgs: 0, count: 0 })
    const root = mk('', '')
    for (const r of kbFilteredList.value) {
      const parts = normPath(r).split(' > ').filter(Boolean)
      let node = root
      let path = ''
      for (const p of parts) {
        path = path ? path + ' > ' + p : p
        if (!node.children.has(p)) node.children.set(p, mk(p, path))
        node = node.children.get(p)
      }
      node.own.push(r)
    }
    // 自底向上聚合：节点自身切片 + 全部子孙
    const agg = n => {
      let tokens = 0, imgs = 0
      for (const c of n.children.values()) { agg(c); tokens += c.tokens; imgs += c.imgs; n.count += c.count }
      for (const r of n.own) {
        tokens += estimateTokens((r.title || '') + (r.content || ''))
        imgs += imgCountOf(r)
      }
      n.tokens = tokens
      n.imgs = imgs
      n.count += n.own.length
      return n
    }
    agg(root)
    const rows = []
    const walk = (n, depth) => {
      const hasChild = n.children.size > 0
      const open = !kbCollapsed.value.has(n.path)
      rows.push({ name: n.name, path: n.path, count: n.count, tokens: n.tokens, imgs: n.imgs, depth, hasChild, open })
      if (hasChild && open) for (const c of n.children.values()) walk(c, depth + 1)
    }
    for (const c of root.children.values()) walk(c, 0)
    return rows
  })

  const toggleTreeNode = path => {
    const s = new Set(kbCollapsed.value)
    if (s.has(path)) s.delete(path); else s.add(path)
    kbCollapsed.value = s
  }
  /** 点章节名：回到切片列表并按该章节路径精确过滤（含子孙章节；结构视图只做导览） */
  const focusTreeNode = r => {
    kbPathFilter.value = r.path
    kbView.value = 'list'
  }

  // 切片统计（2.9）：合计 token 与未向量化块数（过滤后口径，随搜索实时变化）
  const kbStatTokens = computed(() => kbFilteredList.value
    .reduce((sum, r) => sum + estimateTokens((r.title || '') + (r.content || '')), 0))
  const kbNoVector = computed(() => kbFilteredList.value.filter(r => !r.vectorId).length)
  /** 空态文案：区分「章节筛选无结果 / 搜索无匹配 / 确实没有」 */
  const kbEmptyText = computed(() => {
    const hasPath = !!kbPathFilter.value
    const hasKw = !!kbSearch.value.trim()
    if (hasPath && hasKw) return '当前章节筛选与搜索条件下暂无知识块'
    if (hasPath) return '该章节下暂无知识块（可点上方标识清除筛选）'
    if (hasKw) return '没有匹配的知识块'
    return '暂无知识块'
  })

  const kbDetailVisible = ref(false)
  const kbDetail = ref(/** @type {any} */ (null))
  const kbDetailRow = ref(/** @type {any} */ (null))
  const kbDetailLoading = ref(false)
  const kbDetailErr = ref('')
  const kbDetailHtml = computed(() =>
    renderMd(prepKnowledgeContent(kbDetail.value?.content, kbDetail.value?.images), kbDetail.value?.images))

  return {
    kbVisible, kbLoading, kbList, kbDocName, kbDocId, kbSearch, kbPathFilter, kbScrollY,
    kbView, kbCollapsed, kbFilteredList, kbTreeRows, toggleTreeNode, focusTreeNode,
    kbStatTokens, kbNoVector, kbEmptyText,
    kbDetailVisible, kbDetail, kbDetailRow, kbDetailLoading, kbDetailErr, kbDetailHtml
  }
}

/** 问答对懒加载 / 行内展开直读 / 搜索词高亮（带异步缓存） */
function createKbQaState(deps) {
  const {
    api, copyText, renderMd, prepKnowledgeContent, probe,
    kbSearch, kbFilteredList, kbDocId, kbVisible, reparse
  } = deps
  // 列表只带 qaCount（角标/统计），展开才按块取内容：问答对条数=块数×每块条数，全量拉会明显放大响应
  const kbQaCache = ref(/** @type {any} */ ({}))
  const kbQaOpenAnswers = ref(new Set())
  const kbQaOverflow = ref(new Set())  // 折叠态下真正溢出的答案 id（决定是否显示「展开」）
  const kbQaAnswerEls = new Map()
  const kbQaState = id => kbQaCache.value[id] || { loading: false, error: '', list: [] }
  const kbQaTotal = computed(() => kbFilteredList.value
    .reduce((sum, r) => sum + (Number(r.qaCount) || 0), 0))
  const setKbQaAnswerRef = (id, el) => { if (el) kbQaAnswerEls.set(id, el); else kbQaAnswerEls.delete(id) }
  /** 只量折叠态答案：已展开的保留「收起」，不被测量结果抹掉 */
  const measureKbQaOverflow = () => {
    const next = new Set()
    kbQaAnswerEls.forEach((el, id) => {
      if (kbQaOpenAnswers.value.has(id)) { if (kbQaOverflow.value.has(id)) next.add(id); return }
      if (el.scrollHeight > el.clientHeight + 1) next.add(id)
    })
    kbQaOverflow.value = next
  }
  const loadKbQa = async (id, force = false) => {
    const cur = kbQaCache.value[id]
    if (!force && cur && (cur.loading || cur.loaded)) return
    kbQaCache.value[id] = { loading: true, error: '', list: [], loaded: false }
    try {
      const r = await api.listKnowledgeQa(id)
      const list = r.success && Array.isArray(r.data) ? r.data : []
      kbQaCache.value[id] = r.success
        ? { loading: false, error: '', list, loaded: true }
        : { loading: false, error: r.msg || '加载问答对失败', list: [], loaded: false }
    } catch (e) {
      kbQaCache.value[id] = { loading: false, error: e.message || '加载问答对失败', list: [], loaded: false }
    }
    nextTick(measureKbQaOverflow)
  }
  const toggleKbQaAnswer = id => {
    const s = new Set(kbQaOpenAnswers.value)
    if (s.has(id)) s.delete(id); else s.add(id)
    kbQaOpenAnswers.value = s
    nextTick(measureKbQaOverflow)
  }
  const copyKbQaQuestion = qa => copyText(qa.question || '', '已复制问题')
  /** 检索入口：试检索弹窗预填该问题并自动执行，知识块预览不关闭、展开态保留 */
  const probeKbQaQuestion = qa => {
    probe.query.value = String(qa.question || '')
    probe.autoRun.value = true
    probe.open.value = true
  }
  const resetKbQaView = () => {
    kbQaOpenAnswers.value = new Set()
    kbQaOverflow.value = new Set()
    kbQaAnswerEls.clear()
  }
  /** 空态出口：先在「知识库编辑」开启问答对增强，重解析才会生成；关掉弹层避免看到过期块 */
  const reparseKbDoc = () => {
    const id = kbDocId.value
    kbVisible.value = false
    reparse(id)
  }

  // 行内展开直读（对齐片段卡片：完整内容不再叠二级弹窗）
  const kbExpandedKeys = ref([])
  const kbExpandedDetail = ref(/** @type {any} */ (null))  // 展开块的详情（含签名图片）；未返回前先用列表数据即时渲染
  const onKbExpand = (expanded, record) => {
    resetKbQaView()
    if (!expanded) {
      kbExpandedKeys.value = []
      kbExpandedDetail.value = null
      return
    }
    kbExpandedKeys.value = [record.id]   // 单块展开：点其他行自动切换
    kbExpandedDetail.value = null
    if (Number(record.qaCount) > 0) loadKbQa(record.id)
    api.getKnowledgeDetail(record.id).then(r => {
      // 过期响应防护：仅当该块仍处于展开态才应用（列表刷新/切换后不覆盖）
      if (r.success && kbExpandedKeys.value[0] === record.id) kbExpandedDetail.value = r.data
    }).catch(() => { /* 详情失败不阻塞：用列表数据渲染（图片未签名时降级） */ })
    nextTick(measureKbQaOverflow)
  }
  const refreshKbExpandedDetail = () => {
    const id = kbExpandedKeys.value[0]
    if (!id) return
    api.getKnowledgeDetail(id).then(r => {
      if (r.success && kbExpandedKeys.value[0] === id) kbExpandedDetail.value = r.data
    }).catch(() => {})
  }

  /** 展开块 HTML：详情已返回用详情（签名图片），否则用列表行数据 */
  const kbChunkHtml = record => {
    const d = (kbExpandedDetail.value && kbExpandedDetail.value.id === record.id) ? kbExpandedDetail.value : record
    return renderMd(prepKnowledgeContent(d.content, d.images || []), d.images || [])
  }
  const copyKbContent = record => copyText(record.content || '', '已复制知识块内容')
  const kbCollapseWs = t => String(t || '').replace(/\s+/g, ' ')
  /** 搜索词高亮分段（大小写不敏感）：返回 [{t, hit}] 供模板逐段渲染，避免 v-html 注入 */
  const kbHighlightParts = text => {
    const t = String(text || '')
    const kw = kbSearch.value.trim()
    if (!kw) return [{ t, hit: false }]
    const lower = t.toLowerCase()
    const k = kw.toLowerCase()
    const parts = []
    let i = 0
    while (i < t.length) {
      const at = lower.indexOf(k, i)
      if (at < 0) { parts.push({ t: t.slice(i), hit: false }); break }
      if (at > i) parts.push({ t: t.slice(i, at), hit: false })
      parts.push({ t: t.slice(at, at + kw.length), hit: true })
      i = at + kw.length
    }
    return parts
  }

  return {
    kbQaCache, kbQaOpenAnswers, kbQaOverflow, kbQaState, kbQaTotal, setKbQaAnswerRef,
    measureKbQaOverflow, loadKbQa, toggleKbQaAnswer, copyKbQaQuestion, probeKbQaQuestion,
    resetKbQaView, reparseKbDoc,
    kbExpandedKeys, kbExpandedDetail, onKbExpand, refreshKbExpandedDetail,
    kbChunkHtml, copyKbContent, kbCollapseWs, kbHighlightParts
  }
}

/**
 * @param {object} deps
 * @param {any} deps.api 知识块相关接口集合（getKnowledgeDetail / listKnowledgeQa）
 * @param {any} deps.copyText 复制到剪贴板
 * @param {any} deps.renderMd Markdown 渲染（带图片签名解析）
 * @param {any} deps.prepKnowledgeContent 图片占位符预处理
 * @param {(s: string) => number} deps.estimateTokens 粗估 token
 * @param {(id: string) => void} deps.reparse 重解析文档
 * @param {{ open: any, query: any, autoRun: any }} deps.probe 试检索弹窗句柄
 */
export function useKbDomain(deps) {
  const list = createKbListState(deps)
  const qa = createKbQaState({ ...deps, ...list })
  return { ...list, ...qa }
}
