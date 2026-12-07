// @ts-check
// 个人设置「我的记忆」域（从 ProfilePage.vue 抽出）：记忆域切换（用户级 / 智能体专属）、
// 结构化阅读与编辑、原文模式、条目/分类增删改、日账查看与删除、裁剪与清空。
//
// 抽出理由：约 280 行，是这一页第三重的一块；与账号、偏好、通知、分享无关。
// 内部按「读」与「编辑」拆两个小工厂：createMemoryRead、createMemoryEdit。

import { computed, nextTick, ref, watch } from 'vue'
import { message, Modal } from 'ant-design-vue'
import {
  getMemoryOverview, getMemoryContent, saveMemoryMd, compactMemory, clearMyMemory,
  deleteMemoryDaily, listAgents
} from '../../api'
import { downloadBlob } from '../../utils/download'
import { parseMemoryDoc, serializeMemoryDoc, nextEntryId } from '../../utils/memoryDoc'

/** 记忆数据：概览、智能体下拉、切换域后重拉 */
function createMemoryRead() {
  const memLoading = ref(false)
  const memAgentId = ref(/** @type {any} */ (null))
  const memAgentOptions = ref([{ label: '用户级记忆（全体共享）', value: null }])
  const memOverview = ref({
    content: '', size: 0, tokens: 0, maxTokens: 0, maxChars: 0, over: false,
    daily: [], lastConsolidatedAt: ''
  })

  async function loadMemory() {
    memLoading.value = true
    try {
      const r = await getMemoryOverview(memAgentId.value)
      memOverview.value = (r && r.data) || memOverview.value
    } catch (e) {
      message.error(e.message || '记忆加载失败')
    } finally {
      memLoading.value = false
    }
  }

  // 智能体下拉：只列自己的主智能体；切换即时重载（专属记忆在该智能体「记忆域」配置后才会产生内容）
  async function loadMemAgents() {
    try {
      const r = await listAgents()
      const rows = (r && r.data) || {}
      const list = Array.isArray(rows) ? rows : (rows.list || rows.agents || [])
      memAgentOptions.value = [
        { label: '用户级记忆（全体共享）', value: null },
        ...list.filter(a => a && a.id).map(a => ({ label: a.name || a.id, value: a.id }))
      ]
    } catch { /* 下拉失败不影响用户级记忆的查看 */ }
  }

  // 阅读态：直接从 overview.content 解析（内容被后台任务更新时这里跟着变）
  const memDocView = computed(() => parseMemoryDoc(memOverview.value.content || ''))

  // 把小节的 entries 摊平为渲染行：子题头 + 其条目（带缩进标记），阅读态与编辑态共用
  const secRows = sec => {
    const rows = []
    for (const e of sec.entries || []) {
      if (e.kind === 'sub') {
        rows.push({ kind: 'sub', e })
        for (const it of e.items || []) rows.push({ kind: 'item', e: it, indent: true })
      } else {
        rows.push({ kind: 'item', e, indent: false })
      }
    }
    return rows
  }

  // 日账查看
  const memViewOpen = ref(false)
  const memViewTitle = ref('')
  const memViewText = ref('')
  async function viewDaily(date) {
    try {
      const r = await getMemoryContent('memory/' + date + '.md', memAgentId.value)
      memViewTitle.value = '日账 ' + date
      memViewText.value = (r && r.data && r.data.content) || ''
      memViewOpen.value = true
    } catch (e) {
      message.error(e.message || '读取日账失败')
    }
  }

  function onDeleteDaily(date) {
    Modal.confirm({
      title: '删除 ' + date + ' 的日账？',
      content: '只删除这一天的原始记录，不会回改 MEMORY.md；删除后无法恢复。',
      okText: '删除', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        try {
          const r = await deleteMemoryDaily(date, memAgentId.value)
          memOverview.value = (r && r.data) || memOverview.value
          message.success('日账已删除')
        } catch (e) {
          message.error(e.message || '删除失败')
        }
      }
    })
  }

  async function onCompactMemory() {
    memLoading.value = true
    try {
      const r = await compactMemory(memAgentId.value)
      memOverview.value = (r && r.data) || memOverview.value
      message.success('已按上限裁剪')
    } catch (e) {
      message.error(e.message || '裁剪失败')
    } finally {
      memLoading.value = false
    }
  }

  const memClearing = ref(false)
  function onClearMemory() {
    Modal.confirm({
      title: '清空全部长期记忆？',
      content: '会删除下面整理的全部记忆和所有日账，无法恢复。已经开始的问答不受影响，但之后的问答不会再记得这些内容。',
      okText: '清空', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        memClearing.value = true
        try {
          const r = await clearMyMemory(memAgentId.value)
          memOverview.value = (r && r.data) || memOverview.value
          message.success('已清空长期记忆')
        } catch (e) {
          message.error(e.message || '清空失败')
        } finally {
          memClearing.value = false
        }
      }
    })
  }

  function downloadMemory() {
    const text = memOverview.value.content || ''
    if (!text) return
    downloadBlob(text, 'MEMORY.md', 'text/markdown;charset=utf-8')
  }

  return {
    memLoading, memAgentId, memAgentOptions, memOverview, memDocView, secRows,
    memViewOpen, memViewTitle, memViewText, memClearing,
    loadMemory, loadMemAgents, viewDaily, onDeleteDaily, onCompactMemory, onClearMemory, downloadMemory
  }
}

