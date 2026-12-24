// @ts-check
// 侧栏会话行本地补丁（乐观行/跨页签喊话补丁），从 store.js 抽出以控制单文件规模。
/** 本地补进去的行：乐观抬进列表的新会话、从工作区页点进来的旧会话、别的页签喊来的新行。 */
export function createSessionRowOps ({ sessionStore, rebuildFlat, rowOrder }) {
  const localRows = new Set()

  function locateRow (sid) {
    for (const space of [...sessionStore.spaces, ...sessionStore.archived]) {
      const idx = space.items.findIndex(s => s.id === sid)
      if (idx >= 0) return { space, idx }
    }
    return null
  }

  function findSpace (workspaceId) {
    const fallback = sessionStore.spaces.find(s => s.isConversation)
    const key = workspaceId || (fallback && fallback.id) || ''
    return [...sessionStore.spaces, ...sessionStore.archived]
      .find(s => s.key === key || (workspaceId && s.id === workspaceId))
  }

  function detachRow (space, sid) {
    const i = space.items.findIndex(s => s.id === sid)
    if (i < 0) return false
    if (i < (space.firstCount || 0)) space.firstCount = Math.max(0, (space.firstCount || 0) - 1)
    space.items.splice(i, 1)
    space.count = Math.max(0, (space.count || 0) - 1)
    localRows.delete(sid)
    return true
  }

  function carryLocalRows (space, prevItems) {
    const missing = prevItems.filter(s => localRows.has(s.id) && !space.items.some(x => x.id === s.id))
    if (!missing.length) return
    space.items = [...missing, ...space.items].sort(rowOrder)
    space.firstCount = (space.firstCount || 0) + missing.length
    space.count = (space.count || 0) + missing.length
  }

  const ROW_PATCH_KEYS = ['title', 'updateTime', 'isPinned', 'isFavorite', 'shared', 'messageCount']

  const buildRowPatch = p => {
    const patch = {}
    for (const k of ROW_PATCH_KEYS) {
      if (p[k] !== undefined) patch[k] = p[k]
    }
    return patch
  }

  const isProjectChanged = (space, p) =>
    p.workspaceId !== undefined && (space.id || '') !== (p.workspaceId || '')

  const moveRowToSpace = (hit, sid, workspaceId) => {
    const row = hit.space.items[hit.idx]
    detachRow(hit.space, sid)
    const to = findSpace(workspaceId)
    if (!to) return
    row.workspaceId = to.id || ''
    to.items.unshift(row)
    to.firstCount = (to.firstCount || 0) + 1
    to.count = (to.count || 0) + 1
  }

  const updateExistingRow = (hit, sid, p) => {
    const patch = buildRowPatch(p)
    Object.assign(hit.space.items[hit.idx], patch)
    if (isProjectChanged(hit.space, p)) {
      moveRowToSpace(hit, sid, p.workspaceId)
    } else if (patch.updateTime !== undefined || patch.isPinned !== undefined) {
      hit.space.items.sort(rowOrder)
    }
  }

  const canInsertRemoteRow = p =>
    p.title !== undefined && p.workspaceId !== undefined && !sessionStore.keyword

  const insertRemoteRow = (p, sid) => {
    if (!canInsertRemoteRow(p)) return
    const space = findSpace(p.workspaceId)
    if (!space) return
    const row = {
      id: sid,
      title: p.title,
      messageCount: p.messageCount ?? 1,
      updateTime: p.updateTime || new Date().toISOString(),
      isPinned: p.isPinned ?? 0,
      isFavorite: p.isFavorite ?? 0,
      shared: p.shared ?? 0,
      workspaceId: space.id || ''
    }
    space.items.unshift(row)
    space.firstCount = (space.firstCount || 0) + 1
    space.count = (space.count || 0) + 1
    localRows.add(sid)
    rebuildFlat()
  }

  function applyRemoteRow (p) {
    const sid = String(p.sid || '')
    if (!sid) return
    const hit = locateRow(sid)
    if (hit) {
      updateExistingRow(hit, sid, p)
      rebuildFlat()
      return
    }
    insertRemoteRow(p, sid)
  }

  /** 增量同步行（完整 SessionInfo）：已存在则原地更新/按新工作区迁移，不存在且所属工作区在屏则插入。 */
  function applyDeltaRows (rows, removed) {
    let changed = false
    for (const sid of (removed || []).map(String).filter(Boolean)) {
      for (const space of [...sessionStore.spaces, ...sessionStore.archived]) {
        if (detachRow(space, sid)) { changed = true; break }
      }
    }
    for (const row of (rows || [])) {
      const sid = String(row && row.id || '')
      if (!sid) continue
      const next = { ...row, id: sid, workspaceId: row.workspaceId || '' }
      const hit = locateRow(sid)
      if (hit) {
        Object.assign(hit.space.items[hit.idx], next)
        if (isProjectChanged(hit.space, next)) {
          moveRowToSpace(hit, sid, next.workspaceId)
        } else {
          hit.space.items.sort(rowOrder)
        }
        changed = true
        continue
      }
      const space = findSpace(next.workspaceId)
      if (!space) continue
      space.items.unshift(next)
      space.firstCount = (space.firstCount || 0) + 1
      space.count = (space.count || 0) + 1
      changed = true
    }
    if (changed) rebuildFlat()
    return changed
  }

  function applyRemoteDrop (ids) {
    let changed = false
    for (const sid of (ids || []).map(String).filter(Boolean)) {
      for (const space of [...sessionStore.spaces, ...sessionStore.archived]) {
        if (detachRow(space, sid)) { changed = true; break }
      }
    }
    if (changed) rebuildFlat()
  }

  return { localRows, locateRow, detachRow, carryLocalRows, applyRemoteRow, applyRemoteDrop, applyDeltaRows }
}
