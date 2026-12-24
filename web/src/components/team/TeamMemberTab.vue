<template>
  <div class="tab-body">
    <section class="card">
      <div class="card-hd">
        <span class="card-t">团队成员</span>
        <span class="card-meta">{{ members.length }} 人</span>
        <button class="card-link" type="button" @click="$emit('delegate')">给 lead 派活</button>
      </div>
      <div class="mem-list">
        <div class="mem-row lead">
          <AgentAvatar v-if="agent" :agent="agent" :size="30" />
          <span v-else class="avatar lead">{{ (agentName || '问渠').slice(0, 1) }}</span>
          <div class="mem-main">
            <div class="mem-top"><span class="mem-name">{{ agentName || '问渠' }}</span><span class="tag tag-root">主</span></div>
            <div class="mem-sub"><span class="ms-txt">{{ sessionTitle || '本会话' }}</span></div>
          </div>
        </div>

        <div v-if="!members.length" class="hint">还没有成员</div>
        <div v-else class="mem-tree">
          <div v-for="row in memberRows" :key="row.m.sessionId" class="mem-row clickable nested" :class="{ deep: row.depth > 1 }">
            <AgentAvatar v-if="agentOf(row.m)" :agent="agentOf(row.m)" :size="30" />
            <span v-else class="avatar" :class="avatarClass(row.color)">{{ initialOf(row.m) }}</span>
            <div class="mem-main" @click="$emit('open-member', row.m)">
              <div class="mem-top">
                <span class="mem-name" :title="displayNameOf(row.m)">{{ displayNameOf(row.m) }}</span>
                <span v-if="codeName(row.m)" class="tag tag-code">{{ codeName(row.m) }}</span>
                <span v-if="roundInfoOf(row.m)" class="tag tag-round" :class="{ run: roundInfoOf(row.m).running }"
                      :title="roundInfoOf(row.m).task">{{ roundInfoOf(row.m).running ? '本轮在跑' : '本轮已回' }}</span>
                <span v-if="inboxOf(row.m).length" class="tag tag-inbox">待处理 {{ inboxOf(row.m).length }}</span>
                <span v-if="pendingOf(row.m).length" class="tag tag-pending">待确认 {{ pendingOf(row.m).length }}</span>
              </div>
              <div class="mem-sub">
                <span class="ms-txt" :title="focusText(row.m)">{{ focusText(row.m) }}</span>
                <span class="mem-state" :class="memberStateClass(row.m.state)"><i class="d"></i>{{ memberStateLabel(row.m.state) }}</span>
              </div>
            </div>
            <div class="mem-acts">
              <button class="iact" type="button" title="发消息 / 打开成员会话" @click.stop="$emit('open-member', row.m)">
                <svg viewBox="0 0 24 24"><path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z" /><path d="M8 9h8M8 13h5" /></svg>
              </button>
              <button v-if="isBusy(row.m.state)" class="iact danger" type="button" title="叫停该成员当前轮" @click.stop="$emit('interrupt', row.m)">
                <svg viewBox="0 0 24 24"><rect x="6" y="6" width="12" height="12" rx="2" /></svg>
              </button>
            </div>
          </div>
        </div>
      </div>
    </section>

    <section v-if="leadInbox.length || inboxError" class="card lead-inbox-card">
      <div class="card-hd">
        <span class="card-t">主助手待处理</span>
        <span class="card-meta">lead 收件箱</span>
      </div>
      <TeamInboxDock :items="leadInbox" compact :loading="inboxLoading" :error="inboxError" :dropping-id="droppingId"
                     @drop="$emit('drop-inbox', $event)" @retry="$emit('retry-inbox')" />
    </section>

    <section class="state-legend">
      <div class="state-row"><span class="mem-state run"><i class="d"></i>执行中</span><span class="note">有真实在跑的轮（行内可叫停）</span></div>
      <div class="state-row"><span class="mem-state"><i class="d"></i>空闲</span><span class="note">在册、可唤醒</span></div>
      <div class="state-row"><span class="mem-state susp"><i class="d"></i>已暂停</span><span class="note">团队开关关闭；重开回空闲</span></div>
      <div class="state-row"><span class="mem-state stop"><i class="d"></i>已停止</span><span class="note">用户显式叫停；唤醒后恢复</span></div>
      <div class="state-row"><span class="mem-state off"><i class="d"></i>离线</span><span class="note">实例不在内存；发消息将唤醒</span></div>
    </section>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import AgentAvatar from '../AgentAvatar.vue'
import TeamInboxDock from './TeamInboxDock.vue'
import { dispatchArgsOf, dispatchMemberOf } from '../../chat/consult.js'
import {
  displayNameOf, initialOf, avatarAgentOfMember, currentTaskOf, lastDoneTaskOf, memberKeys
} from '../../chat/teamView.js'
import { memberStateLabel, memberStateClass, memberIsBusy, avatarClass } from '../../chat/teamStatus.js'

