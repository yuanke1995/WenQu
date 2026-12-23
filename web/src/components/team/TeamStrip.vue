<template>
  <div v-if="visible" class="team-strip">
    <div class="ts-avatars">
      <template v-for="(m, i) in topMembers" :key="m.sessionId">
        <AgentAvatar v-if="agentOf(m)" :agent="agentOf(m)" :size="24" class="ts-av" />
        <span v-else class="avatar ts-av" :class="avatarClass(i)">{{ initialOf(m) }}</span>
      </template>
    </div>
    <div class="ts-text">
      <div class="ts-t">团队协作中</div>
      <div class="ts-s">{{ summary.busy }} 执行中<template v-if="summary.pending"> · {{ summary.pending }} 待确认</template></div>
    </div>
    <div v-if="summary.total" class="ts-progress">
      <div class="ts-bars"><i v-for="(seg, i) in summary.segments" :key="i" :class="seg"></i></div>
      <span class="num">{{ summary.done }} / {{ summary.total }}</span>
    </div>
    <div class="ts-right">
      <button v-if="summary.pending" class="ts-pending" type="button" @click.stop="openPending"><i></i>待确认 {{ summary.pending }}</button>
      <button class="ts-open" type="button" @click.stop="openPanel">打开协作台</button>
    </div>
  </div>
</template>

<script setup>
import { computed, inject, onMounted, ref } from 'vue'
import * as api from '../../api'
import AgentAvatar from '../AgentAvatar.vue'
import { getCachedAgents, loadAgentsShared } from '../../chat/teamPanelCache'
import { uidSync } from '../../utils/auth'
import { teamStateOf, useTeamSync, openMemberDrawer } from '../../chat/teamStore'
import { teamSummary, avatarAgentOfMember, displayNameOf, initialOf } from '../../chat/teamView.js'
import { avatarClass } from '../../chat/teamStatus.js'

const store = inject('chatCtx', null)
const sid = computed(() => (store && store.currentSessionId) || '')
const { teamStateOf: stateOf } = useTeamSync(sid)
const state = computed(() => stateOf(sid.value))
const extraAgents = ref(getCachedAgents(uidSync()))

const agents = computed(() => {
  const fromStore = (store && Array.isArray(store.agentList)) ? store.agentList : []
  return [...fromStore, ...(extraAgents.value || [])]
})
const members = computed(() => (state.value && Array.isArray(state.value.members)) ? state.value.members : [])
const tasks = computed(() => (state.value && state.value.tasks) || { nodes: [], edges: [] })
const pending = computed(() => (state.value && Array.isArray(state.value.pending)) ? state.value.pending : [])
const summary = computed(() => teamSummary(members.value, tasks.value, pending.value))
const topMembers = computed(() => members.value.slice(0, 4))
const visible = computed(() => !!(sid.value && state.value && state.value.ready && state.value.enabled && members.value.length))

function agentOf (m) { return avatarAgentOfMember(m, agents.value) }
function openPanel () { if (store && typeof store.openTeamPanel === 'function') store.openTeamPanel() }
function openPending () {
  openPanel()
  const first = pending.value[0]
  if (first && first.memberSessionId) openMemberDrawer(sid.value, first.memberSessionId)
}
onMounted(() => {
  loadAgentsShared(uidSync(), {
    listAgents: () => api.listAgents(),
    listConsultable: () => api.listConsultableAgents()
  }).then(arr => { if (arr && arr.length) extraAgents.value = arr }).catch(() => {})
})
</script>

<style scoped>
.team-strip { flex: none; display: flex; align-items: center; gap: 10px; padding: 7px 18px; min-height: 44px;
  background: linear-gradient(90deg, #fbfaff, #f5f8ff); border-bottom: 1px solid #e9e6fa; }
.ts-avatars { display: flex; align-items: center; flex: none; }
.ts-av { width: 24px; height: 24px; border-radius: 7px; margin-left: -6px; border: 2px solid #fff; box-shadow: none; font-size: 10px; flex: none; }
.ts-avatars > :first-child { margin-left: 0; }
.avatar { display: inline-flex; align-items: center; justify-content: center; color: #fff; font-weight: 700; }
.av-purple { background: linear-gradient(135deg, #8B7CF6, #6D28D9); }
.av-orange { background: linear-gradient(135deg, #F5A442, #C2761B); }
.av-blue { background: linear-gradient(135deg, #5E93F5, #2A5FE0); }
.av-pink { background: linear-gradient(135deg, #EC6F9E, #B02A5B); }
.av-teal { background: linear-gradient(135deg, #22B8A6, #0E7490); }
.ts-text { min-width: 0; }
.ts-t { font-size: 12px; font-weight: 650; color: #322a63; white-space: nowrap; }
.ts-s { font-size: 10px; color: #7a7496; white-space: nowrap; margin-top: -1px; }
.ts-progress { display: flex; align-items: center; gap: 6px; margin-left: 4px; flex: none; }
.ts-bars { display: flex; gap: 2px; }
.ts-bars i { width: 14px; height: 5px; border-radius: 3px; background: #dcdfe8; }
.ts-bars i.done { background: #3b8f4e; }
.ts-bars i.prog { background: #2e6be6; }
.ts-bars i.ready { background: #c77c14; }
.ts-bars i.fail { background: #cf1322; }
.ts-progress .num { font-size: 10px; color: #7a7496; font-variant-numeric: tabular-nums; }
.ts-right { margin-left: auto; display: flex; align-items: center; gap: 7px; flex: none; }
.ts-pending { display: inline-flex; align-items: center; gap: 4px; height: 22px; padding: 0 8px; border-radius: 6px;
  background: #faf3e6; border: 1px solid #f0dfb6; color: #a3691b; font-size: 10.5px; font-weight: 600; }
.ts-pending i { width: 6px; height: 6px; border-radius: 50%; background: #c77c14; }
.ts-open { height: 26px; padding: 0 9px; border: 1px solid #ddd6fe; border-radius: 7px; background: #fff; color: #6d3fd4;
  font-size: 11px; font-weight: 600; display: inline-flex; align-items: center; gap: 4px; cursor: pointer; }
.ts-open:hover { background: #f5f3ff; }
@media (max-width: 900px) {
  .ts-progress { display: none; }
  .team-strip { padding: 7px 12px; }
}
</style>
