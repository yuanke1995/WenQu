// @ts-check
// 本机执行器 / 工作区目录 / 产物 / 定时任务（DSL 之外的项目侧资源）
//
// 从 src/api.js 按资源域拆出（2026-12）：原来 1629 个有效行、567 个导出挤在一个文件里，
// 改一个端点要在五千行里找位置。api.js 保留为汇总出口（export *），调用方无需改动。

import { BASE, authHeaders, request, said, saveBlob } from './http.js'

export const artifactContent = id => request(`/artifact/${encodeURIComponent(id)}/content`)

// 工作区文件的文本原文：预览台里「读字」那一档（Markdown / 代码 / 分隔符表）用。
// 不复用那份签名地址去 fetch：签名 1 小时过期 + 响应带 CSP sandbox，两样都会变成前端要处理的异常，
// 而用户看到的只是「点开是空白」。这一条走登录态，归属按 uid + 工作区 + 相对路径逐条校。
export const projectFileContent = (id, path) =>
  request(`/project/${encodeURIComponent(id)}/file/content?path=${encodeURIComponent(path)}`)

// 保存工作区文件的文本（预览区「编辑」用）：只允许文本类，归属与越界由服务端按 uid + 工作区校验
export const saveProjectFileContent = (id, path, content) =>
  request(`/project/${encodeURIComponent(id)}/file/content`, {
    method: 'PUT', body: JSON.stringify({ path, content })
  })

// 每轮文件改动：取一轮里第 index 个文件的差异 hunk（由本机执行器现算，快照过期回 400 可读错误）。
// index 是消息 changes.files 里的下标，改动卡行上带着。
export const turnChangesDiff = (messageId, index) =>
  request(`/message/${encodeURIComponent(messageId)}/changes/${index}/diff`)

// ==== 本机执行器：授权码配对 / 目录浏览 / 工作区绑定 ====
// 执行器在用户电脑上主动长轮询；配对由执行器发起（终端打印链接+6 位码），这里只做确认与目录浏览
export const listExecutors = () => request('/executor/devices')

/** 确认页：看这个码对应哪台电脑（不确认） */
export const readExecutorPairing = code =>
  request(`/executor/device-code?code=${encodeURIComponent(code || '')}`)

/** 确认页：把这次授权绑定到当前登录账号 */
export const approveExecutorPairing = code =>
  request('/executor/device-code/approve', { method: 'POST', body: JSON.stringify({ code }) })

export const revokeExecutor = id => request(`/executor/device/${encodeURIComponent(id)}`, { method: 'DELETE' })

export const browseExecutor = (executorId, path) =>
  request(`/executor/browse?executorId=${encodeURIComponent(executorId)}&path=${encodeURIComponent(path || '')}`, { timeout: 30000 })

/** 让执行器在它那台电脑上弹系统目录选择框（等用户点，超时给足） */
export const pickExecutorDir = executorId =>
  request('/executor/pick-dir', { method: 'POST', body: JSON.stringify({ executorId }), timeout: 130000 })

/** 让那台电脑用系统文件管理器打开工作区文件夹：path 缺省＝主文件夹，也可给虚拟路径打开某个子目录 */
export const openProjectFolder = (workspaceId, path) =>
  request(`/project/${encodeURIComponent(workspaceId)}/open`
    + (path ? `?path=${encodeURIComponent(path)}` : ''), { method: 'POST' })

export const bindProjectExecutor = (workspaceId, executorId, roots) =>
  request(`/project/${encodeURIComponent(workspaceId)}/executor`, {
    method: 'PUT', body: JSON.stringify({ executorId, roots })
  })

// ==== 本机 OpenSSH 别名（DSH dsh-ssh 同形态）：连接在用户本机执行器上用 ~/.ssh/config，问渠不存凭据 ====
export const listSshAliases = executorId => request(`/executor/ssh-aliases?executorId=${encodeURIComponent(executorId)}`, { timeout: 20000 })

export const browseSshAlias = (executorId, alias, path) => request(`/executor/ssh-alias/browse?executorId=${encodeURIComponent(executorId)}&alias=${encodeURIComponent(alias)}&path=${encodeURIComponent(path || '')}`, { timeout: 30000 })

export const testSshAlias = (executorId, alias) => request('/executor/ssh-alias/test', { method: 'POST', body: JSON.stringify({ executorId, alias }), timeout: 30000 })

// 我的工作区容器（conversation 工作区（快速对话）在前，前端会过滤掉）；首次调用会懒创建 conversation 行
export const listProjects = () => request('/project/list')

