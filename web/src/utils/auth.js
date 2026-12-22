// @ts-check
// ==================== 身份与权限（前端） ====================
// 本地登录 → 持有 JWT（localStorage），请求头 Authorization: Bearer <token>；
// 管理员由后端按「管理员级角色」判定（内置 admin/superadmin 或自定义 admin_flag=1），
// 前端经 /auth/me 回显缓存；/auth/me 同时下发当前角色可见的侧边栏菜单树（menus）。
import { ref } from 'vue'
import { getAuthMe } from '../api'
import { clearAllDrafts } from '../h5/composerDraft'

const TOKEN_KEY = 'ai_token'
let cached = null // { user, username, role, admin, superadmin, menus } | null（会话内缓存，失效后由 ensureAuth 重拉）
// 响应式镜像（ensureAuth 每次刷新都会同步）：供需要「昵称改完侧栏立刻变」的组件读
export const authUser = ref(null)

export const getToken = () => {
  try { return localStorage.getItem(TOKEN_KEY) || '' } catch (e) { return '' }
}
export const isLoggedIn = () => Boolean(getToken())
export const setToken = token => {
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token)
    else localStorage.removeItem(TOKEN_KEY)
  } catch (e) { /* ignore */ }
}
export function clearAuth () {
  setToken('')
  cached = null
  try {
    localStorage.removeItem('ai_role')
    localStorage.removeItem('ai_uid')
  } catch (e) { /* ignore */ }
  // 退出/令牌失效同时清掉本机输入草稿：共享设备上换人登录不该看到上一个人没发出去的话
  clearAllDrafts()
}

/**
 * 当前登录账号（uid）的同步读法：本机「这台电脑」的设备 id 要按账号分开存，
 * 存储层拿不到异步的 /auth/me。ensureAuth 落地时会缓存到 localStorage，冷启动也能读到。
 */
export const uidSync = () => {
  if (cached && cached.user) return cached.user
  try { return localStorage.getItem('ai_uid') || '' } catch (e) { return '' }
}

export const isAdminSync = () => {
  if (cached) return cached.admin
  try { return localStorage.getItem('ai_role') === 'admin' } catch (e) { return false }
}

/** 是否平台级（superadmin）：跨租户动作的入口判据（批准开通申请、跨租户审阅审计） */
export const isSuperadminSync = () => Boolean(cached && cached.superadmin)

/**
 * 当前租户（/auth/me 随身份下发的同一份口径）。
 * 单一真相源：顶栏/侧栏指示与页面判据都读这里，禁止各页自取。
 * 未拉到身份时返回 null（调用方按「不知道」处理，别猜 default）。
 */
export function tenantStateSync () {
  if (!cached) return null
  const id = cached.tenant || 'default'
  return {
    id,
    name: cached.tenantName || id,
    isDefault: id === 'default',
    superadmin: Boolean(cached.superadmin)
  }
}

/** 当前用户可见菜单（会话内缓存；未拉取身份前为 null） */
export const menusSync = () => (cached ? cached.menus : null)

/** 部署档位：standard=个人/小团队（企业面隐藏），enterprise=企业面全开。 */
export const profileSync = () => (cached ? (cached.profile || 'standard') : 'standard')

/** 菜单树里是否包含某路径（路由守卫用：授权菜单页放行） */
export function menuHasPath (path) {
  const menus = menusSync()
  if (!menus || !path) return false
  const walk = list => (list || []).some(m => m.path === path || walk(m.children))
  return walk(menus)
}

// api.js request() 返回整个 ResultJson（success/code/msg/data）——身份在 data 里
const authInfoOf = body => (body && typeof body === 'object' && body.data) || body || {}

const buildAuthCache = info => ({
  user: info.user || '',
  username: info.username || '',
  avatar: info.avatar || '',
  role: info.role || 'user',
  admin: Boolean(info.admin),
  superadmin: Boolean(info.superadmin),
  tenant: info.tenant || 'default',
  tenantName: info.tenantName || info.tenant || 'default',
  profile: info.profile || 'standard',
  menus: Array.isArray(info.menus) ? info.menus : []
})

const emptyAuthCache = () => ({
  user: '',
  username: '',
  role: '',
  admin: false,
  superadmin: false,
  tenant: '',
  tenantName: '',
  profile: 'standard',
  menus: []
})

const persistAuthCache = cache => {
  try {
    localStorage.setItem('ai_role', cache.admin ? 'admin' : 'user')
    if (cache.user) localStorage.setItem('ai_uid', cache.user)
  } catch (e) { /* ignore */ }
}

/** 拉取/复用身份信息（含 admin 角色与菜单树）；失败按未登录处理 */
export async function ensureAuth (force = false) {
  if (cached && !force) { authUser.value = cached; return cached }
  try {
    const body = await getAuthMe()
    cached = buildAuthCache(authInfoOf(body))
    persistAuthCache(cached)
  } catch (e) {
    cached = emptyAuthCache()
  }
  authUser.value = cached
  return cached
}