const props = defineProps({
  sessionTitle: { type: String, default: '' },
  agentName: { type: String, default: '' },
  agent: { type: Object, default: null },
  members: { type: Array, default: () => [] },
  tasks: { type: Object, default: () => ({ nodes: [], edges: [] }) },
  pending: { type: Array, default: () => [] },
  feed: { type: Array, default: () => [] },
  agents: { type: Array, default: () => [] },
  msg: { type: Object, default: null },
  inbox: { type: Array, default: () => [] },
  inboxLoading: { type: Boolean, default: false },
  inboxError: { type: String, default: '' },
  droppingId: { type: String, default: '' }
})
defineEmits(['open-member', 'interrupt', 'delegate', 'drop-inbox', 'retry-inbox'])

const agentOf = m => avatarAgentOfMember(m, props.agents)
const isBusy = s => memberIsBusy(s)
const pendingOf = m => props.pending.filter(p => p && p.memberSessionId === m.sessionId)
const inboxOf = m => props.inbox.filter(i => i && i.status === 'QUEUED' && i.memberSessionId === m.sessionId)
const leadInbox = computed(() => props.inbox.filter(i => i && (i.memberSessionId === '__root__' || i.memberName === 'lead')))

function codeName (m) {
  const code = (m.memberName || '').trim()
  if (!code || !/^[a-zA-Z][a-zA-Z0-9\-/]*$/.test(code)) return ''
  if (code.toLowerCase() === displayNameOf(m).toLowerCase()) return ''
  if ((m.agentName || '').toLowerCase() === code.toLowerCase()) return ''
  return code
}

function focusText (m) {
  const pend = pendingOf(m)
  if (pend.length) return `待确认：${pend[0].label || pend[0].tool || '工具调用'}`
  const task = currentTaskOf(m, props.tasks)
  if (task) return `${m.state === 'IN_PROGRESS' ? '当前任务' : '任务'}：${task.subject}`
  const done = lastDoneTaskOf(m, props.tasks)
  if (done) return `刚完成：${done.subject}`
  return m.role || displayNameOf(m)
}

const memberRows = computed(() => {
  const ids = new Set(props.members.map(m => m.sessionId))
  const childMap = new Map()
  for (const m of props.members) {
    const key = (m.parentId && ids.has(m.parentId)) ? m.parentId : '__root__'
    if (!childMap.has(key)) childMap.set(key, [])
    childMap.get(key).push(m)
  }
  const colorOf = new Map(props.members.map((m, i) => [m.sessionId, i]))
  const rows = []
  const walk = (key, depth) => {
    for (const m of (childMap.get(key) || [])) {
      rows.push({ m, depth, color: colorOf.get(m.sessionId) ?? 0 })
      walk(m.sessionId, depth + 1)
    }
  }
  walk('__root__', 1)
  return rows
})

const roundByMember = computed(() => {
  const calls = props.msg && Array.isArray(props.msg.toolCalls) ? props.msg.toolCalls : []
  const spawns = calls
    .filter(t => t && (t.name === 'agent_spawn' || t.name === 'consultAgent'))
    .map(t => ({ name: dispatchMemberOf(t), running: t.status === 'start', task: dispatchArgsOf(t).task || '' }))
    .filter(s => s.name)
  const map = new Map()
  if (!spawns.length) return map
  const tail = s => (s.includes('/') ? s.slice(s.lastIndexOf('/') + 1) : s)
  for (const m of props.members) {
    const names = new Set([...memberKeys(m), displayNameOf(m)].filter(Boolean))
    const hit = spawns.filter(s => names.has(s.name) || names.has(tail(s.name)))
    if (!hit.length) continue
    map.set(m.sessionId, {
      running: hit.some(s => s.running),
      task: (hit.find(s => s.task) || {}).task || ''
    })
  }
  return map
})
function roundInfoOf (m) { return roundByMember.value.get(m.sessionId) || null }
</script>

