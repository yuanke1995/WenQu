// @ts-check
// 租户与开通页「租户清单」域（从 TenantsPage.vue 抽出）：清单与平台概览、启停、详情抽屉。
//
// 抽出理由：约 380 行，只关心「一家租户本身」；与开通申请审批、开通邀请、开通设置无关。
// 内部再拆三个工厂：清单与详情 / 开通与品牌套餐 / 归档恢复与落点清单。

import { ref, reactive, computed } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  listTenants, createTenant, setTenantStatus, archiveTenant, restoreTenant,
  updateTenantBrand, getTenantOverview, getTenantDetail, updateTenantPlan, checkTenantId,
  getTenantInventory
} from '../../api'
import { planLimitsOf } from './tenantsFormat'

const ID_RE = /^[a-z0-9][a-z0-9_-]{1,31}$/

/** 清单 + 平台概览 + 启停 + 详情抽屉 */
function createTenantList({ superadmin }) {
  const tenants = ref([])
  const loading = ref(false)
  const overview = ref(/** @type {any} */ (null))
  const totalMembers = computed(() => tenants.value.reduce((s, t) => s + (Number(t.members) || 0), 0))

  const detailOpen = ref(false)
  const detail = ref(/** @type {any} */ (null))
  const detailLoading = ref(false)

  async function load() {
    loading.value = true
    try {
      const r = await listTenants()
      if (r.success) tenants.value = r.data || []
      else message.error(r.msg || '租户清单加载失败')
    } catch (e) { message.error(e.message || '租户清单加载失败') }
    finally { loading.value = false }
    if (superadmin) {
      try {
        const o = await getTenantOverview()
        if (o.success) overview.value = o.data || null
      } catch (e) { /* 概览失败不阻断清单 */ }
    }
  }

  async function openDetail(t) {
    detailOpen.value = true
    detailLoading.value = true
    detail.value = null
    try {
      const r = await getTenantDetail(t.id)
      if (r.success) detail.value = r.data || null
      else message.error(r.msg || '租户详情加载失败')
    } catch (e) { message.error(e.message || '租户详情加载失败') }
    finally { detailLoading.value = false }
  }

  function refreshAfterChange(id) {
    load()
    if (detailOpen.value && detail.value && detail.value.id === id) openDetail({ id })
  }

  async function onToggleTenant(t, v) {
    if (!v) {
      Modal.confirm({
        title: '停用「' + t.name + '」？',
        content: '该租户成员将无法登录，数据与配额全部保留，可随时重新启用。',
        okText: '停用', okButtonProps: { danger: true }, cancelText: '取消',
        onOk: async () => {
          const r = await setTenantStatus(t.id, false)
          if (!r.success) { message.error(r.msg || '操作失败'); return }
          message.success('已停用')
          refreshAfterChange(t.id)
        }
      })
      return
    }
    try {
      const r = await setTenantStatus(t.id, true)
      if (r.success) { message.success('已启用'); refreshAfterChange(t.id) }
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
  }

  return {
    tenants, loading, overview, totalMembers, load, onToggleTenant,
    detailOpen, detail, detailLoading, openDetail
  }
}

/** 直开租户 + 品牌 + 套餐 */
function createTenantEdit({ saving, load, detailOpen, detail, openDetail }) {
  const createOpen = ref(false)
  const createForm = reactive({ id: '', name: '', contact: '', note: '', plan: 'standard', domain: '' })
  const createIdState = ref('')
  const createIdHint = ref('')
  let createTimer = null

  function openCreate() {
    Object.assign(createForm, { id: '', name: '', contact: '', note: '', plan: 'standard', domain: '' })
    createIdState.value = ''
    createIdHint.value = ''
    createOpen.value = true
  }
  function onCreateIdInput() {
    createIdState.value = ''
    clearTimeout(createTimer)
    const v = createForm.id.trim()
    if (!v) return
    if (!ID_RE.test(v)) { createIdState.value = 'invalid'; createIdHint.value = '格式不对'; return }
    createTimer = setTimeout(checkCreateId, 400)
  }
  async function checkCreateId() {
    const v = createForm.id.trim().toLowerCase()
    if (!v) return
    if (!ID_RE.test(v)) { createIdState.value = 'invalid'; createIdHint.value = '格式不对'; return }
    createIdState.value = 'checking'
    try {
      const r = await checkTenantId(v)
      const d = (r && r.data) || {}
      createIdState.value = d.available ? 'ok' : (d.reason && d.reason.includes('占用') ? 'taken' : 'invalid')
      createIdHint.value = d.available ? '' : (d.reason || '不可用')
    } catch (e) { createIdState.value = '' }
  }
  async function submitCreate() {
    const f = createForm
    if (!ID_RE.test(f.id.trim())) { message.error('租户标识要用 2-32 位小写字母、数字、- 或 _'); return }
    if (!f.name.trim()) { message.error('要给租户起个显示名'); return }
    saving.value = true
    try {
      const r = await createTenant({
        id: f.id.trim(), name: f.name.trim(), contact: f.contact, note: f.note,
        plan: f.plan, domain: f.domain.trim()
      })
      if (r.success) { message.success('已开通租户'); createOpen.value = false; await load() }
      else message.error(r.msg || '开通失败')
    } catch (e) { message.error(e.message || '开通失败') }
    finally { saving.value = false }
  }

  /* ---------- 品牌 ---------- */
  const brandOpen = ref(false)
  const brandLogoBroken = ref(false)
  const brandForm = reactive({ id: '', brandName: '', brandLogo: '', brandColor: '', loginHint: '' })
  const brandColorSafe = computed(() => (/^#[0-9a-fA-F]{6}$/.test(brandForm.brandColor) ? brandForm.brandColor : '#2e6be6'))
  function openBrand(t) {
    Object.assign(brandForm, {
      id: t.id,
      brandName: t.brandName || '',
      brandLogo: t.brandLogo || '',
      brandColor: t.brandColor || '',
      loginHint: t.loginHint || ''
    })
    brandLogoBroken.value = false
    brandOpen.value = true
  }
  async function saveBrand() {
    const f = brandForm
    const c = (f.brandColor || '').trim()
    if (c && !/^#[0-9a-fA-F]{6}$/.test(c)) { message.error('主色要填 6 位十六进制，如 #1f8a63'); return }
    saving.value = true
    try {
      const r = await updateTenantBrand(f.id, {
        brandName: f.brandName.trim(), brandLogo: f.brandLogo.trim(),
        brandColor: c, loginHint: f.loginHint.trim()
      })
      if (!r.success) { message.error(r.msg || '保存失败'); return }
      message.success('品牌已更新')
      brandOpen.value = false
      await load()
      if (detailOpen.value && detail.value && detail.value.id === f.id) openDetail({ id: f.id })
    } catch (e) { message.error(e.message || '保存失败') }
    finally { saving.value = false }
  }

  /* ---------- 套餐 ---------- */
  const planOpen = ref(false)
  const planForm = reactive({ id: '', plan: 'standard', domain: '' })
  const currentPlanLimit = computed(() => planLimitsOf(planForm.plan))
  function openPlan(t) {
    Object.assign(planForm, { id: t.id, plan: t.plan || 'standard', domain: t.domain || '' })
    planOpen.value = true
  }
  async function savePlan() {
    saving.value = true
    try {
      const r = await updateTenantPlan(planForm.id, planForm.plan, planForm.domain.trim())
      if (!r.success) { message.error(r.msg || '保存失败'); return }
      message.success('套餐已更新')
      planOpen.value = false
      await load()
      if (detailOpen.value && detail.value && detail.value.id === planForm.id) openDetail({ id: planForm.id })
    } catch (e) { message.error(e.message || '保存失败') }
    finally { saving.value = false }
  }

  return {
    createOpen, createForm, createIdState, createIdHint, openCreate, onCreateIdInput, checkCreateId, submitCreate,
    brandOpen, brandLogoBroken, brandForm, brandColorSafe, openBrand, saveBrand,
    planOpen, planForm, currentPlanLimit, openPlan, savePlan
  }
}

/** 归档 / 恢复 / 落点清单 */
function createTenantLifecycle({ saving, load, detailOpen, openDetail }) {
  const archiveOpen = ref(false)
  const archiveTarget = ref(/** @type {any} */ (null))
  const archiveConfirm = ref('')
  function openArchive(t) {
    archiveTarget.value = t
    archiveConfirm.value = ''
    archiveOpen.value = true
  }
  async function doArchive() {
    const t = archiveTarget.value
    if (!t || archiveConfirm.value.trim() !== t.id) return
    saving.value = true
    try {
      const r = await archiveTenant(t.id)
      if (!r.success) { message.error(r.msg || '归档失败'); return }
      message.success('已归档')
      archiveOpen.value = false
      detailOpen.value = false
      await load()
    } catch (e) { message.error(e.message || '归档失败') }
    finally { saving.value = false }
  }
  async function doRestore(t) {
    try {
      const r = await restoreTenant(t.id)
      if (!r.success) { message.error(r.msg || '恢复失败'); return }
      message.success('已恢复')
      await load()
      if (detailOpen.value) openDetail({ id: t.id })
    } catch (e) { message.error(e.message || '恢复失败') }
  }

  const inventoryOpen = ref(false)
  const inventoryTenant = ref(/** @type {any} */ (null))
  const inventory = ref(/** @type {any} */ (null))
  const invLoading = ref(false)
  async function openInventory(t) {
    inventoryTenant.value = t
    inventory.value = null
    inventoryOpen.value = true
    invLoading.value = true
    try {
      const r = await getTenantInventory(t.id)
      if (r.success) inventory.value = r.data || {}
      else { message.error(r.msg || '落点清单加载失败'); inventoryOpen.value = false }
    } catch (e) { message.error(e.message || '落点清单加载失败'); inventoryOpen.value = false }
    finally { invLoading.value = false }
  }

  return {
    archiveOpen, archiveTarget, archiveConfirm, openArchive, doArchive, doRestore,
    inventoryOpen, inventoryTenant, inventory, invLoading, openInventory
  }
}

/**
 * @param {object} deps
 * @param {any} deps.superadmin 是否平台超管
 */
export function useTenantsList({ superadmin }) {
  const saving = ref(false)
  const list = createTenantList({ superadmin })
  const { load, detailOpen, detail, openDetail } = list
  const edit = createTenantEdit({ saving, load, detailOpen, detail, openDetail })
  const lifecycle = createTenantLifecycle({ saving, load, detailOpen, openDetail })
  return { saving, ...list, ...edit, ...lifecycle }
}
