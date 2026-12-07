// @ts-check
// 权限管理页「导航与概览」域（从 PermissionsPage.vue 抽出）：视图切换（落 URL）、
// 接入与治理页签（按菜单表动态生成）、概览数字与二级导航计数。
//
// 抽出理由：URL ↔ 视图的双向映射与菜单表驱动的 Tab 是这页最容易错的一块，
// 与角色/菜单/接口三块业务数据无关。

import { ref, computed, onMounted } from 'vue'
import { message } from 'ant-design-vue'
import { getRoleOverview } from '../../api'
import { ensureAuth } from '../../utils/auth'

const tabKeyOf = path => {
  try { return new URLSearchParams(String(path || '').split('?')[1] || '').get('tab') } catch (e) { return null }
}

/**
 * @param {object} deps
 * @param {any} deps.route
 * @param {any} deps.router
 * @param {Record<string, any>} deps.accessComponents 「接入与治理」的 Tab key → 组件
 */
export function usePermissionsNav({ route, router, accessComponents }) {
  const ACCESS_COMPONENTS = accessComponents
  const accessTabs = ref([])
  const activeAccessKey = computed(() => {
    const t = route.query.tab
    if (t && ACCESS_COMPONENTS[t]) return t
    return accessTabs.value.length ? accessTabs.value[0].key : 'identity'
  })
  const activeAccess = computed(() => (activeAccessKey.value ? ACCESS_COMPONENTS[activeAccessKey.value] : null))

  const view = computed({
    get: () => {
      const v = route.query.view
      if (['roles', 'menus', 'apis', 'access'].includes(v)) return v
      const t = route.query.tab
      if (['menus', 'apis', 'roles'].includes(t)) return t
      if (t && ACCESS_COMPONENTS[t]) return 'access'
      return 'roles'
    },
    set: v => {
      const query = v === 'roles' ? {} : { view: v }
      if (v === 'access') query.tab = activeAccessKey.value
      router.replace({ path: '/permissions', query })
    }
  })

  function openAccess(key) {
    router.replace({ path: '/permissions', query: { view: 'access', tab: key } })
  }
  function setView(v) {
    if (v === 'access') { openAccess(activeAccessKey.value); return }
    view.value = v
  }
  function onPick(key) {
    if (key === 'pending') { message.info('空角色可在角色列表用「空角色」筛选；临期授权见成员管理顶部提醒'); return }
    if (key === 'permissions') { setView('roles'); return }
    setView(key)
  }

  onMounted(async () => {
    const info = await ensureAuth()
    const host = (info?.menus || []).find(m => m && m.path === '/permissions')
    const fromMenu = ((host && host.children) || [])
      .filter(c => c && c.renderAs === 'tab')
      .map(c => ({ id: c.id, key: tabKeyOf(c.path), name: c.name }))
      .filter(t => t.key && ACCESS_COMPONENTS[t.key])
    // 菜单表里没有这两条 Tab 时仍给出默认入口：它们是权限域固有的一部分，不该因为少一条菜单记录而消失
    accessTabs.value = fromMenu.length
      ? fromMenu
      : [
          { id: 'default-identity', key: 'identity', name: '认证源' },
          { id: 'default-service', key: 'service', name: '服务账号' }
        ]
  })

  /* ==================== 概览 / 导航计数 ==================== */
  const overview = ref(null)
  const summary = computed(() => (overview.value && overview.value.summary) || {})
  const roleStats = computed(() => (overview.value && overview.value.roles) || [])

  /** 二级导航计数：数据未到时显示「—」而不是 0 */
  const navItems = computed(() => {
    const s = summary.value
    const n = v => (v === undefined || v === null ? null : v)
    return [
      { key: 'roles', label: '角色', count: n(s.roles) },
      { key: 'menus', label: '菜单', count: n(s.menus) },
      { key: 'apis', label: '接口', count: n(s.apis) }
    ]
  })

  async function loadOverview() {
    try {
      const r = await getRoleOverview()
      if (r && r.success !== false) overview.value = r.data || null
    } catch (e) { /* 概览失败保留「—」，不阻塞列表 */ }
  }

  return {
    view, accessTabs, activeAccess, activeAccessKey, setView, openAccess, onPick,
    overview, summary, roleStats, navItems, loadOverview
  }
}
