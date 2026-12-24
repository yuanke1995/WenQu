// @ts-check
// 产物页「破坏性动作与批量」域（从 ArtifactsPage.vue 抽出）：下载、删除、批量删除、
// 移动到工作区、复制链接、更多菜单、键盘快捷键。
//
// 抽出理由：约 180 行，只关心「点了之后会发生什么」；与列表状态、缩略图机制无关。

import { computed, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  deleteArtifact, deleteArtifactsBatch, downloadArtifactsZip, moveArtifactProject, moveArtifactsBatch
} from '../../api'
import { resolveImg } from '../../utils/markdown'
import { copyText } from '../../utils/clipboard'
import { publicUrl } from '../../utils/publicUrl'
import { sanitizeFileName } from '../../utils/fileName'
import { fmtSize } from './artifactFormat'

/**
 * @param {object} deps
 * @param {any} deps.selectedIds 勾选 id ref
 * @param {any} deps.selectedRows 勾选行 computed
 * @param {any} deps.selectedSize 勾选体积 computed
 * @param {() => Promise<void>} deps.reload 重拉列表
 * @param {() => Promise<void>} deps.reloadStats 重拉统计
 * @param {() => void} deps.exitSelection 退出选择模式
 * @param {(r: any) => void} deps.startRename 进入重命名
 */
export function useArtifactActions({ selectedIds, selectedRows, selectedSize, reload, reloadStats, exitSelection, startRename }) {
  const batchBusy = ref(false)
  const moveOpen = ref(false)
  const moveTarget = ref(/** @type {any} */ (null))
  const moveIds = ref(/** @type {string[]} */ ([]))
  const moveSaving = ref(false)
  const moveTitle = computed(() => moveIds.value.length
    ? `移动 ${moveIds.value.length} 个产物到工作区`
    : '移动产物到工作区')
  const moveNote = computed(() => moveIds.value.length
    ? `${moveIds.value.length} 个产物将一起移动；只改归属，文件本身不动。`
    : '移动只改归属，文件本身不动；已下载过的链接不受影响。')

  const refresh = async () => { await Promise.all([reload(), reloadStats()]) }

  // ==================== 下载 ====================
  const downloadOne = r => {
    const a = document.createElement('a')
    a.href = resolveImg(r.url)
    a.download = sanitizeFileName(r.originalFilename || r.filename || 'download')
    document.body.appendChild(a)
    a.click()
    a.remove()
  }
  const downloadSelected = async () => {
    if (!selectedIds.value.length) return
    if (selectedIds.value.length === 1 && selectedRows.value.length === 1) {
      downloadOne(selectedRows.value[0])
      return
    }
    batchBusy.value = true
    try {
      await downloadArtifactsZip(selectedIds.value)
    } catch (e) {
      message.error('下载失败：' + (e.message || '请重试'))
    } finally {
      batchBusy.value = false
    }
  }

  // ==================== 删除 ====================
  const doDelete = async row => {
    try {
      const r = await deleteArtifact(row.id)
      if (r && r.success) {
        message.success('已删除')
        selectedIds.value = selectedIds.value.filter(id => id !== row.id)
        await refresh()
      } else {
        message.error((r && r.msg) || '删除失败')
      }
    } catch (e) {
      message.error('删除失败：' + (e.message || ''))
    }
  }
  const askDelete = row => Modal.confirm({
    title: `删除「${row.displayName || row.filename}」？`,
    content: '将删除该产物及其文件，删除后不可恢复。',
    okText: '删除', okType: 'danger', cancelText: '取消',
    onOk: () => doDelete(row)
  })

  const doBatchDelete = async () => {
    batchBusy.value = true
    try {
      const r = await deleteArtifactsBatch(selectedIds.value)
      if (r && r.success) {
        const d = (r && r.data) || {}
        const skipped = d.skipped || []
        if (skipped.length) message.warning(`已删除 ${d.deleted} 项，${skipped.length} 项未能删除（不存在或无权限）`)
        else message.success(`已删除 ${d.deleted} 项`)
        exitSelection()
        await refresh()
      } else {
        message.error((r && r.msg) || '批量删除失败')
      }
    } catch (e) {
      message.error('批量删除失败：' + (e.message || ''))
    } finally {
      batchBusy.value = false
    }
  }
  const askBatchDelete = () => Modal.confirm({
    title: `删除选中的 ${selectedIds.value.length} 个产物？`,
    content: `共 ${fmtSize(selectedSize.value)}，将同时删除文件，删除后不可恢复。`,
    okText: '删除', okType: 'danger', cancelText: '取消',
    onOk: () => doBatchDelete()
  })

  // ==================== 移动到工作区 ====================
  const askMove = r => {
    moveTarget.value = r
    moveIds.value = []
    moveOpen.value = true
  }
  const askBatchMove = () => {
    if (!selectedIds.value.length) return
    moveTarget.value = null
    moveIds.value = [...selectedIds.value]
    moveOpen.value = true
  }
  const doMove = async workspaceId => {
    moveSaving.value = true
    try {
      if (moveIds.value.length) {
        const r = await moveArtifactsBatch(moveIds.value, workspaceId)
        const d = (r && r.data) || {}
        if (d.skipped && d.skipped.length) {
          message.warning(`已移动 ${d.moved} 项，${d.skipped.length} 项未能移动`)
        } else {
          message.success(`已移动 ${d.moved || moveIds.value.length} 项`)
        }
        moveIds.value = []
        exitSelection()
      } else {
        await moveArtifactProject(moveTarget.value.id, workspaceId)
        message.success(workspaceId ? '已移动到该工作区' : '已摘掉工作区归属')
        moveTarget.value = null
      }
      moveOpen.value = false
      await refresh()
    } catch (e) {
      message.error('移动失败：' + (e.message || '请重试'))
    } finally {
      moveSaving.value = false
    }
  }

  // ==================== 复制链接 / 更多菜单 ====================
  const copyLink = async r => {
    // 复制出去的是给外部用的地址：服务器基址 + 后端原始路径（/ai/artifacts/...）。
    // 不能把开发态的 /proxy 前缀带出去——服务器上没有这个反代。
    await copyText(publicUrl(r.url), '已复制下载链接')
  }
  const onMenuClick = (key, r) => {
    if (key === 'rename') startRename(r)
    else if (key === 'move') askMove(r)
    else if (key === 'copy') copyLink(r)
    else if (key === 'delete') askDelete(r)
  }

  /**
   * 键盘：`/` 聚焦搜索、`Esc` 退出选择。
   * 输入框里打字不劫持（否则搜索框打不出斜杠）。
   */
  const makeKeydown = (searchRef, selectionMode) => e => {
    const tag = e.target && e.target.tagName
    const typing = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT'
      || (e.target && e.target.isContentEditable)
    if (e.key === '/' && !typing) {
      e.preventDefault()
      searchRef.value?.focus?.()
    } else if (e.key === 'Escape' && selectionMode.value) {
      exitSelection()
    }
  }

  return {
    batchBusy, moveOpen, moveTarget, moveIds, moveSaving, moveTitle, moveNote,
    downloadOne, downloadSelected,
    askDelete, doDelete, askBatchDelete, doBatchDelete,
    askMove, askBatchMove, doMove,
    copyLink, onMenuClick, makeKeydown
  }
}
