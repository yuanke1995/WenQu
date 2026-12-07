// @ts-check
// 租户与开通页「开通申请」域（从 TenantsPage.vue 抽出）：申请队列、审批（批准/驳回）、
// 交付凭据（复制/下载/重发/重置口令）。
//
// 抽出理由：约 250 行，只关心「一家客户想开通、平台怎么审、审完怎么交付」；
// 与租户清单本身、开通邀请、开通设置无关。

import { ref, reactive, computed } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  listTenantRequests, approveTenantRequest, rejectTenantRequest, deliverTenantRequest, checkTenantId
} from '../../api'
import { writeClipboard } from '../../utils/clipboard'
import { downloadBlob } from '../../utils/download'

const ID_RE = /^[a-z0-9][a-z0-9_-]{1,31}$/

/**
 * @param {object} deps
 * @param {any} deps.superadmin 是否平台超管
 * @param {any} deps.saving 全局保存态
 * @param {any} deps.load 租户清单重载（批准后要出现新租户）
 */
/**
 * 交付凭据（从 useTenantRequests 再拆）：地址拼接、复制、下载、重发、重置口令。
 * @param {object} deps
 * @param {any} deps.loadRequests 申请队列重载
 */
function createDelivery({ loadRequests }) {
  const deliveryOpen = ref(false)
  const delivery = ref(/** @type {any} */ ({}))
  const deliveryBusy = ref(false)
  const loginUrl = computed(() => {
    const base = window.location.origin
    return base + '/login' + (delivery.value.tenantId ? '?tenant=' + delivery.value.tenantId : '')
  })
  const deliveryText = computed(() => [
    '工作区地址：' + loginUrl.value,
    '租户标识：' + (delivery.value.tenantId || ''),
    '管理员账号：' + (delivery.value.adminUid || ''),
    delivery.value.password ? '初始口令：' + delivery.value.password : '',
    '首次登录后请立刻修改密码。'
  ].filter(Boolean).join('\n'))


  async function resendDelivery(req) {
    if (!req || !req.id) return
    deliveryBusy.value = true
    try {
      const r = await deliverTenantRequest(req.id, false)
      if (!r.success) { message.error(r.msg || '操作失败'); return }
      delivery.value = { ...delivery.value, ...r.data, requestId: req.id }
      if (!deliveryOpen.value) { deliveryOpen.value = true } else { message.success(r.data.emailSent ? '已重发邮件' : '邮件未发出，请手动交付') }
      await loadRequests()
    } catch (e) { message.error(e.message || '操作失败') }
    finally { deliveryBusy.value = false }
  }

  function resetDelivery(req) {
    if (!req || !req.id) return
    Modal.confirm({
      title: '重置首位管理员口令？',
      content: '旧口令会立即失效，新口令只显示这一次并发送到申请人邮箱。',
      okText: '重置并发送', okButtonProps: { danger: true }, cancelText: '取消',
      onOk: async () => {
        deliveryBusy.value = true
        try {
          const r = await deliverTenantRequest(req.id, true)
          if (!r.success) { message.error(r.msg || '操作失败'); return }
          delivery.value = { ...delivery.value, ...r.data, requestId: req.id }
          deliveryOpen.value = true
          message.success(r.data.emailSent ? '已重置并发送' : '已重置，但邮件未发出')
          await loadRequests()
        } catch (e) { message.error(e.message || '操作失败') }
        finally { deliveryBusy.value = false }
      }
    })
  }

  function copyText(text) {
    const s = String(text || '')
    if (!s) return
    writeClipboard(s).then(ok => {
      if (ok) message.success('已复制'); else message.error('复制失败，请手动选择')
    })
  }
  function downloadDelivery() {
    downloadBlob(deliveryText.value, '工作区凭据-' + (delivery.value.tenantId || 'tenant') + '.txt')
  }

  return { deliveryOpen, delivery, deliveryBusy, loginUrl, deliveryText, resendDelivery, resetDelivery, copyText, downloadDelivery }
}

