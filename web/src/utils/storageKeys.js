// @ts-check
// 本地存储键名的单一出处：避免各页面各写字符串、改名/清理时漏一处。
export const STORAGE_KEYS = Object.freeze({
  PLAN_UI: 'wenqu_plan_ui',
  ARCHIVED_OPEN: 'app_archived_open',
  SIDEBAR_COLLAPSED: 'app_sidebar',
  PROVIDER_VIEW: 'wenqu.provider.view'
})
