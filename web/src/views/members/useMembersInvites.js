// @ts-check
// 成员管理页「邀请与在途」域（从 MembersPage.vue 抽出）：生成一次性邀请链接、在途/失效清单、撤销。
//
// 抽出理由：约 120 行，只关心「邀请链接怎么发、发出去的还有效没」；
// 与成员编辑、部门树无关。

import { ref, reactive, computed } from 'vue'
import { message } from 'ant-design-vue'
import { listTenantInvites, createTenantInvite, revokeTenantInvite } from '../../api'
import { copyText } from '../../utils/clipboard'
import { publicUrl } from '../../utils/publicUrl'

/**
 * @param {object} deps
 * @param {any} deps.roles 角色清单 ref
 * @param {any} deps.departments 部门清单 ref
 * @param {any} deps.loadOverview 概览重载（在途数变了要同步）
 */
export function useMembersInvites({ roles, departments, loadOverview }) {
  const invitesLoading = ref(false)
  const allInvites = ref([])
  const inviteUrl = ref('')
  const inviteForm = reactive({ roleIds: [], deptId: undefined, email: '', maxUses: 1, expireDays: 7 })

  const inviteRoleOptions = computed(() => roles.value.map(r => ({ label: r.name || r.code, value: r.code })))
  const inviteDeptOptions = computed(() => departments.value.map(d => ({ label: d.name, value: d.id })))
  const pendingInvites = computed(() => allInvites.value.filter(r => r.status === 'active'))
  const expiredInvites = computed(() => allInvites.value.filter(r => r.status !== 'active'))

  async function loadInvites() {
    invitesLoading.value = true
    try {
      const r = await listTenantInvites()
      allInvites.value = (r && r.data) || []
    } catch (e) {
      allInvites.value = []
    } finally {
      invitesLoading.value = false
    }
  }
  async function submitInvite() {
    try {
      const body = {
        roleIds: (inviteForm.roleIds || []).join(','),
        deptId: inviteForm.deptId || '',
        email: (inviteForm.email || '').trim(),
        maxUses: inviteForm.maxUses,
        expireDays: inviteForm.expireDays
      }
      const r = await createTenantInvite(body)
      if (!r || !r.success) { message.error((r && r.msg) || '生成失败'); return }
      const path = (r.data && r.data.path) || ''
      inviteUrl.value = path ? publicUrl(path) : ''
      message.success('邀请链接已生成（只显示这一次）')
      loadInvites()
      loadOverview()
    } catch (e) {
      message.error(e.message || '生成失败，请稍后再试')
    }
  }
  async function copyInvite() {
    await copyText(inviteUrl.value, '链接已复制')
  }
  async function revokeInvite(record) {
    try {
      const r = await revokeTenantInvite(record.id)
      if (r && r.success === false) { message.error(r.msg || '撤销失败'); return }
      message.success('已撤销')
      loadInvites()
      loadOverview()
    } catch (e) {
      message.error(e.message || '撤销失败')
    }
  }

  return {
    invitesLoading, allInvites, inviteUrl, inviteForm,
    inviteRoleOptions, inviteDeptOptions, pendingInvites, expiredInvites,
    loadInvites, submitInvite, copyInvite, revokeInvite
  }
}
