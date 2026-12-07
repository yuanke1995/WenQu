// @ts-check
// MCP 面板的展示口径（从 McpPanel.vue 抽出）：连接状态文案与色点、错误原文 → 人话原因 + 排查建议、
// 传输类型推断、JSON 导入的条目校验。
//
// 抽出理由：错误映射表是「排障体验」的核心资产（每条都对应一类真实故障），
// 与列表渲染、表单、批量操作都无关；单独成文件便于补新故障类型。

/** 失败态只在状态行留结论，原因放到展开区（状态行不再被 Java 原文截断） */
export const stateText = s => {
  if (!s.enabled) return '已停用'
  if (s.connected) return `已连接 · ${s.toolCount || 0} 个工具`
  const st = s.state || ''
  if (st === 'connecting') return '连接中…'
  if (st.startsWith('failed:')) return '连接失败'
  return '未连接'
}

export const stateCls = s =>
  (!s.enabled ? 'muted' : (s.connected ? 'ok' : (s.state === 'connecting' ? 'pending' : 'bad')))

export const isFailed = s => String(s.state || '').startsWith('failed:')

export const expandable = s => s.connected || isFailed(s)

/** 错误原文 → 人话原因 + 排查建议；没命中映射表就把原文截 120 字原样展示 */
const ERROR_MAP = [
  { keys: ['header parser', 'client failed to initialize'], reason: '远端返回的不是有效的 MCP 响应——地址可能不对，或被网关/代理拦截', tips: ['确认地址是 MCP 端点本体（streamable 默认路径 /mcp）', '如经过网关，确认它没有改写响应体或返回 HTML 错误页'] },
  { keys: ['timeout', 'timeoutexception'], reason: '连接超时——网络不通或远端没有响应', tips: ['检查网络可达性，稍后用「测试连接」复测', '远端服务可能正忙，稍等再试'] },
  { keys: ['closedchannel', 'connection closed', '连接已断开'], reason: '连接被远端关闭——服务可能已重启或空闲超时', tips: ['点「重连」重新建立连接；仍失败时确认远端服务在运行', '检查远端是否限制了并发连接或空闲时长'] },
  { keys: ['terminated the handshake', 'ssl', 'certificate'], reason: 'TLS 握手被终止——https 证书或端口不对', tips: ['确认该地址是否应使用 http', '检查证书是否过期或不被信任'] },
  { keys: ['401', '403', 'unauthorized'], reason: '鉴权未通过——检查认证请求头', tips: ['在「编辑 → 认证与请求头」补全或更新凭据', '确认密钥没有过期'] },
  { keys: ['404'], reason: '端点不存在——检查地址路径', tips: ['streamable 默认 /mcp，SSE 默认 /sse', '确认地址里没有多余的路径'] },
  { keys: ['connection refused'], reason: '拒绝连接——服务未启动或端口不对', tips: ['确认服务已启动、端口与地址一致', '检查防火墙是否放行'] },
  { keys: ['unknownhost'], reason: '域名无法解析', tips: ['检查域名拼写与 DNS', '确认当前网络能访问外网'] }
]

export const failInfo = s => {
  const raw = String(s.state || '').replace(/^failed:/, '').trim()
  const low = raw.toLowerCase()
  const hit = ERROR_MAP.find(x => x.keys.some(k => low.includes(k)))
  return {
    raw,
    reason: hit ? hit.reason : (raw ? (raw.length > 120 ? raw.slice(0, 120) + '…' : raw) : '连接失败，原因未知'),
    tips: hit ? hit.tips : ['检查服务地址、端口与网络连通性', '确认远端服务已启动且返回 MCP 协议响应']
  }
}

/** 地址后缀推断传输类型（/sse → sse，其余 streamable） */
export const inferType = url => (String(url || '').trim().toLowerCase().endsWith('/sse') ? 'sse' : 'streamable')

/** JSON 导入时按配置里的 type / url 推断传输类型 */
export const guessType = (cfg, url) => {
  const t = String((cfg && cfg.type) || '').trim().toLowerCase()
  if (t === 'sse') return 'sse'
  if (t) return 'streamable' // http / streamable / streamable-http 统一按 streamable
  try {
    const path = new URL(url).pathname.replace(/\/+$/, '')
    return /\/sse$/i.test(path) ? 'sse' : 'streamable'
  } catch (e) { return 'streamable' }
}

export const MAX_MCP_SERVERS = 10
