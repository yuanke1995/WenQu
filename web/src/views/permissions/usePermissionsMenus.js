// @ts-check
// 权限管理页「菜单」域（从 PermissionsPage.vue 抽出）：菜单表、树形展开、可见性开关、
// 同级拖拽排序、增删改、父级候选（防环）。
//
// 抽出理由：约 260 行，只关心「导航菜单怎么长、怎么排序、怎么隐藏」；
// 与角色授权点、接口治理无关。

import { ref, computed } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { listMenus, createMenu, updateMenu, deleteMenu, getMenuRoles } from '../../api'
import { buildTree, MENU_FILTERS } from './permissionsMeta'

/**
 * @param {object} deps
 * @param {any} deps.loadOverview 概览重载
 * @param {any} deps.menus 菜单清单 ref（接口域也要用：所属菜单名/树）
 * @param {any} deps.menuRoles 菜单 → 可见角色 ref（接口展开行不需要，但列表要）
 */
/** 同级拖拽排序（10/20/30 序列）：从 usePermissionsMenus 再拆，只碰 menus 数组与后端顺序 */
function createMenuSort(menus, loadMenus) {
  const dragId = ref('')
  function onDragStart(record) { dragId.value = record.id }
  async function dropOn(target) {
    const from = menus.value.find(m => m.id === dragId.value)
    dragId.value = ''
    if (!from || !target || from.id === target.id) return
    if ((from.parentId || '') !== (target.parentId || '')) {
      message.warning('只能在同一父级内调整顺序')
      return
    }
    const siblings = menus.value
      .filter(m => (m.parentId || '') === (target.parentId || ''))
      .slice()
      .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))
    const fromIdx = siblings.findIndex(m => m.id === from.id)
    const toIdx = siblings.findIndex(m => m.id === target.id)
    if (fromIdx < 0 || toIdx < 0) return
    const [moved] = siblings.splice(fromIdx, 1)
    siblings.splice(toIdx, 0, moved)
    const changed = []
    siblings.forEach((m, i) => {
      const next = (i + 1) * 10
      if ((m.sortOrder ?? 0) !== next) {
        m.sortOrder = next
        changed.push(m)
      }
    })
    if (!changed.length) return
    // 树按扁平数组顺序组装，改完 sortOrder 必须重排源数组，否则界面要等下次拉取才变
    menus.value = menus.value.slice().sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))
    try {
      for (const m of changed) {
        await updateMenu(m.id, { sortOrder: m.sortOrder })
      }
      message.success('顺序已保存')
    } catch (e) {
      message.error(e.message || '排序保存失败')
      await loadMenus(true)
    }
  }


  return { dragId, onDragStart, dropOn }
}