// 工作区 = 本机上的一个或多个真实目录；roots[0] 是主目录（cwd 与相对路径基准）
export const createProject = (name, executorId, roots, fromProjectId) =>
  said(request('/project', {
    method: 'POST',
    body: JSON.stringify(fromProjectId ? { name, executorId, roots, fromProjectId } : { name, executorId, roots })
  }), { k: 'spaces' })

// 新建「本机 OpenSSH 别名」工作区：executorId=用户本机执行器，sshAlias=~/.ssh/config 的 Host 名
export const createSshAliasProject = (name, executorId, sshAlias, roots, fromProjectId) =>
  said(request('/project', {
    method: 'POST',
    body: JSON.stringify(fromProjectId
      ? { name, executorId, sshAlias, roots, fromProjectId }
      : { name, executorId, sshAlias, roots })
  }), { k: 'spaces' })

export const bindProjectSshAlias = (workspaceId, executorId, sshAlias, roots) =>
  request(`/project/${encodeURIComponent(workspaceId)}/ssh-alias`, {
    method: 'PUT', body: JSON.stringify({ executorId, sshAlias, roots })
  })

// 删除工作区：只摘归属，其下会话与产物仍然保留；本机目录里的文件一个都不动
export const deleteProject = id =>
  said(request(`/project/${id}`, { method: 'DELETE' }), { k: 'spaces' })

// 工作区详情：名称 / 外观 / 记忆隔离
export const getProject = id => request(`/project/${id}`)

// 工作区级记忆（独立于用户级记忆，存工作区根目录 .wenqu/MEMORY.md，经执行器读写）；与个人记忆互不干扰
export const getWorkspaceMemory = id => request(`/project/${encodeURIComponent(id)}/workspace-memory`)

export const saveWorkspaceMemory = (id, content) =>
  request(`/project/${encodeURIComponent(id)}/workspace-memory`, {
    method: 'PUT', body: JSON.stringify({ content: content || '' })
  })

// 工作区智能体定义（.wenqu/AGENTS.md）：这个工作区用什么人设/约定就写在这里
export const getWorkspaceAgents = id => request(`/project/${encodeURIComponent(id)}/agents-md`)

export const saveWorkspaceAgents = (id, content) =>
  request(`/project/${encodeURIComponent(id)}/agents-md`, {
    method: 'PUT', body: JSON.stringify({ content: content || '' })
  })

// 工作区事项清单（C2）：记下 → 去聊 → 勾掉；状态只由用户动作改
export const listProjectItems = id => request(`/project/${encodeURIComponent(id)}/items`)

export const createProjectItem = (id, body) =>
  request(`/project/${encodeURIComponent(id)}/items`, { method: 'POST', body: JSON.stringify(body || {}) })

export const updateProjectItem = (id, itemId, body) =>
  request(`/project/${encodeURIComponent(id)}/items/${encodeURIComponent(itemId)}`,
    { method: 'PUT', body: JSON.stringify(body || {}) })

export const deleteProjectItem = (id, itemId) =>
  request(`/project/${encodeURIComponent(id)}/items/${encodeURIComponent(itemId)}`, { method: 'DELETE' })

// 归档 / 恢复工作区（不动会话与产物，conversation 工作区（快速对话）不可归档）
export const setProjectStatus = (id, status) =>
  said(request(`/project/${id}/status`, { method: 'PUT', body: JSON.stringify({ status }) }), { k: 'spaces' })

// 工作区目录里的内容（单层导航）：{dir, entries, total, truncated}。
// entries 里每条带 kind（dir/file），文件夹在前；total 是本层条目数、truncated=true 表示只回了最近若干条；
// 可预览的文件条目带 viewUrl（签名地址，1 小时过期）。
export const listProjectFiles = (id, dir) =>
  request(`/project/${id}/files${dir ? '?dir=' + encodeURIComponent(dir) : ''}`)

// 下载工作区文件：必须走 fetch 带 Authorization（后端认 JWT，不认 cookie），再落成本地文件。
// dir 是当前所在文件夹——签名预览地址只覆盖可预览的类型，下载走这条带凭据的路，两者可以并存。
export const downloadProjectFile = async (id, path, filename, dir) => {
  const q = `path=${encodeURIComponent(path)}${dir ? '&dir=' + encodeURIComponent(dir) : ''}`
  const res = await fetch(`${BASE}/project/${id}/file?${q}`, {
    headers: authHeaders()
  })
  if (!res.ok) throw new Error(`下载失败(${res.status})`)
  saveBlob(await res.blob(), filename || 'download')
}

// 更新工作区设置：传才改（name / memoryIsolated / icon / color）
export const updateProject = (id, body) =>
  said(request(`/project/${id}`, { method: 'PUT', body: JSON.stringify(body || {}) }), { k: 'spaces' })

export const deleteArtifact = id => request(`/artifact/${id}`, { method: 'DELETE' })

