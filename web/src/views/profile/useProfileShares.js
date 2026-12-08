// @ts-check
// 个人设置「分享管理」域（从 ProfilePage.vue 抽出）：会话只读链接的统一回看、停用、
// 换新链接、清除记录、深链定位。
//
// 抽出理由：约 100 行，只关心「我一共发出过哪些分享链接」；与账号、偏好、通知、记忆无关。

import { computed, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { listMySessionShares, stopShareBySession, purgeShareRecord, enableSessionShare } from '../../api'
import { copyText } from '../../utils/clipboard'
import { shareUrlOf } from '../shareSession'
import { markSessionShared } from '../store'

/**
 * @param {object} deps
 * @param {any} deps.router vue-router
 */
export function useProfileShares({ router }) {
  const shares = ref([])
  const shareLoading = ref(false)
  const shareBusy = ref('')
  // 深链定位：侧栏点分享标记进来时高亮并滚到对应那一条（?sid=）
  const focusSid = ref('')
  const shareOnCount = computed(() => shares.value.filter(s => s.enabled).length)

  async function loadShares() {
    shareLoading.value = true
    try {
      const r = await listMySessionShares()
      shares.value = (r && r.data) || []
      // 深链定位的行滚进视野：从侧栏标记点进来时直接看到"就是这条"
      if (focusSid.value) {
        await new Promise(resolve => setTimeout(resolve, 60))
        const el = document.querySelector('.shm-item.focus')
        if (el && el.scrollIntoView) el.scrollIntoView({ block: 'center' })
      }
    } catch (e) { message.error(e.message || '分享列表加载失败') }
    finally { shareLoading.value = false }
  }

  const copyShare = s => copyText(shareUrlOf(s.token), '链接已复制')
  const goSharedSession = s => router.push({ path: '/chat', query: { sid: s.sessionId } })

  const stopShare = s => {
    Modal.confirm({
      title: '停止分享这条链接？',
      content: '停止后所有已发出的链接立即失效，拿到链接的人会看到"链接已失效"。可以随时重新开启，但会生成新链接。',
      okText: '停止分享', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        try {
          const r = await stopShareBySession(s.sessionId)
          if (r && r.success !== false) {
            message.success('已停止分享')
            // 同步侧栏行内图标：本页是「全部」的视角，操作对象同样在侧栏列表里，
            // 不同步的话从本页停掉分享，回对话页看到的还是分享中的图标
            markSessionShared(s.sessionId, false)
            await loadShares()
          } else message.error(r?.msg || '停止失败')
        } catch (e) { message.error(e.message || '停止失败') }
      }
    })
  }

  /** 换新链接 / 重新开启：同一个后端动作（换新 token 使旧链接立即失效），文案按当前状态区分 */
  const regenShare = s => {
    Modal.confirm({
      title: '换一个新链接？',
      content: '此前发出的所有链接会立即失效，新链接需重新分发。',
      okText: '换新链接', cancelText: '取消',
      onOk: () => restartShare(s, '已生成新链接，旧链接立即失效')
    })
  }
  async function restartShare(s, okMsg = '已重新开启分享') {
    if (shareBusy.value) return
    shareBusy.value = s.sessionId
    try {
      const r = await enableSessionShare(s.sessionId)
      if (r && r.success !== false) {
        message.success(okMsg)
        // 换新/重开后该会话的分享标记必然为真，同步侧栏行内图标
        markSessionShared(s.sessionId, true)
        await loadShares()
        focusSid.value = s.sessionId
      } else message.error(r?.msg || '操作失败')
    } catch (e) { message.error(e.message || '操作失败') }
    finally { shareBusy.value = '' }
  }

  /** 清除记录：物理删除一条已停止的分享记录（与"停止分享"不同，那个只让链接失效） */
  const purgeRecord = s => {
    Modal.confirm({
      title: '清除这条分享记录？',
      content: '记录会从分享管理里移除，访问次数等统计一并消失，无法恢复。会话本身不受影响。' +
        (s.orphaned ? '（该会话已删除，此记录已无用途。）' : ''),
      okText: '清除', okType: 'danger', cancelText: '取消',
      onOk: async () => {
        try {
          const r = await purgeShareRecord(s.sessionId)
          if (r && r.success !== false) { message.success('记录已清除'); await loadShares() }
          else message.error(r?.msg || '清除失败')
        } catch (e) { message.error(e.message || '清除失败') }
      }
    })
  }

  return {
    shares, shareLoading, shareBusy, focusSid, shareOnCount,
    loadShares, copyShare, goSharedSession, stopShare, regenShare, restartShare, purgeRecord
  }
}
