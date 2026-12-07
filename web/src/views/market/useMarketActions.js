// @ts-check
// 市场页「安装 / 详情 / 上架管理」域（从 MarketplacePage.vue 抽出）：
// 安装（技能覆盖语义要先确认）、详情弹窗与版本历史、更新说明、批量更新、编辑信息、上下架与删除。
//
// 抽出理由：约 350 行，只关心「装/更/下/删」四个动作与它们的弹窗；与列表筛选无关。

import { ref } from 'vue'
import { h } from 'vue'
import { useRouter } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import {
  deleteMarketItem, downloadMarketItem, getMarketItem, getMarketItemVersions,
  installMarketItem, listMarketUpdates, setMarketItemStatus
} from '../../api'
import { refreshMarketUpdates } from '../../utils/marketUpdates'
import { errText } from './marketFormat'

/**
 * @param {object} deps
 * @param {() => void} deps.refresh 列表刷新
 */
/** 详情弹窗（从 useMarketActions 再拆）：详情与版本历史并行拉，切页签不用再等 */
function useMarketDetail() {
  const detailOpen = ref(false)
  const detailLoading = ref(false)
  const detail = ref(/** @type {any} */ ({}))
  const detailTab = ref('desc')
  const detailVersions = ref([])
  const detailVersionsLoading = ref(false)
  const detailVersionsError = ref(false)
  let detailSeq = 0
  const openDetail = async it => {
    const seq = ++detailSeq
    detailOpen.value = true
    detailLoading.value = true
    detailTab.value = 'desc'
    detail.value = { ...it }
    detailVersions.value = []
    detailVersionsLoading.value = true
    detailVersionsError.value = false
    getMarketItemVersions(it.id)
      .then(r => {
        if (seq !== detailSeq) return
        if (r && r.success) detailVersions.value = r.data?.items || []
        else detailVersionsError.value = true
      })
      .catch(() => { if (seq === detailSeq) detailVersionsError.value = true })
      .finally(() => { if (seq === detailSeq) detailVersionsLoading.value = false })
    try {
      const r = await getMarketItem(it.id)
      if (seq !== detailSeq) return
      if (!r || !r.success) throw new Error((r && r.msg) || '读取失败')
      detail.value = r.data || it
    } catch (e) {
      if (seq === detailSeq) message.error('读取详情失败：' + errText(e))
    } finally {
      if (seq === detailSeq) detailLoading.value = false
    }
  }
  return {
    detailOpen, detailLoading, detail, detailTab, detailVersions, detailVersionsLoading, detailVersionsError,
    openDetail
  }
}

/** 更新说明 / 批量更新 / 编辑上架信息（从 useMarketActions 再拆）：都是「改市场条目元数据」的旁路动作 */
function useMarketUpdates({ refresh, doInstall }) {
  const updateOpen = ref(false)
  const updateItem = ref(/** @type {any} */ ({}))
  const updateVersions = ref(/** @type {any} */ ({}))
  const updateLoading = ref(false)
  const openUpdate = async it => {
    updateItem.value = it
    updateVersions.value = {}
    updateOpen.value = true
    updateLoading.value = true
    try {
      const r = await getMarketItemVersions(it.id)
      if (!r || !r.success) throw new Error((r && r.msg) || '读取失败')
      updateVersions.value = r.data || {}
    } catch (e) {
      message.error('读取更新说明失败：' + errText(e))
      updateVersions.value = { items: [], newItems: [], matched: false }
    } finally {
      updateLoading.value = false
    }
  }
  /** 更新说明弹窗确认：技能=覆盖更新，应用模板/工作流=安装新副本 */
  const onUpdateConfirm = it => {
    updateOpen.value = false
    doInstall(it, it.itemType === 'skill')
  }

  const batchOpen = ref(false)
  const updatesList = ref([])
  const openBatch = async () => {
    try {
      const r = await listMarketUpdates()
      if (!r || !r.success) throw new Error((r && r.msg) || '读取失败')
      const list = r.data?.items || []
      if (!list.length) { message.info('当前没有可更新的内容'); return }
      updatesList.value = list
      batchOpen.value = true
    } catch (e) {
      message.error('读取可更新清单失败：' + errText(e))
    }
  }
  const onBatchDone = () => {
    refresh()
    refreshMarketUpdates()
  }

  const metaOpen = ref(false)
  const metaItem = ref(/** @type {any} */ ({}))
  const openMeta = async it => {
    try {
      const r = await getMarketItem(it.id)
      if (!r || !r.success) throw new Error((r && r.msg) || '读取失败')
      metaItem.value = r.data || it
      metaOpen.value = true
    } catch (e) {
      message.error('读取详情失败：' + errText(e))
    }
  }
  const onMetaSaved = () => refresh()

  return {
    updateOpen, updateItem, updateVersions, updateLoading, openUpdate, onUpdateConfirm,
    batchOpen, updatesList, openBatch, onBatchDone, metaOpen, metaItem, openMeta, onMetaSaved
  }
}