export function usePermissionsMenus({ menus, loadOverview }) {
  const menusLoading = ref(false)
  const menuRoles = ref({})
  const menuRolesFailed = ref(false)
  const menuKeyword = ref('')
  const menuRenderFilter = ref('all')
  const menuExpanded = ref(true)
  let menusLoaded = false

  async function loadMenus(force = false) {
    if (menusLoaded && !force) return
    menusLoading.value = true
    try {
      const r = await listMenus()
      menus.value = (r && r.data) || []
      menusLoaded = true
    } catch (e) { message.error(e.message || '菜单加载失败') } finally { menusLoading.value = false }
  }
  async function loadMenuRoles() {
    try {
      const r = await getMenuRoles()
      if (r && r.success === false) throw new Error(r.msg || '反查失败')
      menuRoles.value = (r && r.data) || {}
      menuRolesFailed.value = false
    } catch (e) { menuRolesFailed.value = true }
  }

  /** 表格只接受扁平行：树按父级顺序展开，深度写进 __depth 供缩进 */
  const menuRows = computed(() => {
    const k = menuKeyword.value.trim().toLowerCase()
    const tree = buildTree(menus.value)
    const pass = n => {
      const ra = n.renderAs || 'sidebar'
      if (menuRenderFilter.value !== 'all' && ra !== menuRenderFilter.value) return false
      if (!k) return true
      return String(n.name || '').toLowerCase().includes(k) || String(n.path || '').toLowerCase().includes(k)
    }
    const rows = []
    const walk = (list, depth) => {
      for (const n of list) {
        // 不能把 children 带进行数据：a-table 见到 children 会自己画展开箭头，与这里的缩进重复
        const { children, ...rest } = n
        if (pass(n)) rows.push({ ...rest, __depth: depth })
        if (children && menuExpanded.value) walk(children, depth + 1)
      }
    }
    walk(tree, 0)
    return rows
  })
  function toggleAllMenus() { menuExpanded.value = !menuExpanded.value }

  const sort = createMenuSort(menus, loadMenus)
  const { dragId, onDragStart, dropOn } = sort

  /* ---------- 菜单弹窗 ---------- */
  const menuModal = ref(false)
  const saving = ref(false)
  const menuForm = ref(blankMenu())
  const visibleSaving = ref('')
  function blankMenu() { return { id: '', parentId: undefined, name: '', icon: undefined, path: '', sort: 0, renderAs: 'sidebar' } }
  function openMenuCreate() { menuForm.value = blankMenu(); menuModal.value = true }
  function openMenuEdit(r) {
    menuForm.value = {
      id: r.id, parentId: r.parentId || undefined, name: r.name || '', icon: r.icon || undefined,
      path: r.path || '', sort: r.sortOrder ?? 0, renderAs: r.renderAs || 'sidebar'
    }
    menuModal.value = true
  }
  const parentTreeData = computed(() => {
    const tree = buildTree(menus.value)
    if (!menuForm.value.id) return tree
    const strip = list => (list || [])
      .filter(n => n.id !== menuForm.value.id)
      .map(n => ({ ...n, children: strip(n.children) }))
    return strip(tree)
  })
  async function saveMenu() {
    const f = menuForm.value
    if (!String(f.name || '').trim()) { message.warning('请填写菜单名称'); return }
    saving.value = true
    try {
      const body = {
        parentId: f.parentId || '', name: f.name, icon: f.icon || '', path: f.path || '',
        sortOrder: f.sort, renderAs: f.renderAs || 'sidebar'
      }
      const r = f.id ? await updateMenu(f.id, body) : await createMenu(body)
      if (r && r.success === false) throw new Error(r.msg || '保存失败')
      message.success('已保存')
      menuModal.value = false
      await loadMenus(true)
      await loadOverview()
    } catch (e) { message.error(e.message || '保存失败') } finally { saving.value = false }
  }

  /** 隐藏父级会影响子级：Tab 失去宿主、其余子级升到顶级——先讲清再执行 */
  async function toggleMenuVisible(record, on) {
    const kids = menus.value.filter(m => m.parentId === record.id && m.visible !== 0)
    if (!on && kids.length) {
      const tabKids = kids.filter(c => (c.renderAs || 'sidebar') === 'tab')
      const rest = kids.filter(c => (c.renderAs || 'sidebar') !== 'tab')
      const lines = []
      if (tabKids.length) lines.push(`${tabKids.map(c => c.name).join('、')}（${tabKids.length} 个页内 Tab）会失去宿主，打开该页面将没有可用页签`)
      if (rest.length) lines.push(`${rest.map(c => c.name).join('、')} 会升到侧栏顶级继续显示`)
      Modal.confirm({
        title: `隐藏「${record.name}」？`,
        content: lines.join('；') + '。',
        okText: '隐藏', cancelText: '取消',
        onOk: () => applyMenuVisible(record, false)
      })
      return
    }
    await applyMenuVisible(record, on)
  }
  async function applyMenuVisible(record, on) {
    visibleSaving.value = record.id
    try {
      const r = await updateMenu(record.id, { visible: on ? 1 : 0 })
      if (r && r.success === false) throw new Error(r.msg || '操作失败')
      const src = menus.value.find(m => m.id === record.id)
      if (src) src.visible = on ? 1 : 0
      loadOverview()
    } catch (e) {
      message.error(e.message || '操作失败')
      await loadMenus(true)
    } finally { visibleSaving.value = '' }
  }
  async function delMenu(id) {
    try {
      const r = await deleteMenu(id)
      if (r && r.success === false) throw new Error(r.msg || '删除失败')
      message.success('已删除')
      await loadMenus(true)
      await loadOverview()
    } catch (e) { message.error(e.message || '删除失败') }
  }

  return {
    menusLoading, menuRoles, menuRolesFailed, menuKeyword, menuRenderFilter, menuExpanded, MENU_FILTERS,
    loadMenus, loadMenuRoles, menuRows, toggleAllMenus,
    dragId, onDragStart, dropOn,
    menuModal, saving, menuForm, visibleSaving, openMenuCreate, openMenuEdit, parentTreeData,
    saveMenu, toggleMenuVisible, delMenu
  }
}
