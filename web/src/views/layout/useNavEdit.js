// @ts-check
// 侧栏菜单「就地编辑」域（从 AppLayout.vue 抽出）：草稿模型、显隐开关、保存/恢复默认，
// 折叠联动与长按菜单区手势。
//
// 抽出理由：约 200 行，只关心「菜单列表怎么排、藏哪几个」这一件个人偏好；
// 摊在 1900 行外壳里时，改一次保存时序要在模板与拖拽/折叠三处之间翻找。
//
// 可见性口径与权限是两件事 —— 谁能**看到**哪些菜单 = RBAC；我把看到的**怎么排、藏哪几个** = 这里。
// 草稿模型：进入编辑时拉一次服务端状态存进 navEditRows（权威值），改动只落草稿，
// 点「保存」才提交；点编辑按钮再次退出则丢弃草稿（不重拉 —— 重拉会把未保存的改动覆盖成服务端值，
// 视觉上像"我的改动自己消失了"）。

import { ref, computed, onUnmounted } from 'vue'
import { getMyMenuLayout, saveMyMenuLayout } from '../../api'
import { useNavDrag } from './useNavDrag'

const LONG_PRESS_MS = 500
const LONG_PRESS_SLOP = 8

/**
 * @param {object} deps
 * @param {any} deps.message antd message
 * @param {any} deps.collapsed 侧栏折叠态 ref
 * @param {() => void} deps.toggleFold 折叠开关（长按时先展开）
 * @param {any} deps.navMenus 服务端菜单树 ref（编辑载入的回退源）
 * @param {() => Promise<void>} deps.reloadMenus 保存后重拉菜单树
 */
