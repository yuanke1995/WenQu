// @ts-check
// 权限管理页「接口治理」域（从 PermissionsPage.vue 抽出）：接口清单、治理判定与筛选、
// 授权点反查、分页、批量归属菜单、增删改。
//
// 抽出理由：约 300 行，只关心「接口有没有标注授权点、挂没挂菜单」；
// 与角色增删改、菜单树拖拽无关（菜单树从 usePermissionsMenus 传入）。

import { ref, computed, watch } from 'vue'
import { message } from 'ant-design-vue'
import { listApis, createApi, updateApi, deleteApi, getPermissionRoles, getPermissionCatalog } from '../../api'
import { permissionTitle } from '../../utils/permissions'
import { buildTree } from './permissionsMeta'

/**
 * @param {object} deps
 * @param {any} deps.menus 菜单清单 ref（所属菜单名/选择树）
 * @param {any} deps.loadMenus 菜单加载（治理要用菜单名）
 * @param {any} deps.loadOverview 概览重载
 */
/**
 * 筛选与治理判定（从 usePermissionsApis 再拆）：只读，不写任何清单。
 * @param {object} deps
 * @param {any} deps.apis 接口清单 ref
 * @param {any} deps.catalog 授权点目录 ref
 * @param {any} deps.permRoles 授权点 → 角色 ref
 * @param {any} deps.permRolesReady 反查是否就绪
 */
function createApiFilters({ apis, catalog, permRoles, permRolesReady }) {
  const apiKeyword = ref('')
  const apiModule = ref('')
  const apiStatus = ref('all')
  const apiPage = ref(1)
  const apiPageSize = 30
  const selectedApiIds = ref([])

  const moduleOptions = computed(() => {
    const set = new Set(apis.value.map(a => a.module).filter(Boolean))
    return [...set].sort((a, b) => a.localeCompare(b, 'zh'))
  })
  const moduleCount = m => apis.value.filter(a => (a.module || '') === m).length
  const moduleSelectOptions = computed(() => [
    { label: `全部模块（${apis.value.length}）`, value: '' },
    ...moduleOptions.value.map(m => ({ label: `${m}（${moduleCount(m)}）`, value: m }))
  ])

  /** 治理判定：未标注（无授权点）/ 未授权（授权点没有角色）/ 未挂菜单，三者任一即「待治理」 */
  const isUnlabeled = a => !a.permissionCode
  const isUnauthorized = a => !!a.permissionCode && permRolesReady.value && !rolesOfPerm(a.permissionCode).length
  const isUnbound = a => !(a.menuIds || []).length
  const hasProblem = a => isUnlabeled(a) || isUnauthorized(a) || isUnbound(a)

  /** 每行只给一个结论，多个问题用 +N 与 tooltip 补充，避免表格里堆满彩色胶囊 */
  function governanceOf(record) {
    const issues = []
    if (!record.permissionCode) {
      issues.push({ label: '未标注', tone: 'warn', tip: '没有绑定授权点，登录用户即可调用' })
    } else if (isUnauthorized(record)) {
      issues.push({ label: '未授权', tone: 'err', tip: '授权点尚未授予任何角色' })
    }
    if (!(record.menuIds || []).length) {
      issues.push({ label: '未挂菜单', tone: 'warn', tip: '未归属任何菜单，无法按业务定位' })
    }
    if (!issues.length) return { label: '已治理', tone: 'muted', tip: '已绑定授权点与菜单', more: 0 }
    return { ...issues[0], tip: issues.map(i => i.label).join(' · '), more: issues.length - 1 }
  }

  const statusFiltered = computed(() => {
    const k = apiKeyword.value.trim().toLowerCase()
    return apis.value.filter(a => {
      if (apiModule.value && (a.module || '') !== apiModule.value) return false
      if (apiStatus.value === 'problem' && !hasProblem(a)) return false
      if (apiStatus.value === 'unauthorized' && !(isUnlabeled(a) || isUnauthorized(a))) return false
      if (apiStatus.value === 'unbound' && !isUnbound(a)) return false
      if (apiStatus.value === 'manual' && a.builtin === 1) return false
      if (k) {
        const title = a.permissionCode ? permTitle(a.permissionCode) : ''
        const hay = `${a.path || ''} ${a.name || ''} ${a.permissionCode || ''} ${title}`.toLowerCase()
        if (!hay.includes(k)) return false
      }
      return true
    })
  })
  const filteredApis = computed(() => statusFiltered.value)
  const apiPageCount = computed(() => Math.max(1, Math.ceil(filteredApis.value.length / apiPageSize)))
  const pagedApis = computed(() => filteredApis.value.slice((apiPage.value - 1) * apiPageSize, apiPage.value * apiPageSize))

  const API_STATUS = computed(() => [
    { key: 'all', label: '全部', count: () => apis.value.length },
    { key: 'problem', label: '待治理', count: () => apis.value.filter(hasProblem).length },
    {
      key: 'unauthorized', label: '未授权',
      count: () => (permRolesReady.value ? apis.value.filter(a => isUnlabeled(a) || isUnauthorized(a)).length : '—')
    },
    { key: 'unbound', label: '未挂菜单', count: () => apis.value.filter(isUnbound).length },
    { key: 'manual', label: '手工登记', count: () => apis.value.filter(a => a.builtin !== 1).length }
  ])

  watch([apiKeyword, apiModule, apiStatus], () => { apiPage.value = 1 })

  function permTitle(code) {
    const item = catalog.value.find(p => p.code === code) || { code }
    return permissionTitle(item)
  }
  const rolesOfPerm = code => (permRoles.value || {})[code] || []
  function onSelectApis(keys) { selectedApiIds.value = keys }


  return {
    apiKeyword, apiModule, apiStatus, apiPage, apiPageSize, selectedApiIds,
    moduleOptions, moduleSelectOptions, governanceOf, filteredApis, apiPageCount, pagedApis, API_STATUS,
    permTitle, rolesOfPerm, onSelectApis, isUnlabeled, isUnauthorized, isUnbound, hasProblem
  }
}

