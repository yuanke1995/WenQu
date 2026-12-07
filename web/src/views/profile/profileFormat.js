// @ts-check
// 个人设置页的纯函数与常量（从 ProfilePage.vue 抽出）：体积/时间格式化、
// Web Push 每种失败原因的「下一步该点什么」文案。
//
// 抽出理由：约 60 行、零响应式状态——这些文案与格式化口径被通知面板、记忆面板、
// 分享面板共用，散在页面里改一处就会漏一处。

export const fmtSize = n => {
  const v = Number(n) || 0
  if (v < 1024) return v + ' B'
  if (v < 1024 * 1024) return (v / 1024).toFixed(1) + ' KB'
  return (v / 1024 / 1024).toFixed(1) + ' MB'
}

export const fmtTime = v => {
  if (!v) return ''
  const d = new Date(v)
  if (Number.isNaN(d.getTime())) return ''
  const p = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

/** 状态徽标上的一行短话 */
export const REASON_HINT = {
  loading: '正在确认这台设备能不能收…',
  unsupported: '这个浏览器不支持',
  insecure: '当前地址不是安全连接',
  'needs-install': '需先装到主屏幕',
  'not-configured': '平台未配置密钥',
  disabled: '平台总闸未开',
  denied: '浏览器已拒绝本站通知',
  ok: '可以开启'
}

/** 副文案：四条失败路径的动作完全不同（找管理员 / 换 https / 装主屏幕 / 改站点设置），
 *  混成一句「不支持推送」就是把人往错方向支使 */
export const REASON_WHY = {
  loading: '',
  unsupported: '换较新的浏览器（Chrome / Edge / Safari 16.4 以上）再试；无痕/隐私窗口里也开不了。',
  insecure: '浏览器只允许 https 地址或本机地址订阅推送。现在如果是 http 直连 IP，请改用 https 地址访问本站再回来。',
  'needs-install': 'iPhone / iPad 上 Safari 标签页不支持推送：请先在会话面板底部点「安装到桌面」，再从桌面图标打开本站，然后回到这里开启。',
  'not-configured': '需要管理员先生成一对 VAPID 密钥、配进服务器环境变量（AI_VAPID_PUBLIC_KEY / AI_VAPID_PRIVATE_KEY）并重启。多副本必须同一对。',
  disabled: '需要管理员在「系统设置 → 定时任务 → 站内通知」里打开「推送到浏览器（Web Push）」。',
  denied: '浏览器记住了「不允许」。点地址栏左侧的站点信息图标 → 网站设置 → 通知 → 改成「允许」，再回来点一次。',
  ok: '点「允许通知」后浏览器会弹一次授权框；这台设备之后就能在后台或锁屏时收到通知。手机端要收到，还需要浏览器在后台活着（装到桌面更稳）。'
}

/** 通知分组的折叠态（localStorage，「完成」默认收起） */
export const NOTIF_COLLAPSE_KEY = 'notif.collapsedGroups'
export const loadCollapsedGroups = () => {
  try {
    const raw = localStorage.getItem(NOTIF_COLLAPSE_KEY)
    if (raw) {
      const v = JSON.parse(raw)
      if (v && typeof v === 'object' && !Array.isArray(v)) return v
    }
  } catch { /* 本地状态坏了按默认收起 */ }
  return { done: true }
}
