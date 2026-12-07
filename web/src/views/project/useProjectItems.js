// @ts-check
// 工作区页「事项清单 + 工作区记忆 + 折叠记忆」域（从 ProjectPage.vue 抽出）。
//
// 抽出理由：约 160 行，只关心「这个工作区还欠着什么、约定记在哪」；
// 与目录绑定、文件预览无关。

import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import {
  getWorkspaceMemory, saveWorkspaceMemory,
  listProjectItems, createProjectItem, updateProjectItem, deleteProjectItem
} from '../../api'
import { readCollapse, writeCollapse } from './projectFormat'

/**
 * @param {object} deps
 * @param {any} deps.id 工作区 id computed
 * @param {(it: any) => void} deps.chatItem 去聊（由页面提供，要动会话 store）
 */
export function useProjectItems({ id, chatItem }) {
  // ---------- 折叠态（按工作区各自记住） ----------
  const itemsCollapsed = ref(readCollapse(id.value, 'items'))
  const toggleItemsCollapsed = () => {
    itemsCollapsed.value = !itemsCollapsed.value
    writeCollapse(id.value, 'items', itemsCollapsed.value)
  }
  const memCollapsed = ref(readCollapse(id.value, 'mem'))
  const toggleMemCollapsed = () => {
    memCollapsed.value = !memCollapsed.value
    writeCollapse(id.value, 'mem', memCollapsed.value)
  }

  // ---------- 事项清单 ----------
  const items = ref([])
  const itemLoading = ref(false)
  const itemError = ref('')
  const itemDraft = ref('')
  const itemAdding = ref(false)
  const itemBusy = ref(false)
  const openItems = computed(() => items.value.filter(i => i.status !== 'done'))

  async function loadItems() {
    itemLoading.value = true
    try {
      const r = await listProjectItems(id.value)
      items.value = (r && r.data) || []
      itemError.value = ''
    } catch (e) {
      items.value = []
      itemError.value = e.message || '读取失败'
    } finally {
      itemLoading.value = false
    }
  }

  async function addItem() {
    const title = itemDraft.value.trim()
    if (!title || itemBusy.value) return
    itemBusy.value = true
    try {
      const r = await createProjectItem(id.value, { title })
      if (r && r.data) items.value.push(r.data)
      itemDraft.value = ''
      itemAdding.value = false
    } catch (e) {
      message.error('添加失败：' + (e.message || '请重试'))
    } finally {
      itemBusy.value = false
    }
  }

  /** 勾选只改用户明确点的这一条；不按对话内容自动推断状态（避免「编造进度」） */
  async function toggleItem(it) {
    if (itemBusy.value) return
    const next = it.status === 'done' ? 'open' : 'done'
    itemBusy.value = true
    try {
      const r = await updateProjectItem(id.value, it.id, { status: next })
      if (r && r.data) Object.assign(it, r.data)
    } catch (e) {
      message.error('更新失败：' + (e.message || '请重试'))
    } finally {
      itemBusy.value = false
    }
  }

  async function removeItem(it) {
    itemBusy.value = true
    try {
      await deleteProjectItem(id.value, it.id)
      items.value = items.value.filter(x => x.id !== it.id)
    } catch (e) {
      message.error('删除失败：' + (e.message || '请重试'))
    } finally {
      itemBusy.value = false
    }
  }

  // ---------- 工作区记忆 ----------
  const wmOpen = ref(false)
  const wmLoading = ref(false)
  const wmSaving = ref(false)
  const wmContent = ref('')
  const wmDraft = ref('')
  const wmError = ref('')

  async function loadMemory() {
    wmLoading.value = true
    try {
      const r = await getWorkspaceMemory(id.value)
      wmContent.value = (r && r.data && r.data.content) || ''
      wmError.value = ''
    } catch (e) {
      wmContent.value = ''
      wmError.value = e.message || '读取失败'
    } finally {
      wmLoading.value = false
    }
  }

  async function openMemory() {
    wmOpen.value = true
    wmDraft.value = wmContent.value
    await loadMemory()
    wmDraft.value = wmContent.value
  }

  async function saveMemory() {
    wmSaving.value = true
    try {
      await saveWorkspaceMemory(id.value, wmDraft.value)
      wmContent.value = wmDraft.value
      wmOpen.value = false
      message.success('已保存工作区记忆')
    } catch (e) {
      message.error('保存失败：' + (e.message || '请重试'))
    } finally {
      wmSaving.value = false
    }
  }

  /** 换工作区时把这一页的所有局部态清空（由页面的 watch(id) 调用） */
  function resetForSwitch() {
    items.value = []
    itemError.value = ''
    itemAdding.value = false
    wmContent.value = ''
    wmError.value = ''
    itemsCollapsed.value = readCollapse(id.value, 'items')
    memCollapsed.value = readCollapse(id.value, 'mem')
  }

  return {
    itemsCollapsed, toggleItemsCollapsed, memCollapsed, toggleMemCollapsed,
    items, itemLoading, itemError, itemDraft, itemAdding, itemBusy, openItems,
    loadItems, addItem, toggleItem, removeItem, chatItem,
    wmOpen, wmLoading, wmSaving, wmContent, wmDraft, wmError,
    loadMemory, openMemory, saveMemory, resetForSwitch
  }
}