export function usePermissionsApis({ menus, loadMenus, loadOverview }) {
  const apis = ref([])
  const catalog = ref([])
  const permRoles = ref({})
  const permRolesFailed = ref(false)
  const permRolesReady = ref(false)
  const apisLoading = ref(false)
  const saving = ref(false)
  let apisLoaded = false
  let catalogLoaded = false

  async function loadApis(force = false) {
    if (apisLoaded && !force) return
    apisLoading.value = true
    try {
      const r = await listApis()
      apis.value = (r && r.data) || []
      apisLoaded = true
    } catch (e) { message.error(e.message || '接口加载失败') } finally { apisLoading.value = false }
    loadPermRoles()
    loadMenus()
    loadCatalog()
  }
  async function loadCatalog(force = false) {
    if (catalogLoaded && !force) return
    try {
      const r = await getPermissionCatalog()
      catalog.value = (r && r.data) || []
      catalogLoaded = true
    } catch (e) { /* 目录失败时编辑器按编码展示 */ }
  }
  async function loadPermRoles() {
    try {
      const r = await getPermissionRoles()
      if (r && r.success === false) throw new Error(r.msg || '反查失败')
      permRoles.value = (r && r.data) || {}
      permRolesFailed.value = false
      permRolesReady.value = true
    } catch (e) {
      permRolesFailed.value = true
      permRolesReady.value = false
    }
  }

  const filters = createApiFilters({ apis, catalog, permRoles, permRolesReady })
  const {
    apiKeyword, apiModule, apiStatus, apiPage, apiPageSize, selectedApiIds,
    moduleOptions, moduleSelectOptions, governanceOf, filteredApis, apiPageCount, pagedApis, API_STATUS,
    permTitle, rolesOfPerm, onSelectApis
  } = filters
  const menuNameOf = id => (menus.value.find(m => m.id === id) || {}).name || id

  /* ==================== 接口弹窗 ==================== */
  const apiModal = ref(false)
  const apiForm = ref(blankApi())
  function blankApi() { return { id: '', method: 'GET', path: '', name: '', module: '', menuIds: [], builtin: 0 } }
  function openApiCreate() { apiForm.value = blankApi(); apiModal.value = true }
  function openApiEdit(r) {
    apiForm.value = {
      id: r.id, method: r.method || 'GET', path: r.path || '', name: r.name || '', module: r.module || '',
      menuIds: Array.isArray(r.menuIds) ? [...r.menuIds] : [], builtin: r.builtin || 0
    }
    apiModal.value = true
  }
  const menuSelectTree = computed(() => buildTree(menus.value))
  const apiMenuSelectValue = computed({
    get: () => (apiForm.value.menuIds || []).map(id => ({ value: id, label: menuNameOf(id) })),
    set: v => { apiForm.value.menuIds = (v || []).map(x => (x && typeof x === 'object' ? x.value : x)) }
  })
  async function saveApi() {
    const f = apiForm.value
    if (!String(f.path || '').trim()) { message.warning('请填写接口路径'); return }
    saving.value = true
    try {
      const body = { method: f.method, path: f.path, name: f.name, module: f.module, menuIds: f.menuIds || [] }
      const r = f.id ? await updateApi(f.id, body) : await createApi(body)
      if (r && r.success === false) throw new Error(r.msg || '保存失败')
      message.success('已保存')
      apiModal.value = false
      await loadApis(true)
      await loadOverview()
    } catch (e) { message.error(e.message || '保存失败') } finally { saving.value = false }
  }
  async function delApi(id) {
    try {
      const r = await deleteApi(id)
      if (r && r.success === false) throw new Error(r.msg || '删除失败')
      message.success('已删除')
      await loadApis(true)
      await loadOverview()
    } catch (e) { message.error(e.message || '删除失败') }
  }

  /* ==================== 批量归属菜单 ==================== */
  const batchModal = ref(false)
  const batchSaving = ref(false)
  const batchMenuIds = ref([])
  function openBatchMenu() { batchMenuIds.value = []; batchModal.value = true }
  async function saveBatchMenu() {
    const targets = apis.value.filter(a => selectedApiIds.value.includes(a.id))
    if (!targets.length) { batchModal.value = false; return }
    batchSaving.value = true
    let ok = 0
    const failed = []
    try {
      for (const a of targets) {
        try {
          const r = await updateApi(a.id, {
            method: a.method, path: a.path, name: a.name, module: a.module, menuIds: batchMenuIds.value
          })
          if (r && r.success === false) throw new Error(r.msg || '失败')
          ok++
        } catch (e) { failed.push(a.path) }
      }
      if (failed.length) message.warning(`已更新 ${ok} 个，失败 ${failed.length} 个：${failed.slice(0, 3).join('、')}`)
      else message.success(`已更新 ${ok} 个接口的所属菜单`)
      batchModal.value = false
      selectedApiIds.value = []
      await loadApis(true)
    } finally { batchSaving.value = false }
  }

  return {
    apis, catalog, permRoles, permRolesFailed, permRolesReady, apisLoading, saving,
    loadApis, loadCatalog, loadPermRoles,
    apiKeyword, apiModule, apiStatus, apiPage, apiPageSize, selectedApiIds,
    moduleOptions, moduleSelectOptions, governanceOf, filteredApis, apiPageCount, pagedApis, API_STATUS,
    permTitle, rolesOfPerm, menuNameOf, onSelectApis,
    apiModal, apiForm, openApiCreate, openApiEdit, menuSelectTree, apiMenuSelectValue, saveApi, delApi,
    batchModal, batchSaving, batchMenuIds, openBatchMenu, saveBatchMenu
  }
}