export function useTenantRequests({ superadmin, saving, load }) {
  const reqLoading = ref(false)
  const requests = ref([])
  const reqFilter = ref('pending')
  const activeRequest = ref(/** @type {any} */ (null))

  const filteredRequests = computed(() => {
    if (reqFilter.value === 'all') return requests.value
    return requests.value.filter(r => r.status === reqFilter.value)
  })
  const pendingCount = computed(() => requests.value.filter(r => r.status === 'pending').length)

  async function loadRequests() {
    if (!superadmin) return
    reqLoading.value = true
    try {
      const r = await listTenantRequests()
      if (r.success) {
        requests.value = r.data || []
        if (!activeRequest.value || !requests.value.some(x => x.id === activeRequest.value.id)) {
          activeRequest.value = filteredRequests.value[0] || requests.value[0] || null
        }
      } else message.error(r.msg || '开通申请加载失败')
    } catch (e) { message.error(e.message || '开通申请加载失败') }
    finally { reqLoading.value = false }
  }
  // 切筛选后若当前选中项不在新列表里，自动落到第一条
  const syncActive = () => {
    const list = filteredRequests.value
    if (list.length && (!activeRequest.value || !list.some(x => x.id === activeRequest.value.id))) {
      activeRequest.value = list[0]
    }
  }

  /* ==================== 批准 ==================== */
  const approveOpen = ref(false)
  const approving = ref(/** @type {any} */ ({}))
  const approveForm = reactive({ tenantId: '' })
  const approveIdState = ref('')
  const approveIdHint = ref('')
  let approveTimer = null

  function openApprove(r) {
    approving.value = r
    approveForm.tenantId = r.desiredId || ''
    approveIdState.value = ''
    approveIdHint.value = ''
    approveOpen.value = true
  }
  function onApproveIdInput() {
    approveIdState.value = ''
    clearTimeout(approveTimer)
    const v = approveForm.tenantId.trim()
    if (!v) return
    if (!ID_RE.test(v)) { approveIdState.value = 'invalid'; approveIdHint.value = '格式不对'; return }
    approveTimer = setTimeout(checkApproveId, 400)
  }
  async function checkApproveId() {
    const v = approveForm.tenantId.trim().toLowerCase()
    if (!v) return
    if (!ID_RE.test(v)) { approveIdState.value = 'invalid'; approveIdHint.value = '格式不对'; return }
    approveIdState.value = 'checking'
    try {
      const r = await checkTenantId(v)
      const d = (r && r.data) || {}
      approveIdState.value = d.available ? 'ok' : (d.reason && d.reason.includes('占用') ? 'taken' : 'invalid')
      approveIdHint.value = d.available ? '' : (d.reason || '不可用')
    } catch (e) { approveIdState.value = '' }
  }

  const dl = createDelivery({ loadRequests })
  const {
    deliveryOpen, delivery, deliveryBusy, loginUrl, deliveryText,
    resendDelivery, resetDelivery, copyText, downloadDelivery
  } = dl

  async function submitApprove() {
    const tid = approveForm.tenantId.trim()
    if (!ID_RE.test(tid)) { message.error('租户标识要用 2-32 位小写字母、数字、- 或 _'); return }
    saving.value = true
    try {
      const r = await approveTenantRequest(approving.value.id, tid)
      if (r.success && r.data) {
        approveOpen.value = false
        delivery.value = { ...r.data, requestId: approving.value.id }
        deliveryOpen.value = true
        await Promise.all([load(), loadRequests()])
      } else message.error(r.msg || '批准失败')
    } catch (e) { message.error(e.message || '批准失败') }
    finally { saving.value = false }
  }

  /* ==================== 驳回 ==================== */
  const rejectOpen = ref(false)
  const rejecting = ref(/** @type {any} */ ({}))
  const rejectForm = reactive({ note: '' })
  function openReject(r) {
    rejecting.value = r
    rejectForm.note = ''
    rejectOpen.value = true
  }
  async function submitReject() {
    saving.value = true
    try {
      const r = await rejectTenantRequest(rejecting.value.id, rejectForm.note)
      if (r.success) {
        message.success('已驳回')
        rejectOpen.value = false
        await loadRequests()
        if (activeRequest.value && activeRequest.value.id === rejecting.value.id) {
          activeRequest.value = requests.value.find(x => x.id === rejecting.value.id) || activeRequest.value
        }
      } else message.error(r.msg || '驳回失败')
    } catch (e) { message.error(e.message || '驳回失败') }
    finally { saving.value = false }
  }

  return {
    reqLoading, requests, reqFilter, activeRequest, filteredRequests, pendingCount, loadRequests, syncActive,
    approveOpen, approving, approveForm, approveIdState, approveIdHint, openApprove, onApproveIdInput, checkApproveId, submitApprove,
    deliveryOpen, delivery, deliveryBusy, loginUrl, deliveryText, resendDelivery, resetDelivery, copyText, downloadDelivery,
    rejectOpen, rejecting, rejectForm, openReject, submitReject
  }
}