<style scoped>
.tab-body { flex: 1; min-height: 0; display: flex; flex-direction: column; gap: 9px; overflow: auto; }
.card { border: 1px solid var(--app-border); border-radius: 12px; background: var(--app-panel); overflow: hidden; flex: none; }
.card-hd { display: flex; align-items: center; gap: 6px; padding: 8px 10px; border-bottom: 1px solid var(--app-border); background: var(--app-panel-2); }
.card-t { font-size: 11.5px; font-weight: 650; }
.card-meta { font-size: 10px; color: var(--app-text3); }
.card-link { margin-left: auto; border: 0; background: transparent; padding: 0; font-size: 10.5px; color: var(--app-violet); font-weight: 600; cursor: pointer; }
.mem-list { padding: 4px; }
.mem-row { display: flex; align-items: center; gap: 8px; padding: 7px; border-radius: 9px; }
.mem-row.clickable { cursor: pointer; }
.mem-row.clickable:hover { background: var(--app-panel-2); }
.mem-tree { margin-left: 11px; padding-left: 6px; border-left: 1px dashed var(--app-border); display: flex; flex-direction: column; gap: 1px; }
.mem-row.nested { position: relative; }
.mem-row.nested::before { content: ''; position: absolute; left: -6px; top: 50%; width: 8px; height: 1px; background: var(--app-border); }
.mem-row.deep { margin-left: 12px; }
.avatar { width: 30px; height: 30px; border-radius: 8px; flex: none; display: flex; align-items: center; justify-content: center; color: #fff; font-size: 12px; font-weight: 700; box-shadow: 0 1px 3px rgba(16, 24, 40, .12); }
.avatar.lead { background: linear-gradient(135deg, #5E93F5, #2A5FE0); }
.av-purple { background: linear-gradient(135deg, #8B7CF6, #6D28D9); }
.av-orange { background: linear-gradient(135deg, #F5A442, #C2761B); }
.av-blue { background: linear-gradient(135deg, #5E93F5, #2A5FE0); }
.av-pink { background: linear-gradient(135deg, #EC6F9E, #B02A5B); }
.av-teal { background: linear-gradient(135deg, #22B8A6, #0E7490); }
.mem-main { min-width: 0; flex: 1; cursor: pointer; }
.mem-top { display: flex; align-items: center; gap: 5px; min-width: 0; }
.mem-name { font-size: 12px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; flex: 0 1 auto; min-width: 0; }
.tag { flex: none; height: 15px; padding: 0 5px; border-radius: 4px; font-size: 9px; font-weight: 650; display: inline-flex; align-items: center; }
.tag-root { background: var(--app-info-weak); color: var(--app-accent); border: 1px solid var(--app-info-border); }
.tag-code { background: var(--app-violet-weak); color: var(--app-violet); border: 1px solid var(--app-violet-border); }
.tag-round { background: var(--app-panel-2); color: var(--app-text2); border: 1px solid var(--app-border); }
.tag-round.run { background: var(--app-ok-weak); color: var(--app-ok-text); border-color: var(--app-ok-border); }
.tag-pending { background: var(--app-warn-weak); color: var(--app-warn-text); border: 1px solid var(--app-warn-border); }
.tag-inbox { background: var(--app-accent-weak, #eef2f7); color: var(--app-accent, #2e6be6); border: 1px solid var(--app-accent-border, #bcd0f7); font-weight: 600; }
.lead-inbox-card { margin-top: 10px; }
.lead-inbox-card :deep(.inbox-dock) { border: 0; box-shadow: none; border-radius: 0 0 12px 12px; }
.mem-sub { display: flex; align-items: center; gap: 5px; min-width: 0; margin-top: 2px; font-size: 10px; color: var(--app-text3); }
.ms-txt { min-width: 0; flex: 0 1 auto; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.mem-state { flex: none; display: inline-flex; align-items: center; gap: 4px; font-size: 9.5px; color: var(--app-text2); white-space: nowrap; }
.mem-state .d { width: 6px; height: 6px; border-radius: 50%; background: var(--app-border-strong); }
.mem-state.run { color: var(--app-ok-text); }
.mem-state.run .d { background: var(--app-ok); box-shadow: 0 0 0 3px rgba(59, 143, 78, .15); }
.mem-state.wait { color: var(--app-warn-text); }
.mem-state.wait .d { background: var(--app-warn); }
.mem-state.stop { color: var(--app-danger-text); }
.mem-state.stop .d { background: var(--app-danger); }
.mem-state.susp { color: var(--app-text3); }
.mem-state.susp .d { background: var(--app-text3); }
.mem-state.off { color: var(--app-text3); }
.mem-state.off .d { background: var(--app-border-strong); }
.mem-acts { flex: none; display: flex; gap: 4px; margin-left: auto; align-self: center; }
.iact { width: 28px; height: 28px; border: 1px solid var(--app-border); background: var(--app-panel); border-radius: 7px; color: var(--app-text3); display: inline-flex; align-items: center; justify-content: center; padding: 0; cursor: pointer; }
.iact svg { width: 14px; height: 14px; fill: none; stroke: currentColor; stroke-width: 1.7; stroke-linecap: round; stroke-linejoin: round; }
.iact:hover { background: var(--app-panel-3); color: var(--app-accent); }
.iact.danger { border-color: var(--app-danger-border); background: var(--app-danger-weak); color: var(--app-danger-text); }
.hint { padding: 16px 12px; font-size: 11.5px; color: var(--app-text3); text-align: center; }
.state-legend { border: 1px solid var(--app-border); border-radius: 12px; background: var(--app-panel); padding: 10px 12px; display: flex; flex-direction: column; gap: 7px; flex: none; }
.state-row { display: flex; align-items: center; gap: 8px; font-size: 11px; }
.state-row .note { color: var(--app-text3); font-size: 10.5px; }
</style>