export function useMarketActions({ refresh }) {
  const router = useRouter()
  const installing = ref(/** @type {any} */ ({}))
  const busy = id => !!installing.value[id]

  const det = useMarketDetail()
  const {
    detailOpen, detailLoading, detail, detailTab, detailVersions, detailVersionsLoading, detailVersionsError,
    openDetail
  } = det

  /* ==================== 安装 ==================== */
  /** 安装成功后的按类型文案（返回的实体名由后端给：skillName / workflowName / agentName / mcpName） */
  const installedName = (it, data) =>
    data?.skillName || data?.workflowName || data?.agentName || data?.mcpName || it.name
  const installedVerb = (it, data) => {
    if (it.itemType === 'mcp') return '已接入 MCP 服务「'
    if (it.itemType === 'workflow') return data?.workflowId ? '已复制为你的工作流「' : '已安装「'
    if (it.itemType === 'agent') return data?.agentId ? '已复制为你的智能体「' : '已安装「'
    return it.hasUpdate ? '已更新技能「' : '已安装技能「'
  }
  /** fork 裁剪告警：列表逐条呈现（知识库/MCP/技能引用没保住的说明，装完必须让人知道差了什么） */
  const showWarnings = (name, warnings) => {
    const list = (warnings || []).filter(Boolean)
    if (!list.length) return
    Modal.info({
      title: '已安装「' + name + '」，注意以下调整',
      width: 560,
      content: h('ul', { style: 'padding-left:18px;margin:8px 0 0;line-height:1.9;' },
        list.map(w => h('li', w))),
      okText: '知道了'
    })
  }

  const doInstall = (it, overwrite) => {
    installing.value = { ...installing.value, [it.id]: true }
    installMarketItem(it.id, !!overwrite)
      .then(r => {
        if (!r || !r.success) throw new Error((r && r.msg) || '安装失败')
        const name = installedName(it, r.data)
        message.success(installedVerb(it, r.data) + name + '」')
        detailOpen.value = false
        refresh()
        refreshMarketUpdates()
        showWarnings(name, r.data?.warnings)
      })
      .catch(e => {
        const msg = errText(e)
        // 首装撞上同名（非市场来源的同名技能）：确认后覆盖重装（仅技能类型会走到）
        if (it.itemType === 'skill' && msg.includes('同名')) {
          Modal.confirm({
            title: '覆盖安装？',
            content: '你已经有一个同名技能。覆盖会整包替换它（旧版本附带的参考文件与脚本会丢失）。',
            okText: '覆盖安装',
            cancelText: '取消',
            onOk: () => doInstall(it, true)
          })
        } else {
          message.error('安装失败：' + msg)
        }
      })
      .finally(() => { installing.value = { ...installing.value, [it.id]: false } })
  }

  /** 覆盖类安装（更新/覆盖重装）先确认：整包替换会丢掉装之后本地改过的内容与旧附属文件（仅技能有覆盖语义） */
  const install = (it, overwrite) => {
    if (overwrite) {
      Modal.confirm({
        title: it.hasUpdate ? '更新「' + it.name + '」？' : '覆盖重装「' + it.name + '」？',
        content: '将整包替换你装好的同名技能：装好后改过的内容，以及旧版本附带的参考文件与脚本会丢失。',
        okText: it.hasUpdate ? '更新' : '覆盖重装',
        cancelText: '取消',
        onOk: () => doInstall(it, true)
      })
      return
    }
    doInstall(it, false)
  }
  /** fork 类物品（应用模板/工作流）：每次安装都是新副本，没有覆盖语义、不用确认 */
  const installCopy = it => doInstall(it, false)

  /** 详情主操作：有更新先看说明；首次安装按类型走复制/安装 */
  const onDetailPrimary = it => {
    if (it.hasUpdate) {
      detailOpen.value = false
      openUpdate(it)
      return
    }
    if (it.itemType === 'skill') install(it, !!it.installed)
    else installCopy(it)
  }

  const ups = useMarketUpdates({ refresh, doInstall: (...a) => doInstall(...a) })
  const {
    updateOpen, updateItem, updateVersions, updateLoading, openUpdate, onUpdateConfirm,
    batchOpen, updatesList, openBatch, onBatchDone, metaOpen, metaItem, openMeta, onMetaSaved
  } = ups

  /* ==================== 我的上架：上下架 / 删除 ==================== */
  const toggleOnline = async it => {
    try {
      const r = await setMarketItemStatus(it.id, !it.online)
      if (!r || !r.success) throw new Error((r && r.msg) || '操作失败')
      message.success(it.online ? '已下架' : '已重新上架')
      refresh()
      refreshMarketUpdates()
    } catch (e) {
      message.error('操作失败：' + errText(e))
    }
  }
  const removeItem = it => {
    Modal.confirm({
      title: '删除「' + it.name + '」？',
      content: '这条内容与安装记录一起删除；已经装进同事目录的副本不受影响。',
      okText: '删除',
      okType: 'danger',
      cancelText: '取消',
      onOk: async () => {
        try {
          const r = await deleteMarketItem(it.id)
          if (!r || !r.success) throw new Error((r && r.msg) || '删除失败')
          message.success('已删除')
          refresh()
          refreshMarketUpdates()
        } catch (e) {
          message.error('删除失败：' + errText(e))
        }
      }
    })
  }

  /* ==================== 下载 / 跳转 ==================== */
  const download = async it => {
    try {
      await downloadMarketItem(it.id, it.name, it.itemType)
    } catch (e) {
      message.error('下载失败：' + errText(e))
    }
  }
  /** 「去 MCP 页」统一落智能体中心的 MCP 外部工具页签 */
  const goMcpPanel = () => router.push({ path: '/agents', query: { tab: 'mcp' } })
  /** 市场只管分发：内容维护回 /agents 对应的资产页。 */
  const managePathOf = it => {
    switch (it && it.itemType) {
      case 'skill': return '/agents?tab=skills'
      case 'agent': return '/agents?tab=agents'
      case 'workflow': return '/agents?tab=workflow'
      case 'mcp': return '/agents?tab=mcp'
      default: return '/agents'
    }
  }
  const goManageAsset = it => {
    detailOpen.value = false
    router.push(managePathOf(it))
  }

  return {
    installing, busy,
    detailOpen, detailLoading, detail, detailTab, detailVersions, detailVersionsLoading, detailVersionsError,
    openDetail, onDetailPrimary,
    doInstall, install, installCopy,
    updateOpen, updateItem, updateVersions, updateLoading, openUpdate, onUpdateConfirm,
    batchOpen, updatesList, openBatch, onBatchDone,
    metaOpen, metaItem, openMeta, onMetaSaved,
    toggleOnline, removeItem, download, goMcpPanel, goManageAsset
  }
}
