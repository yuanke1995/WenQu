// @ts-check
// 成员管理页「临时授权到期」域（从 MembersPage.vue 抽出）：到期清单是成员编辑的安全前提。
//
// 这里有一条必须守住的业务口径：到期清单没读到时禁止保存——
// 后端按「全量替换手动角色」写，缺了 roleExpires 就是把已有的临期洗成永久。

import { ref, computed } from 'vue'
import { getExpiringRoles } from '../../api'

export function useMembersExpiry() {
  const expiringAll = ref([])
  const expiryKnown = ref(false)
  const expiringFailed = ref(false)

  const expiringSoon = computed(() => {
    const soon = Date.now() + 7 * 86400_000
    return expiringAll.value.filter(e => new Date(String(e.expireAt).replace(' ', 'T')).getTime() <= soon)
  })

  async function loadExpiring() {
    expiringFailed.value = false
    try {
      const r = await getExpiringRoles(3650)
      if (r && r.success) {
        expiringAll.value = r.data || []
        expiryKnown.value = true
      } else {
        expiringFailed.value = true
      }
    } catch (e) {
      expiringFailed.value = true
    }
  }

  return { expiringAll, expiryKnown, expiringFailed, expiringSoon, loadExpiring }
}
