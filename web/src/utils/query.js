// @ts-check
/** 把查询参数拼到路径上：统一编码，过滤 undefined/null/空串，已有 ? 时自动用 &。 */
export function withQuery (path, params) {
  const entries = Object.entries(params || {}).filter(([, v]) => v !== undefined && v !== null && v !== '')
  if (!entries.length) return path
  const qs = entries.map(([k, v]) => encodeURIComponent(k) + '=' + encodeURIComponent(String(v))).join('&')
  return path + (path.includes('?') ? '&' : '?') + qs
}