/** 分类 / 小节：重命名（点标题）、新增（底部按钮）、删除（有条目时确认） */
function createSectionOps({ memDoc }) {
  const startSecRename = sec => { sec._renaming = true; sec._draft = sec.title }
  const commitSecRename = sec => { sec.title = (sec._draft || '').trim(); sec._renaming = false }
  const startSubRename = sub => { sub._renaming = true; sub._draft = sub.title }
  const commitSubRename = sub => { sub.title = (sub._draft || '').trim(); sub._renaming = false }
  const addSection = () => {
    memDoc.value.sections.push({ id: nextEntryId(), title: '', entries: [], _renaming: true, _draft: '' })
  }
  const delSection = sec => {
    const drop = () => {
      const i = memDoc.value.sections.indexOf(sec)
      if (i >= 0) memDoc.value.sections.splice(i, 1)
    }
    if ((sec.entries || []).length) {
      Modal.confirm({
        title: '删除分类「' + (sec.title || '未命名分类') + '」？',
        content: '分类下的所有条目会一并删除。取消编辑可放弃本次全部改动。',
        okText: '删除', okType: 'danger', cancelText: '取消', onOk: drop
      })
    } else drop()
  }
  const delSub = sub => {
    const sec = memDoc.value.sections.find(s => (s.entries || []).includes(sub))
    const drop = () => {
      if (!sec) return
      const i = sec.entries.indexOf(sub)
      if (i >= 0) sec.entries.splice(i, 1)
    }
    if ((sub.items || []).length) {
      Modal.confirm({
        title: '删除小节「' + (sub.title || '未命名小节') + '」？',
        content: '小节下的所有条目会一并删除。取消编辑可放弃本次全部改动。',
        okText: '删除', okType: 'danger', cancelText: '取消', onOk: drop
      })
    } else drop()
  }
  return { startSecRename, commitSecRename, startSubRename, commitSubRename, addSection, delSection, delSub }
}

