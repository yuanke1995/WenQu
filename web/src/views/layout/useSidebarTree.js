// @ts-check
// 侧栏会话树「分组与折叠」域（从 AppLayout.vue 抽出）：工作区/会话两段的分区模型、
// 折叠状态持久化、分区上下排序（长按表头拖动）、会话行标记。
//
// 抽出理由：约 210 行，只关心「侧栏这棵树怎么分组、怎么折、什么顺序」；
// 与菜单编辑、会话增删改、批量删除都无关。摊在 1900 行外壳里时，
// 改一条分组口径要在模板与五处 computed 之间翻找。

import { ref, reactive, computed } from 'vue'
import { sessionStore, visibleSessions, chatStreams, procSessions, NO_SPACE_KEY } from '../store'

const SPACES_KEY = 'app_space_collapsed'
const SEC_ORDER_KEY = 'app_side_sec_order'
const SEC_FOLD_KEY = 'app_side_section_folded'
const SEC_KEYS = ['solo', 'spaces']
const ARCHIVED_HEAD = { key: '__archived_head__', archivedHead: true }

/** 读一个 JSON 数组型 localStorage 键（隐私模式/存储被禁时回落默认） */
const readJsonArr = key => {
  try {
    const v = JSON.parse(localStorage.getItem(key) || '[]')
    return Array.isArray(v) ? v : []
  } catch (e) { return [] }
}

/** 分区表头长按拖动排序（短按仍是折叠/展开） */
function createSectionDrag({ sectionOrder, sectionDragging, sidebarSections, secHeadEls, toggleSection }) {
  let secPressTimer = 0
  let secDragClickGuard = false
  const persistSectionOrder = () => {
    try { localStorage.setItem(SEC_ORDER_KEY, JSON.stringify(sectionOrder.value)) } catch (e) { /* 忽略 */ }
  }
  // ---- 长按表头拖动排序：短按仍是折叠/展开，按住 350ms 后拖过另一段表头中线即交换 ----
  function swapSections (a, b) {
    const order = [...sectionOrder.value]
    const ia = order.indexOf(a)
    const ib = order.indexOf(b)
    if (ia < 0 || ib < 0) return
    order[ia] = b
    order[ib] = a
    sectionOrder.value = order
    sectionDragging.reordered = true
  }

  function onSecHeadPointerMove (e) {
    if (!sectionDragging.key) return
    const dx = e.clientX - sectionDragging.startX
    const dy = e.clientY - sectionDragging.startY
    if (!sectionDragging.armed) {
      // 没到长按时长就明显挪动：这是一次滚动/划选，取消这次长按
      if (Math.abs(dx) > 8 || Math.abs(dy) > 8) clearTimeout(secPressTimer)
      return
    }
    e.preventDefault()
    const keys = sidebarSections.value.map(s => s.key)
    const i = keys.indexOf(sectionDragging.key)
    if (i < 0) return
    const prevKey = keys[i - 1]
    const nextKey = keys[i + 1]
    if (prevKey) {
      const r = secHeadEls.get(prevKey)?.getBoundingClientRect()
      if (r && e.clientY < r.top + r.height / 2) return swapSections(sectionDragging.key, prevKey)
    }
    if (nextKey) {
      const r = secHeadEls.get(nextKey)?.getBoundingClientRect()
      if (r && e.clientY > r.top + r.height / 2) swapSections(sectionDragging.key, nextKey)
    }
  }

  function endSecHeadDrag () {
    clearTimeout(secPressTimer)
    if (sectionDragging.armed) {
      // 拖动结束浏览器还会补一次 click：别让它顺手把这一段折叠了
      secDragClickGuard = true
      if (sectionDragging.reordered) persistSectionOrder()
    }
    sectionDragging.armed = false
    sectionDragging.key = ''
    sectionDragging.reordered = false
    window.removeEventListener('pointermove', onSecHeadPointerMove)
    window.removeEventListener('pointerup', endSecHeadDrag)
    window.removeEventListener('pointercancel', endSecHeadDrag)
  }

  function onSecHeadPointerDown (e, sec) {
    if (sectionDragging.armed) return
    if (e.pointerType === 'mouse' && e.button !== 0) return
    if (e.target.closest && e.target.closest('.side-sec-op')) return
    secDragClickGuard = false
    sectionDragging.key = sec.key
    sectionDragging.startX = e.clientX
    sectionDragging.startY = e.clientY
    sectionDragging.reordered = false
    clearTimeout(secPressTimer)
    secPressTimer = setTimeout(() => { sectionDragging.armed = true }, 350)
    window.addEventListener('pointermove', onSecHeadPointerMove, { passive: false })
    window.addEventListener('pointerup', endSecHeadDrag)
    window.addEventListener('pointercancel', endSecHeadDrag)
  }

  function onSecHeadClick (sec) {
    if (secDragClickGuard) { secDragClickGuard = false; return }
    toggleSection(sec)
  }

  return { onSecHeadPointerDown, onSecHeadClick }
}