// 重命名显示名：只改展示名（不含扩展名），不改文件名与下载地址；displayName 传空 = 恢复原文件名
export const renameArtifact = (id, displayName) =>
  request(`/artifact/${encodeURIComponent(id)}/name`, {
    method: 'PUT', body: JSON.stringify({ displayName: displayName || '' })
  })

// 批量移动产物到同一工作区；workspaceId 空串 = 摘掉归属
export const moveArtifactsBatch = (ids, workspaceId) =>
  request('/artifact/project-batch', {
    method: 'PUT', body: JSON.stringify({ ids: ids || [], workspaceId: workspaceId || '' })
  })

// 批量下载：先校验后开流，成功回 application/zip；失败回 JSON（按正文里的 msg 抛可读错误）。
// 必须走 fetch 带 Authorization（后端认 JWT，不认 cookie），再落成本地文件。
export const downloadArtifactsZip = async ids => {
  const res = await fetch(`${BASE}/artifact/batch-download`, {
    method: 'POST',
    headers: authHeaders(),
    body: JSON.stringify({ ids: ids || [] })
  })
  if (!res.ok) {
    let msg = `下载失败(${res.status})`
    try {
      const data = await res.json()
      if (data && data.msg) msg = data.msg
    } catch (e) { /* 非 JSON 响应 */ }
    throw new Error(msg)
  }
  const blob = await res.blob()
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  const d = new Date()
  const pad = n => String(n).padStart(2, '0')
  a.href = url
  a.download = `我的产物_${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}_${pad(d.getHours())}${pad(d.getMinutes())}.zip`
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 2000)
}

// 换发产物签名：产物签名 1 小时过期，对话页卡片上的 URL 是 SSE 下发/历史接口里那一份「签好就不变」的，
// 页面开久后点下载必然 401（「我的产物」页因每次进页面都重签而始终正常）。渲染卡片前调它换一批新签名。
// 入参是产物 id 而非 url：避免前端能构造任意路径让服务端签名。取不回的（不存在/已删/无权/文件已清理）静默跳过。
export const refreshArtifactSigns = ids =>
  request('/artifact/refresh-sign', { method: 'POST', body: JSON.stringify({ ids: ids || [] }) })

// 批量删除：逐条校验归属，返回 { deleted, skipped }（skipped = 不存在/无权的 id）
export const deleteArtifactsBatch = ids =>
  request('/artifact/batch-delete', { method: 'POST', body: JSON.stringify({ ids }) })

// 定时任务（定时执行智能体；个人资产，每人管自己的）
export const listScheduledJobs = (workspaceId) =>
  request('/scheduled/list' + (workspaceId ? '?workspaceId=' + encodeURIComponent(workspaceId) : ''))

/** 页头总览：任务数/启用数/运行中/今日已跑与待跑/近 7 天成功率/需关注数 */
export const getScheduledOverview = () => request('/scheduled/overview')

/** 周期预览：与后端调度器共用同一套 cron 解析，返回接下来 N 次执行时刻 */
export const previewScheduledCron = (cron, timezone, count = 3) => {
  const q = new URLSearchParams({ cron: cron || '', timezone: timezone || '', count: String(count) })
  return request('/scheduled/preview?' + q.toString())
}

export const createScheduledJob = body => request('/scheduled', { method: 'POST', body: JSON.stringify(body) })

export const updateScheduledJob = (id, body) =>
  request(`/scheduled/${id}`, { method: 'PUT', body: JSON.stringify(body) })

export const deleteScheduledJob = id => request(`/scheduled/${id}`, { method: 'DELETE' })

export const toggleScheduledJob = (id, enabled) =>
  request(`/scheduled/${id}/enabled`, { method: 'PUT', body: JSON.stringify({ enabled }) })

export const runScheduledJob = id => request(`/scheduled/${id}/run`, { method: 'POST' })

/** 跳过下一次（把 next_run_at 推进到再下一次） */
export const skipScheduledJobNext = id => request(`/scheduled/${id}/skip-next`, { method: 'POST' })

/** 撤销删除（软删恢复为停用态） */
export const restoreScheduledJob = id => request(`/scheduled/${id}/restore`, { method: 'POST' })

export const listScheduledRuns = (id, limit = 20) => request(`/scheduled/${id}/runs?limit=${limit}`)

// 批量：逐条执行、部分成功是批量固有语义，返回 {succeeded:[id], failed:[{id,name,error}]}
export const batchDeleteScheduledJobs = ids =>
  request('/scheduled/batch-delete', { method: 'POST', body: JSON.stringify({ ids }) })

export const batchToggleScheduledJobs = (ids, enabled) =>
  request('/scheduled/batch-enabled', { method: 'POST', body: JSON.stringify({ ids, enabled }) })