/** 记忆编辑：结构化编辑、原文模式、条目增删改、保存 */
function createMemoryEdit({ memOverview, memLoading }) {
  const memSaving = ref(false)
  const memEditing = ref(false)
  // 原文编辑（高级项）：内容没有 ## 小节结构时直接进原文模式，结构化模式无从下手
  const memRawMode = ref(false)
  const memDoc = ref(/** @type {any} */ ({ header: '', sections: [] }))
  const memEditText = ref('')
  const memEditId = ref('')   // 正在编辑的条目 id（含小节内条目）
  const memEditDraft = ref('')
  const memEditLen = computed(() =>
    memRawMode.value ? (memEditText.value || '').length : serializeMemoryDoc(memDoc.value).length)
  const memEditOver = computed(() => memEditLen.value > (memOverview.value.maxChars || 0))

  // 进入条目编辑时把焦点放进输入框：点文字即改，不用再点一次文本框
  watch(memEditId, async id => {
    if (!id) return
    await nextTick()
    const el = /** @type {any} */ (document.querySelector('.mem-line.editing .mem-line-input textarea'))
    if (el && el.focus) el.focus()
  })

  function startMemEdit() {
    const content = memOverview.value.content || ''
    memDoc.value = parseMemoryDoc(content)
    memEditId.value = ''
    if (content.trim() && !memDoc.value.sections.length) {
      // 没有 ## 小节结构（手写/异常内容）：结构化模式无从下手，直接进原文编辑
      memRawMode.value = true
      memEditText.value = content
    } else {
      memRawMode.value = false
    }
    memEditing.value = true
  }

  function cancelMemEdit() {
    memEditing.value = false
    memRawMode.value = false
    memEditText.value = ''
    memEditId.value = ''
  }

  // 原文 ↔ 可视化：双向切换时互转内容，转不过去（没有小节结构）就留在原地并提示
  function toggleMemRaw() {
    if (memRawMode.value) {
      const doc = parseMemoryDoc(memEditText.value)
      if (memEditText.value.trim() && !doc.sections.length) {
        message.warning('当前内容没有可分的小节，已保留在原文编辑')
        return
      }
      memDoc.value = doc
      memRawMode.value = false
    } else {
      memEditText.value = serializeMemoryDoc(memDoc.value)
      memRawMode.value = true
    }
  }

  async function saveMemory(memAgentId) {
    const text = memRawMode.value ? memEditText.value : serializeMemoryDoc(memDoc.value)
    const maxChars = memOverview.value.maxChars || 0
    if (maxChars && text.length > maxChars) {
      message.error('内容超过上限（' + text.length + ' / ' + maxChars + ' 字符），请精简后再保存')
      return
    }
    memSaving.value = true
    memLoading.value = true
    try {
      const r = await saveMemoryMd(text, memAgentId.value)
      memOverview.value = (r && r.data) || memOverview.value
      memEditing.value = false
      message.success('记忆已保存')
    } catch (e) {
      message.error(e.message || '保存失败')
    } finally {
      memSaving.value = false
      memLoading.value = false
    }
  }

  // 条目行定位：小节内的条目挂在 sub.items 上，其余挂在 sec.entries 上
  const findEntryOwner = id => {
    for (const sec of memDoc.value.sections) {
      for (const e of sec.entries) {
        if (e.id === id) return { list: sec.entries, entry: e }
        if (e.kind === 'sub') {
          const it = (e.items || []).find(x => x.id === id)
          if (it) return { list: e.items, entry: it }
        }
      }
    }
    return null
  }
  const startEntryEdit = entry => { memEditId.value = entry.id; memEditDraft.value = entry.text }
  const commitEntryEdit = () => {
    const o = findEntryOwner(memEditId.value)
    if (o) {
      const t = (memEditDraft.value || '').replace(/[ \t]+$/g, '')
      if (t.trim()) o.entry.text = t
      else o.list.splice(o.list.indexOf(o.entry), 1) // 清空文本 = 删除该条
    }
    memEditId.value = ''
  }
  const removeEntryById = id => {
    const o = findEntryOwner(id)
    if (o) o.list.splice(o.list.indexOf(o.entry), 1)
  }
  const addEntry = sec => {
    // 插到第一个子题之前：直接条目是小节的开头部分，加到尾部会跑到子题底下
    const e = { id: nextEntryId(), kind: 'item', text: '' }
    const idx = (sec.entries || []).findIndex(x => x.kind === 'sub')
    if (idx >= 0) sec.entries.splice(idx, 0, e); else sec.entries.push(e)
    startEntryEdit(e)
  }
  const addSubItem = sub => {
    const it = { id: nextEntryId(), kind: 'item', text: '' }
    if (!sub.items) sub.items = []
    sub.items.push(it)
    startEntryEdit(it)
  }

  const sections = createSectionOps({ memDoc })

  return {
    memSaving, memEditing, memRawMode, memDoc, memEditText, memEditId, memEditDraft,
    memEditLen, memEditOver,
    startMemEdit, cancelMemEdit, toggleMemRaw, saveMemory,
    startEntryEdit, commitEntryEdit, removeEntryById, addEntry, addSubItem,
    ...sections
  }
}

export function useProfileMemory() {
  const read = createMemoryRead()
  const edit = createMemoryEdit({ memOverview: read.memOverview, memLoading: read.memLoading })
  // 清空记忆时若正在编辑，要把编辑态收掉（编辑的是刚被删掉的内容）
  const onClearMemory = () => {
    read.onClearMemory()
  }
  return { ...read, ...edit, onClearMemory }
}
