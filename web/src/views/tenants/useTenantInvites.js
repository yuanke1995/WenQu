// @ts-check
// 租户与开通页「开通邀请 + 开通设置」域（从 TenantsPage.vue 抽出）：
// 平台预批准邀请（客户凭链接自开通，不进审批队列）与域名白名单自动开通。
//
// 抽出理由：约 110 行，两件事都是「放行条件」，与租户清单、审批工作台无关。

import { ref, reactive } from 'vue'
import { message } from 'ant-design-vue'
import {
  getTenantAutoApprove, saveTenantAutoApprove,
  listTenantOpenInvites, createTenantOpenInvite, revokeTenantOpenInvite
} from '../../api'

/**
 * @param {object} deps
 * @param {any} deps.superadmin 是否平台超管
 */
export function useTenantInvites({ superadmin }) {
  /* ==================== 开通邀请 ==================== */
  const inviteForm = reactive({ orgName: '', desiredId: '', contactName: '', contactEmail: '', note: '', expireDays: 7 })
  const inviteBusy = ref(false)
  const inviteResult = ref(/** @type {any} */ (null))
  const openInvites = ref([])

  async function loadInvites() {
    if (!superadmin) return
    try {
      const r = await listTenantOpenInvites()
      if (r.success) openInvites.value = r.data || []
    } catch (e) { /* 非阻断 */ }
  }
  async function submitInvite() {
    if (!inviteForm.contactEmail.trim()) { message.error('要填限定联系邮箱'); return }
    inviteBusy.value = true
    try {
      const r = await createTenantOpenInvite({ ...inviteForm, contactEmail: inviteForm.contactEmail.trim() })
      if (!r.success) { message.error(r.msg || '生成失败'); return }
      inviteResult.value = { ...r.data, link: window.location.origin + r.data.path }
      Object.assign(inviteForm, { orgName: '', desiredId: '', contactName: '', contactEmail: '', note: '', expireDays: 7 })
      await loadInvites()
    } catch (e) { message.error(e.message || '生成失败') }
    finally { inviteBusy.value = false }
  }
  async function doRevokeInvite(row) {
    try {
      const r = await revokeTenantOpenInvite(row.id)
      if (!r.success) { message.error(r.msg || '撤销失败'); return }
      message.success('已撤销')
      await loadInvites()
    } catch (e) { message.error(e.message || '撤销失败') }
  }

  /* ==================== 开通设置 ==================== */
  const autoForm = reactive({ enabled: false, domains: '' })
  const autoBusy = ref(false)
  async function loadAuto() {
    if (!superadmin) return
    try {
      const r = await getTenantAutoApprove()
      if (r.success && r.data) Object.assign(autoForm, { enabled: !!r.data.enabled, domains: r.data.domains || '' })
    } catch (e) { /* 非阻断 */ }
  }
  async function saveAuto() {
    autoBusy.value = true
    try {
      const r = await saveTenantAutoApprove({ enabled: autoForm.enabled, domains: autoForm.domains.trim() })
      if (!r.success) { message.error(r.msg || '保存失败'); return }
      message.success('已保存')
    } catch (e) { message.error(e.message || '保存失败') }
    finally { autoBusy.value = false }
  }

  return {
    inviteForm, inviteBusy, inviteResult, openInvites, loadInvites, submitInvite, doRevokeInvite,
    autoForm, autoBusy, loadAuto, saveAuto
  }
}
