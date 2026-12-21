// @ts-check
// 官方手册手动同步：帮助中心与知识库页共用同一套确认弹窗、请求与「同步中」状态。
// 同步会对每篇手册逐块调用向量模型并消耗供应商额度，确认文案必须把花费摆在明面上。
import { ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { syncManual } from '../api'

/** 全局单飞状态：同步进行中时各入口都显示「同步中…」并禁用 */
export const manualSyncing = ref(false)

/** 执行同步并提示结果；返回是否成功。 */
export async function runManualSync () {
  if (manualSyncing.value) return false
  manualSyncing.value = true
  try {
    const r = await syncManual()
    const d = (r && r.data) || {}
    message.success(`同步完成：新增 ${d.added ?? 0}、重建 ${d.rebuilt ?? 0}、跳过 ${d.kept ?? 0}`
      + `${d.failed ? `、失败 ${d.failed}` : ''}`)
    return true
  } catch (e) {
    message.error((e && e.message) || '同步失败')
    return false
  } finally {
    manualSyncing.value = false
  }
}

/**
 * 弹出二次确认，确认后立即关闭弹窗并在后台同步。
 * 同步可能耗时数分钟；若把异步请求作为 onOk 返回值，ant-design-vue 会等 Promise 结束才关弹窗。
 * @param {() => void | Promise<void>} [onDone] 同步成功后回调（刷新列表）
 */
export function confirmManualSync (onDone) {
  Modal.confirm({
    title: '同步官方手册？',
    content: '将对随包分发的每篇手册逐块重新向量化，**会调用向量模型并消耗供应商额度**。'
      + '若内容未变化则自动跳过、不产生调用。通常只在版本升级后需要同步一次。',
    okText: '确认同步',
    cancelText: '取消',
    onOk: () => {
      runManualSync().then(ok => {
        if (ok && onDone) Promise.resolve(onDone()).catch(() => {})
      })
    },
  })
}