/** 分区/工作区的展开收起动画：高度由内容决定，每次按 scrollHeight 现测。
 *  结束后清掉内联高度，回到自适应——否则窗口或字号一变，内容就会被旧高度裁掉。 */
export const foldEnter = el => {
  el.style.height = '0px'
  el.style.opacity = '0'
  void el.offsetHeight
  el.style.height = el.scrollHeight + 'px'
  el.style.opacity = '1'
}
export const foldLeave = el => {
  el.style.height = el.scrollHeight + 'px'
  el.style.opacity = '1'
  void el.offsetHeight
  el.style.height = '0px'
  el.style.opacity = '0'
}
export const foldDone = el => {
  el.style.height = ''
  el.style.opacity = ''
}

/**
 * @param {object} deps
 * @param {any} deps.searchKw 会话搜索词 ref（搜索态强制全展开：搜到却看不见是死胡同）
 */
export function useSidebarTree({ searchKw }) {
  // ---- 工作区折叠状态（按工作区 key 记忆，默认全展开） ----
  const collapsedSpaces = reactive(new Set(readJsonArr(SPACES_KEY)))
  const spaceHidden = space => !searchKw.value && collapsedSpaces.has(space.key)
  const persistCollapsedSpaces = () => {
    try { localStorage.setItem(SPACES_KEY, JSON.stringify([...collapsedSpaces])) } catch (e) { /* 忽略 */ }
  }
  const toggleSpace = space => {
    // 搜索态强制全展开：此时点名字不写折叠状态，
    // 否则清空搜索后会突然发现这个工作区被折叠了，而用户从没看到它折起来过
    if (searchKw.value) return
    if (collapsedSpaces.has(space.key)) collapsedSpaces.delete(space.key)
    else collapsedSpaces.add(space.key)
    persistCollapsedSpaces()
  }

  // ---- 两段（会话 / 工作区）的上下顺序：长按表头拖动交换，按本机记忆 ----
  const sectionOrder = ref((() => {
    const saved = readJsonArr(SEC_ORDER_KEY)
    const out = [...new Set(saved.filter(k => SEC_KEYS.includes(k)))]
    for (const k of SEC_KEYS) if (!out.includes(k)) out.push(k)
    return out
  })())
  const soloSpace = computed(() => sessionStore.spaces.find(s => s.key === NO_SPACE_KEY) || null)
  const projectSpaces = computed(() => sessionStore.spaces.filter(s => s.key !== NO_SPACE_KEY))

  // 分区数据：第一段「快速对话」= 不属于任何真实工作区的会话（没挂工作区 + implicit 兜底容器，
  // 后端用 __nospace__ 一次过滤）——名字与顶栏「新建对话」的落点对齐，和「工作区」段互斥；
  // 第二段「工作区」= 用户新建的工作区 + 已归档。
  // 两段共用同一套行模板，bare 控制有没有工作区头；single（仅工作区段）控制有没有分区头——
  // 只剩一个真实工作区时「工作区 (1)」与空间头是两行几乎相同的信息，隐掉分区头直接渲染空间头。
  // 排除虚拟分组（接口不可用时的「全部会话」）：它 selectable=false 没有 ⋯ 菜单，
  // 隐头会连带丢掉「新建工作区 / 这台电脑」两个入口；也排除搜索态，避免输入时表头忽现忽隐。
  const sidebarSections = computed(() => {
    const out = []
    const solo = soloSpace.value
    // 搜索态 0 命中的「快速对话」段不占位置；非搜索态即使没有没挂工作区会话也保留空态
    // （对应基准稿里的「任务 (0) / 暂无任务」：位置稳定，用户才形成肌肉记忆）
    const soloVisible = Boolean(solo) && (!searchKw.value || solo.count > 0)
    if (soloVisible) {
      out.push({ key: 'solo', title: '快速对话', count: solo.count, rows: [solo], bare: true, spacesSection: false })
    }
    const rows = [...projectSpaces.value]
    // 搜索态不显示归档（搜索的是会话，不是翻旧工作区），也就省掉归档工作区的懒加载
    if (!searchKw.value && sessionStore.archived.length) {
      rows.push(ARCHIVED_HEAD)
      if (sessionStore.archivedOpen) rows.push(...sessionStore.archived)
    }
    // 搜索态只剩「快速对话」有命中时，不再额外渲染一块「工作区 (0) / 没有匹配」——
    // 两块空态上下叠着，会让人以为工作区加载失败
    if (!searchKw.value || rows.length || !soloVisible) {
      const single = !searchKw.value && projectSpaces.value.length === 1 && !projectSpaces.value[0].virtual
      out.push({ key: 'spaces', title: '工作区', count: projectSpaces.value.length, rows, bare: false, spacesSection: true, single })
    }
    // 可见性决定之后，再按用户拖出来的顺序排：搜索态某段没命中时不占位，顺序照样成立
    return sectionOrder.value.map(k => out.find(s => s.key === k)).filter(Boolean)
  })

  /** 表头「展开/折叠全部」的作用域 = 此刻列在「工作区」段里的工作区行
   *  （归档头不是工作区；已归档没展开时那些工作区也不在内——只管看得见的这一批） */
  const foldableSpaces = computed(() => {
    const sec = sidebarSections.value.find(s => s.key === 'spaces')
    return sec ? sec.rows.filter(r => !r.archivedHead) : []
  })
  const allSpacesExpanded = computed(() =>
    foldableSpaces.value.length > 0 && foldableSpaces.value.every(s => !spaceHidden(s)))
  function foldAllSpaces (collapse) {
    for (const s of foldableSpaces.value) {
      if (collapse) collapsedSpaces.add(s.key)
      else collapsedSpaces.delete(s.key)
    }
    persistCollapsedSpaces()
  }

  // ---- 分区整段的收起（表头那一行本身是开关，「会话」「工作区」各记各的） ----
  // 与单个工作区的折叠是两件事：整段收起=连工作区名一起藏掉，单个收起=只藏这个工作区下的会话。
  // 搜索态强制展开（同 spaceHidden 的理由：搜到却看不见是死胡同）。
  const foldedSections = reactive(new Set(readJsonArr(SEC_FOLD_KEY)))
  const secHidden = sec => foldedSections.has(sec.key) && !searchKw.value
  function toggleSection (sec) {
    // 同 toggleSpace：搜索态点表头不写折叠状态，否则清空搜索后凭空多出一段收起的分区
    if (searchKw.value) return
    if (foldedSections.has(sec.key)) foldedSections.delete(sec.key)
    else foldedSections.add(sec.key)
    try { localStorage.setItem(SEC_FOLD_KEY, JSON.stringify([...foldedSections])) } catch (e) { /* 忽略 */ }
  }

  const secHeadEls = new Map()
  const setSecHeadEl = (key, el) => { if (el) secHeadEls.set(key, el); else secHeadEls.delete(key) }
  const sectionDragging = reactive({ key: '', armed: false, startX: 0, startY: 0, reordered: false })
  const secDrag = createSectionDrag({ sectionOrder, sectionDragging, sidebarSections, secHeadEls, toggleSection })

  // ---- 会话行标记 ----
  // 会话行上的时钟标记：只标启用中的任务（停用的提示「它会自己跑」是假的）
  const jobsBySession = computed(() => {
    const map = {}
    for (const j of sessionStore.tasks) {
      if (!j.sessionId || !j.enabled) continue
      ;(map[j.sessionId] = map[j.sessionId] || []).push(j)
    }
    return map
  })
  const jobsOfSession = sid => jobsBySession.value[sid] || []
  const jobsTip = sid => jobsOfSession(sid).map(j => `${j.name}（${j.cron}）`).join('\n')

  /** 这一行要不要「亮着」：本机还在生成回答，或它的沙盒里还背着没停的进程。
   *  两种状态共用同一套呼吸视觉（不为后台进程另开第二套），靠悬停提示分辨是哪一种。 */
  const sessBusy = s => chatStreams.has(s.id) || procSessions.has(s.id)

  /** 会话行悬停提示：标题太长被截断时补全文（所属工作区已由分组头表达，不再重复） */
  const sessTooltip = s => {
    const base = s.title || '新对话'
    const n = procSessions.get(s.id)
    if (!n) return base
    return `${base}\n沙盒里有 ${n} 个后台进程还在跑（进这段对话，在右栏「后台进程」里停）`
  }

  // 会话行在摊平列表里的全序下标：生成中的会话按它取呼吸相位（见 .sess-item.running）。
  // 分组只改渲染位置、不改顺序，所以平铺下标就是它的相位序号。
  const allVisibleSessions = computed(visibleSessions)
  const sessRowOrdinal = computed(() => {
    const m = new Map()
    sessionStore.list.forEach((s, i) => m.set(s.id, i))
    return m
  })

  return {
    collapsedSpaces, spaceHidden, toggleSpace, persistCollapsedSpaces,
    sectionOrder, sectionDragging, setSecHeadEl, ...secDrag,
    sidebarSections, foldableSpaces, allSpacesExpanded, foldAllSpaces,
    secHidden, toggleSection,
    jobsOfSession, jobsTip, sessBusy, sessTooltip,
    allVisibleSessions, sessRowOrdinal
  }
}
