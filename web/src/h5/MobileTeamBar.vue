<template>
  <div v-if="visible" class="m-team-bar" role="button" tabindex="0" @click="$emit('open')" @keydown.enter="$emit('open')">
    <div class="ts-avatars">
      <template v-for="(m, i) in topMembers" :key="m.sessionId">
        <AgentAvatar v-if="agentOf(m)" :agent="agentOf(m)" :size="22" class="ts-av" />
        <span v-else class="avatar ts-av" :class="avatarClass(i)">{{ initialOf(m) }}</span>
      </template>
    </div>
    <div class="mt">团队协作中 <span>· {{ summary.busy }} 执行中<template v-if="summary.pending"> · 待确认 {{ summary.pending }}</template><template v-if="queuedInbox"> · 待处理 {{ queuedInbox }}</template></span></div>
    <div v-if="summary.total" class="ts-bars"><i v-for="(seg, i) in summary.segments.slice(0, 6)" :key="i" :class="seg"></i></div>
    <span class="arrow">›</span>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import * as api from '../api'
import AgentAvatar from '../components/AgentAvatar.vue'
import { getCachedAgents, loadAgentsShared } from '../chat/teamPanelCache'
import { uidSync } from '../utils/auth'
import { teamStateOf, useTeamSync } from '../chat/teamStore'
import { teamSummary, avatarAgentOfMember, initialOf } from '../chat/teamView.js'
import { avatarClass } from '../chat/teamStatus.js'

const props = defineProps({
  sid: { type: String, default: '' }
})
defineEmits(['open'])

const sidRef = computed(() => props.sid || '')
useTeamSync(sidRef)
const state = computed(() => teamStateOf(sidRef.value))
const extraAgents = ref(getCachedAgents(uidSync()))
const agents = computed(() => extraAgents.value || [])
const members = computed(() => (state.value && Array.isArray(state.value.members)) ? state.value.members : [])
const tasks = computed(() => (state.value && state.value.tasks) || { nodes: [], edges: [] })
const pending = computed(() => (state.value && Array.isArray(state.value.pending)) ? state.value.pending : [])
const summary = computed(() => teamSummary(members.value, tasks.value, pending.value))
const queuedInbox = computed(() => Number(state.value && state.value.inboxQueued) || 0)
const topMembers = computed(() => members.value.slice(0, 3))
const visible = computed(() => !!(sidRef.value && state.value && state.value.ready && state.value.enabled && members.value.length))
function agentOf (m) { return avatarAgentOfMember(m, agents.value) }
onMounted(() => {
  loadAgentsShared(uidSync(), {
    listAgents: () => api.listAgents(),
    listConsultable: () => api.listConsultableAgents()
  }).then(arr => { if (arr && arr.length) extraAgents.value = arr }).catch(() => {})
})
</script>

<style scoped>
.m-team-bar { flex: none; display: flex; align-items: center; gap: 8px; padding: 7px 12px; background: linear-gradient(90deg, #fbfaff, #f5f8ff); border-bottom: 1px solid #e9e6fa; cursor: pointer; }
.ts-avatars { display: flex; align-items: center; flex: none; }
.ts-av { width: 22px; height: 22px; border-radius: 6px; margin-left: -7px; border: 2px solid #fff; flex: none; font-size: 9px; }
.ts-avatars > :first-child { margin-left: 0; }
.avatar { display: inline-flex; align-items: center; justify-content: center; color: #fff; font-weight: 700; }
.av-purple { background: linear-gradient(135deg, #8B7CF6, #6D28D9); }
.av-orange { background: linear-gradient(135deg, #F5A442, #C2761B); }
.av-blue { background: linear-gradient(135deg, #5E93F5, #2A5FE0); }
.av-pink { background: linear-gradient(135deg, #EC6F9E, #B02A5B); }
.av-teal { background: linear-gradient(135deg, #22B8A6, #0E7490); }
.mt { flex: 1; min-width: 0; font-size: 11px; font-weight: 650; color: #322a63; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.mt span { font-weight: 400; color: #7a7496; font-size: 10px; }
.ts-bars { display: flex; gap: 2px; flex: none; }
.ts-bars i { width: 10px; height: 4px; border-radius: 2px; background: #dcdfe8; }
.ts-bars i.done { background: #3b8f4e; }
.ts-bars i.prog { background: #2e6be6; }
.ts-bars i.ready { background: #c77c14; }
.ts-bars i.fail { background: #cf1322; }
.arrow { color: #a59cc9; font-size: 12px; flex: none; }
</style>