export function useNavEdit({ message, collapsed, toggleFold, navMenus, reloadMenus }) {
  const navEditing = ref(false)
  const navEditRows = ref(/** @type {any[]} */ ([]))          // [{ id, name, icon, renderAs, hidden }] 草稿
  const navEditBase = ref('')          // 进入编辑时的原始签名，用于算脏
  const navEditSaving = ref(false)
  const navEditLoading = ref(false)
  const navEl = ref(/** @type {any} */ (null))

  const editSig = () => navEditRows.value.map((r) => `${r.id}:${r.hidden ? 0 : 1}`).join('|')
  const navEditDirty = computed(() => editSig() !== navEditBase.value)
  /**
   * 是否真的渲染编辑器 = 在编辑态 **且** 侧栏展开。折叠态下 56px 图标条容不下带文字和开关的
   * 行（实测会溢出），所以模板一律判这个派生值而不是裸 navEditing。
   * 主路径是 toggleFold 里调 exitNavEdit 把状态清掉；这里是模板层的第二道保险。
   */
  const showNavEditor = computed(() => navEditing.value && !collapsed.value)

  /**
   * 退出编辑态并丢弃未保存草稿。navMenus 始终是服务端算出的权威结果、从未被本地改过，
   * 所以只要清掉草稿状态就等于回到编辑前的样子，**不需要**重拉 /auth/me。
   * 复用场景：点编辑按钮退出、**折叠侧栏**（见 toggleFold）。
   */
  function exitNavEdit () {
    navEditing.value = false
    navEditRows.value = []
    navEditBase.value = ''
  }

  async function toggleNavEdit () {
    if (navEditing.value) { exitNavEdit(); return }
    // 必须**等数据到位再切形态**：早一步就渲染出一个空编辑器，
    // navEditRows 还是 [] ⇒ 整列菜单瞬间塌成一行、接口回来后又撑开 —— 视觉上就是「闪一下」。
    // 期间按钮置 loading，既挡住连点也让这段等待有交代。
    navEditLoading.value = true
    try { await loadingNavEdit() } finally { navEditLoading.value = false }
    navEditing.value = true
  }

  /** 进入编辑时载入可调项全集（含已被自己隐藏的——否则开关就再也打不回来） */
  async function loadingNavEdit () {
    const r = await getMyMenuLayout()
    const data = (r && r.data) || {}
    const hidden = new Set(data.hidden || [])
    // 行数据取服务端全集（menu_pref 未剔除 hidden）；失败才回退 /auth/me 的 menus
    const src = Array.isArray(data.menus) && data.menus.length
      ? data.menus
      : navMenus.value.filter((m) => m.renderAs !== 'tab' && m.renderAs !== 'hidden')
    navEditRows.value = src.map((m) => ({
      id: m.id, name: m.name, icon: m.icon, renderAs: m.renderAs || 'sidebar', hidden: hidden.has(m.id)
    }))
    // 已有偏好时把顺序套回来（用户保存过的 order 对应服务端下发的排列，
    // 而 my-layout 的 menus 是「未施加偏好」的原始表序）
    if (Array.isArray(data.order) && data.order.length) {
      const rank = new Map(data.order.map((id, i) => [id, i]))
      navEditRows.value = navEditRows.value
        .map((row, i) => ({ r: row, k: rank.has(row.id) ? rank.get(row.id) : Number.MAX_SAFE_INTEGER - (navEditRows.value.length - i) }))
        .sort((a, b) => a.k - b.k)
        .map((x) => x.r)
    }
    navEditBase.value = editSig()
  }

  /** 开关回调给的是「新的 checked」，草稿存的是 hidden（取反） */
  function toggleHidden (id, checked) {
    const r = navEditRows.value.find((x) => x.id === id)
    if (r) r.hidden = !checked
  }

  async function saveNavLayout () {
    navEditSaving.value = true
    try {
      const res = await saveMyMenuLayout({
        order: navEditRows.value.map((r) => r.id),
        hidden: navEditRows.value.filter((r) => r.hidden).map((r) => r.id)
      })
      if (res && res.success) {
        message.success('侧栏已更新')
        // 先重拉再退编辑态：反过来做的话，退编辑瞬间渲染的是**旧顺序**的 navMenus，
        // 等接口回来才换成新顺序 —— 顺序先倒退一次再跳回来，就是保存后那一下「闪」。
        await reloadMenus()
        exitNavEdit()
      } else message.error((res && res.msg) || '保存失败')
    } catch (e) { message.error(e.message || '保存失败') }
    finally { navEditSaving.value = false }
  }

  async function resetNavDefault () {
    navEditSaving.value = true
    try {
      const res = await saveMyMenuLayout({ reset: true })
      if (res && res.success) {
        message.success('已恢复默认侧栏')
        await reloadMenus()
        exitNavEdit()
      } else message.error((res && res.msg) || '恢复失败')
    } catch (e) { message.error(e.message || '恢复失败') }
    finally { navEditSaving.value = false }
  }

  const drag = useNavDrag({ navEditRows, navEl })

  /* ---------------- 长按菜单区 = 直接进侧栏编辑 ----------------
   * 展开态下「编辑侧栏」按钮平时隐身（鼠标移到 logo 行才浮出），触屏更是连 hover 都没有，
   * 所以再给一条常驻的手势通道：按住菜单区 0.5s 直接进编辑态。
   * 四条边界，缺一条都会误伤日常操作：
   * 1. 长按触发后必须**吞掉紧随其后的那次 click**：松手时指针下还是原来那一项，
   *    不吞就变成「想改顺序，结果被带去别的页面」（按在「新建对话」上更直接，会新开一轮对话）；
   * 2. 移动超过 8px、指针抬起/取消、侧栏内滚动都判为「不是长按」——拖拽与滚动优先；
   * 3. 编辑态内不再起计时：那片区域的手势已被编辑行的拖拽排序占满；
   * 4. 折叠态也认这个手势：先展开再进编辑态——56px 图标条里放不下带文字和开关的编辑行。
   * 监听挂 window 而非 nav（同拖拽排序的取舍）：指针划出侧栏、或在栏外松手也收得到。
   */
  let lpTimer = null
  let lpFrom = null          // 按下点，用于判定「手抖还是拖动」
  let lpSwallow = false      // 长按已触发 → 下一次 click 要吞掉

  function onNavPressStart (ev) {
    // 新手势开始：上一轮长按若没换来 click（指针移出侧栏才松手），标记到此为止，
    // 否则它会吃掉这一次正常点击
    lpSwallow = false
    if (showNavEditor.value) return
    if (ev.button != null && ev.button !== 0) return   // 右键/中键不是长按，别抢右键菜单
    clearNavPress()
    lpFrom = { x: ev.clientX, y: ev.clientY }
    lpTimer = setTimeout(fireNavLongPress, LONG_PRESS_MS)
    window.addEventListener('pointermove', onNavPressMove)
    window.addEventListener('pointerup', clearNavPress)
    window.addEventListener('pointercancel', clearNavPress)
    window.addEventListener('scroll', clearNavPress, true)
  }
  function onNavPressMove (ev) {
    if (!lpFrom) return
    if (Math.abs(ev.clientX - lpFrom.x) > LONG_PRESS_SLOP ||
        Math.abs(ev.clientY - lpFrom.y) > LONG_PRESS_SLOP) clearNavPress()
  }
  function clearNavPress () {
    clearTimeout(lpTimer)
    lpTimer = null
    lpFrom = null
    window.removeEventListener('pointermove', onNavPressMove)
    window.removeEventListener('pointerup', clearNavPress)
    window.removeEventListener('pointercancel', clearNavPress)
    window.removeEventListener('scroll', clearNavPress, true)
  }
  function fireNavLongPress () {
    clearNavPress()
    lpSwallow = true
    if (navEditLoading.value) return   // 正在拉布局：再触发一次只会叠一次请求
    if (collapsed.value) toggleFold()  // 图标条里长按：先把侧栏展开，编辑 UI 才有地方放
    if (!navEditing.value) toggleNavEdit()
  }
  /** capture 阶段拦截长按后那一次 click：要拦在目标之前——编辑行里开关的 @click.stop 也在其内 */
  function onNavClickCapture (ev) {
    if (!lpSwallow) return
    lpSwallow = false
    ev.preventDefault()
    ev.stopPropagation()
  }
  /** 触屏长按会顺手唤起系统菜单/文本选择（按住期间 lpTimer 还在），一律掐掉；
   *  桌面右键因为没起计时所以不受影响 */
  function onNavContextMenu (ev) {
    if (lpTimer || lpSwallow) ev.preventDefault()
  }
  onUnmounted(clearNavPress)

  return {
    navEditing, navEditRows, navEditSaving, navEditLoading, navEl,
    navEditDirty, showNavEditor, exitNavEdit, toggleNavEdit, toggleHidden, saveNavLayout, resetNavDefault,
    onNavPressStart, onNavClickCapture, onNavContextMenu,
    editDragId: drag.editDragId, ghostTop: drag.ghostTop, ghostBox: drag.ghostBox, dragRow: drag.dragRow,
    onEditPointerDown: drag.onEditPointerDown, onEditPointerUp: drag.onEditPointerUp, onFlipEnd: drag.onFlipEnd
  }
}
