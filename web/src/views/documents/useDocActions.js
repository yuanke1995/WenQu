// @ts-check
// 文档页「文档行动作」域（从 DocumentsPage.vue 抽出）：单行/批量的启停、删除、重解析、
// 补图片描述、源文件下载，以及行内 ⋯ 菜单的构建与分发。
//
// 抽出理由：这一族全是「对着一条或一批文档调接口 + 弹提示 + 刷新列表」的写动作，
// 与页面模板状态（筛选、队列、弹窗）无关；摊在 1700 行 SFC 里时，改一处提示文案
// 要在模板与七八个函数之间翻找。
//
// 依赖注入：api / message / Modal / 列表与选中态 / 刷新回调都由调用方传入。

/**
 * @param {object} deps
 * @param {any} deps.api 文档写接口集合
 * @param {any} deps.message antd message
 * @param {any} deps.Modal antd Modal（确认框）
 * @param {any} deps.route vue-router 当前路由（取 kbId）
 * @param {any} deps.selectedKeys 勾选行 ref
 * @param {any} deps.reparsingId 正在重解析的文档 id ref
 * @param {any} deps.backfillingId 正在补描述的文档 id ref
 * @param {() => any} deps.fetchList 重拉列表
 * @param {() => void} deps.startPolling 启动轮询
 * @param {(d: any) => boolean} deps.canManageDoc 单文档管理权判定
 * @param {(d: any) => string[]} deps.docTags 标签拆分
 * @param {(d: any) => void} deps.openVersions 打开版本抽屉
 * @param {(d: any) => void} deps.openTagEdit 打开标签弹窗
 * @param {(d: any) => void} deps.openRefreshEdit 打开自动刷新弹窗
 */
export function useDocActions(deps) {
  const {
    api, message, Modal, route, selectedKeys, reparsingId, backfillingId,
    fetchList, startPolling, canManageDoc, docTags, openVersions, openTagEdit, openRefreshEdit
  } = deps

  const toggleStatus = async (record, status) => {
    try {
      const r = await api.updateDocumentStatus(record.id, status)
      if (r.success) fetchList()
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
  }
  const batchStatus = async status => {
    if (!selectedKeys.value.length) return
    try {
      const r = await api.batchUpdateDocumentStatus(selectedKeys.value, status)
      if (r.success) { message.success(`已${status === 0 ? '启用' : '弃用'} ${selectedKeys.value.length} 个文档`); selectedKeys.value = []; fetchList() }
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
  }
  const batchDelete = async () => {
    if (!selectedKeys.value.length) return
    try {
      const r = await api.batchDeleteDocuments(selectedKeys.value)
      if (r.success) { message.success(`已删除 ${selectedKeys.value.length} 个文档`); selectedKeys.value = []; fetchList() }
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
  }
  const batchReparse = async () => {
    try {
      const r = await api.batchReparseDocuments(selectedKeys.value)
      if (r.success) {
        const failed = (r.data || []).filter((x) => !x.success)
        if (failed.length) message.warning(`已提交 ${r.data.length - failed.length} 个，${failed.length} 个失败: ${failed[0].msg || ''}`)
        else message.success(`已提交 ${r.data.length} 个重解析`)
        selectedKeys.value = []
        fetchList()
        startPolling()
      } else message.error(r.msg || '批量重解析失败')
    } catch (e) { message.error(e.message || '批量重解析失败') }
  }
  const reparseTables = async () => {
    try {
      const r = await api.batchReparseDocuments([], route.params.kbId)
      if (!r.success) { message.error(r.msg || '表格重解析失败'); return }
      const rows = r.data || []
      const failed = rows.filter((x) => !x.success)
      if (!rows.length) message.info('当前库没有可重解析的表格文档')
      else if (failed.length) message.warning(`已提交 ${rows.length - failed.length} 个，${failed.length} 个失败: ${failed[0].msg || ''}`)
      else message.success(`已提交 ${rows.length} 个表格重解析`)
      fetchList()
      startPolling()
    } catch (e) { message.error(e.message || '表格重解析失败') }
  }
  const reparse = async id => {
    reparsingId.value = id
    try {
      const r = await api.reparseDocument(id)
      if (r.success) { message.success('已重新提交解析'); fetchList() }
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
    finally { reparsingId.value = '' }
  }
  /** 补齐图片描述：解析时视觉模型未描述成功的图片后台补描述并回写知识块（后端异步，本页状态由轮询自然刷新） */
  const backfillDesc = async id => {
    backfillingId.value = id
    try {
      const r = await api.backfillDescriptions(id)
      if (r.success) message.success(r.msg || '已提交图片描述补齐任务')
      else message.error(r.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
    finally { backfillingId.value = '' }
  }
  /** 源文件下载（个人文件区，5.4）：取回上传的原始文件 */
  const dlSource = async d => {
    try {
      await api.downloadDocumentSource(d.id, d.fileName)
    } catch (e) {
      message.error(e.message || '下载失败')
    }
  }
  const del = async id => {
    try {
      const r = await api.deleteDocument(id)
      if (r.success) { message.success('删除成功'); fetchList() }
      else message.error(r.msg || '删除失败')
    } catch (e) { message.error(e.message || '删除失败') }
  }

  /**
   * 行内 ⋯ 菜单：收进低频/写动作。判据与行内三个按钮互斥——行内留「看内容 / 拿文件 / 换状态」，
   * 其余全在这里：十个链接排一排会撑破操作列宽，右侧按钮直接被卡片裁掉看不见。
   */
  const rowMenu = d => {
    if (!canManageDoc(d)) return []
    const items = []
    if (d.status === 0) items.push({ key: 'versions', label: '版本历史' })
    if (d.status === 0 || d.status === 3) {
      items.push({ key: 'reparse', label: '重新解析', disabled: reparsingId.value === d.id,
        tip: '重新解析并向量化源文件' })
    }
    if (d.status === 0) {
      items.push({ key: 'backfill', label: '补图片描述', disabled: backfillingId.value === d.id,
        tip: '后台补描述图片并回写知识块' })
    }
    const n = docTags(d).length
    items.push({ key: 'tags', label: n ? `标签（${n}）` : '标签' })
    if (d.fileType === 'url') items.push({ key: 'refresh', label: d.autoRefresh === 1 ? '自动刷新（开）' : '自动刷新' })
    items.push({ key: 'delete', label: '删除', danger: true, tip: '删除后进入回收站，可恢复或彻底删除' })
    return items
  }
  const onRowMenu = (d, key) => {
    if (key === 'versions') openVersions(d)
    else if (key === 'reparse') reparse(d.id)
    else if (key === 'backfill') backfillDesc(d.id)
    else if (key === 'tags') openTagEdit(d)
    else if (key === 'refresh') openRefreshEdit(d)
    else if (key === 'delete') {
      Modal.confirm({
        title: `删除「${d.fileName}」？`, content: '删除后进入回收站，可恢复或彻底删除',
        okText: '删除', okType: 'danger', cancelText: '取消', onOk: () => del(d.id)
      })
    }
  }
  const showFailReason = record => {
    Modal.info({ title: `解析失败 - ${record.fileName}`, content: record.failReason || '未知原因，可点击"重解析"重试' })
  }

  return {
    toggleStatus, batchStatus, batchDelete, batchReparse, reparseTables, reparse, backfillDesc,
    dlSource, del, rowMenu, onRowMenu, showFailReason
  }
}
