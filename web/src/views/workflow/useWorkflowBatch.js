// @ts-check
// 工作流列表的批量操作（从 WorkflowPanel.vue 抽出）：勾选、全选、批量发布/下线/导出/删除。
import { ref, computed } from 'vue'

/**
 * @param {object} deps
 */
export function useWorkflowBatch ({ mine, load, message, Modal, downloadBlob, useBatchSelect, reportBatchResult,
  batchDeleteWorkflows, batchPublishWorkflows, batchUnpublishWorkflows, exportWorkflow }) {
  const batchBusy = ref(false)
  const selectableItems = computed(() => mine.value)
  const {
    batchMode, selected, allChecked, someChecked, toggleSelect, toggleBatchMode, toggleAll
  } = useBatchSelect(selectableItems)

  const reportBatch = (r, verb) => reportBatchResult(r, verb, '个工作流', { message, Modal })

  const doBatchDelete = () => {
    Modal.confirm({
      title: `删除选中的 ${selected.value.length} 个工作流？`,
      content: '工作流定义会被删除；已产生的运行记录会保留（回放与审计价值独立于定义存在）。',
      okText: '删除', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        batchBusy.value = true
        try {
          const r = await batchDeleteWorkflows([...selected.value])
          reportBatch(r, '删除')
          await load()
        } catch (e) {
          message.error('批量删除失败：' + (e.message || ''))
        } finally {
          batchBusy.value = false
        }
      }
    })
  }

  const doBatchPublish = async () => {
    batchBusy.value = true
    try {
      const r = await batchPublishWorkflows([...selected.value], '')
      reportBatch(r, '发布')
      await load()
    } catch (e) {
      message.error('批量发布失败：' + (e.message || ''))
    } finally {
      batchBusy.value = false
    }
  }

  const doBatchUnpublish = async () => {
    batchBusy.value = true
    try {
      const r = await batchUnpublishWorkflows([...selected.value])
      reportBatch(r, '下线')
      await load()
    } catch (e) {
      message.error('批量下线失败：' + (e.message || ''))
    } finally {
      batchBusy.value = false
    }
  }

  /** 批量导出：逐条走导出端点，合并为一个 {items:[...]} 文件下载。 */
  const doBatchExport = async () => {
    batchBusy.value = true
    try {
      const items = []
      for (const id of selected.value) {
        const r = await exportWorkflow(id)
        const wf = (r && r.data) || {}
        if (!wf.dsl) { message.error(`「${wf.name || id}」没有工作流定义可导出，已中止`); return }
        items.push({ name: wf.name, description: wf.description, dsl: JSON.parse(wf.dsl) })
      }
      const payload = {
        exportedFrom: 'wenqu-workflow',
        exportedAt: new Date().toISOString(),
        items
      }
      downloadBlob(JSON.stringify(payload, null, 2), `workflows-${items.length}.workflow.json`, 'application/json')
      message.success(`已导出 ${items.length} 个工作流`)
    } catch (e) {
      message.error('批量导出失败：' + (e.message || ''))
    } finally {
      batchBusy.value = false
    }
  }

  return {
    batchBusy, selectableItems, batchMode, selected, allChecked, someChecked,
    toggleSelect, toggleBatchMode, toggleAll,
    doBatchDelete, doBatchPublish, doBatchUnpublish, doBatchExport,
  }
}
