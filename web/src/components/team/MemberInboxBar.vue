<template>
  <div v-if="visible" class="member-inbox-bar">
    <TeamInboxDock :items="items" :loading="loading" :error="error" hide-when-empty
                   :dropping-id="droppingId" @drop="onDrop" @retry="onRetry" />
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import TeamInboxDock from './TeamInboxDock.vue'
import { teamStateOf, useTeamSync, loadTeam, dropInboxItem } from '../../chat/teamStore'

const props = defineProps({
  rootId: { type: String, default: '' },
  memberSessionId: { type: String, default: '' }
})

const rootRef = computed(() => props.rootId || '')
useTeamSync(rootRef)
const st = computed(() => (props.rootId ? teamStateOf(props.rootId) : null))
const items = computed(() => {
  const all = (st.value && Array.isArray(st.value.inbox)) ? st.value.inbox : []
  return all.filter(it => it && it.memberSessionId === props.memberSessionId)
})
const loading = computed(() => !(st.value && st.value.loaded))
const error = computed(() => (st.value && st.value.inboxError) || '')
const visible = computed(() => items.value.length > 0 || loading.value || !!error.value)

const droppingId = ref('')
async function onDrop (it) {
  if (!it || !it.id || droppingId.value) return
  droppingId.value = it.id
  try {
    const ok = await dropInboxItem(props.rootId, it.id)
    if (ok) message.success('已取消，将不会被模型读到')
    else message.warning('该条已不在排队中')
  } catch (e) {
    message.error('取消失败，请重试')
  } finally {
    droppingId.value = ''
  }
}
async function onRetry () {
  await loadTeam(props.rootId, { force: true })
}
</script>

<style scoped>
.member-inbox-bar { padding: 10px 16px 0; flex: none; }
</style>
