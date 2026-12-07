// @ts-check
// 个人设置「通知与推送」域（从 ProfilePage.vue 抽出）：系统级推送能力判定与订阅、收哪些类
// （静音清单）、邮件提醒。
//
// 抽出理由：约 260 行，是这一页第二重的一块；与账号、偏好、记忆、分享无关。
// 内部按通道拆三个小工厂：createPush（浏览器订阅）、createMail（邮件提醒）、
// createMutes（静音清单与分组），每个都在 150 行以内。

import { computed, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { notificationPreferences, notificationSavePreferences, updateMyEmail } from '../../api'
import { authUser } from '../../utils/auth'
import {
  NOTIF_BUCKETS, NOTIF_BUCKET_ORDER, emitNotifChanged, notifBucket, notifTypesFor
} from '../../chat/useNotifications'
import {
  pushCapability, refreshPushState, enablePush, disablePush, testPush,
  pushPlatform, pushSubscribedHere
} from '../../utils/webpush'
import { REASON_HINT, REASON_WHY, NOTIF_COLLAPSE_KEY, loadCollapsedGroups } from './profileFormat'

/** 浏览器侧推送：能力判定 → 四条失败路径各自的下一步 */
function createPush() {
  const pushReason = ref('loading')
  const pushCanEnable = ref(false)
  const pushDeviceCount = computed(() => ((pushPlatform.value && pushPlatform.value.devices) || []).length)
  // 状态徽标 + 一行副文案：能干什么、为什么干不了都说在这一行里
  const pushBadge = computed(() => {
    if (pushSubscribedHere.value) return '已开启'
    if (pushReason.value === 'loading') return '确认中…'
    return pushCanEnable.value ? '可开启' : '未开启'
  })
  const pushSubLine = computed(() => {
    if (pushSubscribedHere.value) {
      const n = pushDeviceCount.value
      return n > 1
        ? `这台设备已订阅；名下共 ${n} 台设备，换设备需在那台上各点一次`
        : '这台设备已订阅；换浏览器或换设备需在那台上各点一次'
    }
    return REASON_WHY[pushReason.value] || REASON_HINT[pushReason.value] || ''
  })

  const refreshCap = async () => {
    const c = await pushCapability()
    pushReason.value = c.reason
    pushCanEnable.value = !!c.ok
  }
  async function onEnablePush() {
    const r = await enablePush()
    if (r.ok) message.success('这台设备已开启系统级通知')
    else if (r.reason === 'failed') message.error('订阅失败：' + (r.error || '浏览器拒绝了这次订阅'))
    else { message.warning(REASON_HINT[r.reason] || '现在还不能开启'); await refreshCap() }
  }
  async function onDisablePush() {
    const r = await disablePush()
    if (r.ok) message.success('已取消这台设备的系统级通知')
    else message.error('取消失败：' + (r.error || '未知错误'))
    await refreshCap()
  }
  async function onTestPush() {
    const r = await testPush()
    if (!r.ok) { message.error(r.error || '测试推送失败'); return }
    const sent = (r.results || []).filter(x => x.result === 'sent').length
    if (sent) message.success(`已发出 ${sent} 条，去通知中心/系统通知栏看`)
    else if (!(r.results || []).length) message.warning('没有已订阅的设备：先点「允许通知」')
    else message.error('推送服务没接受（多半是密钥不配对或推送服务打不通），详情看服务端日志')
  }

  return {
    pushReason, pushCanEnable, pushDeviceCount, pushBadge, pushSubLine,
    refreshCap, onEnablePush, onDisablePush, onTestPush
  }
}

/** 邮件提醒：通道是否开 / 本人邮箱 / 已勾选的类型 */
function createMail({ muted, scheduleSave }) {
  const mailEnabled = ref(false)
  const mailEmail = ref('')
  const mailTypes = ref([])
  const mailSaving = ref(false)
  const mailOn = t => mailTypes.value.includes(t)
  // 静音命中后后端既不推站内也不发邮件：静音行与「还没填邮箱」时邮件按钮一律禁用，避免假状态
  const mailLocked = t => muted(t.type) || !mailEmail.value.trim()
  const mailTip = t => muted(t.type)
    ? '这类已静音：站内和邮件都不会发'
    : (mailEmail.value.trim() ? '同时发一封邮件到你的通知邮箱' : '先保存邮箱，邮件才发得出去')
  const mailBadge = computed(() => {
    if (!mailEnabled.value) return '未开启'
    return mailEmail.value.trim() ? '已开启' : '待填邮箱'
  })
  const mailSubLine = computed(() => {
    if (!mailEnabled.value) return '管理员尚未开启邮件通道，站内通知不受影响'
    return mailEmail.value.trim()
      ? '行尾点亮 ✉ 的类型会另发一封邮件'
      : '先保存一个邮箱，勾选的邮件才发得出去'
  })
  const toggleMail = (t, on) => {
    mailTypes.value = on ? [...new Set([...mailTypes.value, t])] : mailTypes.value.filter(x => x !== t)
    scheduleSave()
  }
  async function saveMailEmail() {
    mailSaving.value = true
    try {
      await updateMyEmail(mailEmail.value.trim())
      message.success('邮箱已保存')
    } catch (e) {
      message.error('保存失败：' + (e.message || '请重试'))
    } finally { mailSaving.value = false }
  }

  return {
    mailEnabled, mailEmail, mailTypes, mailSaving, mailOn, mailLocked, mailTip,
    mailBadge, mailSubLine, toggleMail, saveMailEmail
  }
}

/** 静音清单：按身份收敛的类型清单 + 语义桶分组 + 组级全开全关 + 防抖落库 */
function createMutes() {
  const mutedTypes = ref([])
  const onlyMuted = ref(false)
  watch(mutedTypes, list => { if (!list.length) onlyMuted.value = false })

  // 分组折叠（「完成」默认收起）：记在本地，下次进页保持；做完的事不必天天占屏
  const collapsedGroups = ref(loadCollapsedGroups())
  const isCollapsed = k => Boolean(collapsedGroups.value[k])
  const groupOpen = g => onlyMuted.value || !isCollapsed(g.key)
  const toggleGroupCollapse = k => {
    collapsedGroups.value = { ...collapsedGroups.value, [k]: !collapsedGroups.value[k] }
    try { localStorage.setItem(NOTIF_COLLAPSE_KEY, JSON.stringify(collapsedGroups.value)) } catch { /* 存不了就只在本次生效 */ }
  }

  // 类型清单按身份收敛：与后端收件人口径一致（管理员 / 平台级 / 企业面），
  // 普通用户不该对着一排永远收不到的开关做选择。authUser 未就绪时先按普通用户渲染。
  const notifAudience = computed(() => ({
    admin: Boolean(authUser.value && authUser.value.admin),
    superadmin: Boolean(authUser.value && authUser.value.superadmin),
    enterprise: Boolean(authUser.value && authUser.value.profile && authUser.value.profile !== 'standard')
  }))
  const muted = t => mutedTypes.value.includes(t)
  // 按语义桶分组：20+ 个开关平铺读不动，先给「需要你处理 / 异常与失败 / 完成」三组
  const notifGroups = computed(() => {
    const visible = notifTypesFor(notifAudience.value)
    return NOTIF_BUCKET_ORDER
      .map(key => {
        const all = visible.filter(t => notifBucket(t.type) === key)
        return {
          key,
          label: NOTIF_BUCKETS[key].label,
          tone: NOTIF_BUCKETS[key].tone,
          // all=整组（「全开/全关」的落点）；types=本次该渲染的行（只看已静音时只留静音项）
          all,
          types: onlyMuted.value ? all.filter(t => muted(t.type)) : all
        }
      })
      .filter(g => g.types.length)
  })
  const groupMutedCount = g => g.all.filter(t => muted(t.type)).length

  // 勾选即时落库（防抖）：失败回读服务端，界面以后端为准
  const notifySaving = ref(false)
  let notifyTimer = null
  let notifySeq = 0
  function scheduleSave() {
    clearTimeout(notifyTimer)
    notifyTimer = setTimeout(savePrefs, 400)
  }
  let mailRef = null
  async function loadMutes() {
    try {
      const r = await notificationPreferences()
      const d = (r && r.data) || {}
      mutedTypes.value = d.mutedTypes || []
      mailRef.mailTypes.value = d.mailTypes || []
      mailRef.mailEnabled.value = Boolean(d.mailEnabled)
      mailRef.mailEmail.value = d.email || ''
    } catch (e) { message.error('通知偏好读取失败：' + (e.message || '请重试')) }
  }
  async function savePrefs() {
    const seq = ++notifySeq
    notifySaving.value = true
    try {
      await notificationSavePreferences(mutedTypes.value, mailRef.mailTypes.value)
      // 静音变化不影响已收到的通知，但通知中心的筛选计数应与新偏好保持一致
      emitNotifChanged('center')
    } catch (e) {
      message.error('通知偏好保存失败：' + (e.message || '请重试'))
      await loadMutes()
    } finally {
      if (seq === notifySeq) notifySaving.value = false
    }
  }

  const toggleMute = (t, on) => {
    mutedTypes.value = on ? mutedTypes.value.filter(x => x !== t) : [...new Set([...mutedTypes.value, t])]
    scheduleSave()
  }
  // 组级全开/全关：落点是整组（g.all），不受「只看已静音」的显示过滤影响
  const setGroupMuted = (g, mutedFlag) => {
    const ids = g.all.map(t => t.type)
    mutedTypes.value = mutedFlag
      ? [...new Set([...mutedTypes.value, ...ids])]
      : mutedTypes.value.filter(x => !ids.includes(x))
    scheduleSave()
  }
  const receiveAll = () => {
    mutedTypes.value = []
    scheduleSave()
  }

  return {
    mutedTypes, onlyMuted, muted, notifGroups, groupMutedCount,
    collapsedGroups, isCollapsed, groupOpen, toggleGroupCollapse,
    notifySaving, scheduleSave, loadMutes, toggleMute, setGroupMuted, receiveAll,
    bindMail: m => { mailRef = m }
  }
}

/** 通知域装配：静音清单先建（邮件依赖它的 muted），再回填引用 */
export function useProfileNotify() {
  const mutes = createMutes()
  const mail = createMail({ muted: mutes.muted, scheduleSave: mutes.scheduleSave })
  mutes.bindMail(mail)
  const push = createPush()

  async function initNotify() {
    // 通知这一屏的两个数据源都静默拉：静音清单是本页主内容（失败要报），
    // 推送能力只是环境判定（拿不到就当「还不确定」，不打扰）
    await mutes.loadMutes()
    refreshPushState().then(push.refreshCap).catch(() => {})
  }

  return {
    ...push, ...mail, ...mutes,
    initNotify,
    recheckPush: () => refreshPushState().then(push.refreshCap).catch(() => {})
  }
}
