<template>
  <div class="tab-body">
    <div class="sec-hd"><span class="sec-t">正在发生</span><span class="sec-n">{{ workItems.length }}</span></div>
    <div v-if="!workItems.length" class="empty-small">当前没有进行中的成员</div>
    <div v-for="w in workItems" :key="w.member.sessionId" class="wk-card" :class="w.kind">
      <div class="wk-top">
        <AgentAvatar v-if="agentOf(w.member)" :agent="agentOf(w.member)" :size="24" />
        <span v-else class="avatar" :class="avatarClass(memberIndex(w.member))">{{ initialOf(w.member) }}</span>
        <span class="wk-name">{{ displayNameOf(w.member) }}</span>
        <span class="wk-state" :class="w.kind">{{ w.pending.length ? '待确认 ' + w.pending.length : '执行中' }}</span>
      </div>
      <div class="wk-task" :title="w.title">{{ w.title }}</div>
      <div class="wk-live">
        <span class="pulse" :class="{ amber: w.kind === 'wait' }"></span>
        <span class="sub" :title="w.step">{{ w.step }}</span>
        <span class="tm">{{ w.timeText }}</span>
      </div>
      <div class="wk-acts">
        <button v-if="w.kind === 'wait'" class="wk-btn warn" type="button" @click="$emit('open-member', w.member)">去确认</button>
        <button class="wk-btn" type="button" @click="$emit('open-member', w.member)">发消息</button>
        <button v-if="w.kind === 'run'" class="wk-btn danger" type="button" @click="$emit('interrupt', w.member)">叫停</button>
      </div>
    </div>

    <div class="sec-hd"><span class="sec-t">任务流程</span><span class="sec-n">{{ taskFlow.length }}</span><span class="sec-link" @click="$emit('open-dag')">展开画布</span></div>
    <div v-if="!taskFlow.length" class="empty-small">还没有任务</div>
    <div v-else class="flow">
      <div v-for="(row, i) in taskFlow" :key="row.node.id" class="flow-row" :class="row.bar" @click="$emit('open-task', row.node)">
        <div class="flow-rail"><span class="flow-dot"></span><span v-if="i < taskFlow.length - 1" class="flow-line"></span></div>
        <div class="flow-main">
          <div class="flow-title-line">
            <span class="flow-title" :title="row.node.subject">{{ row.node.subject }}</span>
            <span v-if="row.owner" class="flow-owner"><span class="mini-av" :class="avatarClass(memberIndex(row.owner))">{{ initialOf(row.owner) }}</span>{{ displayNameOf(row.owner) }}</span>
            <span v-else class="flow-owner">未认领</span>
            <span class="flow-state" :class="taskStateClass(row.node.state)">{{ row.stateLabel }}</span>
          </div>
          <div v-if="row.node.state === 'COMPLETED' && row.node.result" class="flow-result" :title="row.node.result">{{ row.node.result }}</div>
        </div>
      </div>
    </div>

    <div class="sec-hd"><span class="sec-t">最近动态</span><span class="sec-link" @click="$emit('open-tab', 'feed')">全部动态</span></div>
    <div v-if="!recentFeed.length" class="empty-small">还没有动态</div>
    <div v-else class="mini-feed">
      <div v-for="it in recentFeed" :key="it.key" class="mf-row">
        <span class="mf-tag" :class="it.kind">{{ it.tag }}</span>
        <span class="mf-text"><b>{{ it.title }}</b> {{ it.text }}</span>
        <span class="mf-time">{{ it.timeText }}</span>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import AgentAvatar from '../AgentAvatar.vue'
import { buildWorkItems, buildTaskFlow, feedDisplayItems, avatarAgentOfMember, displayNameOf, initialOf } from '../../chat/teamView.js'
import { taskStateClass, avatarClass } from '../../chat/teamStatus.js'

const props = defineProps({
  members: { type: Array, default: () => [] },
  tasks: { type: Object, default: () => ({ nodes: [], edges: [] }) },
  pending: { type: Array, default: () => [] },
  feed: { type: Array, default: () => [] },
  agents: { type: Array, default: () => [] }
})
defineEmits(['open-member', 'interrupt', 'open-task', 'open-dag', 'open-tab'])

const workItems = computed(() => buildWorkItems(props.members, props.tasks, props.pending, props.feed))
const taskFlow = computed(() => buildTaskFlow(props.tasks, props.members, props.feed))
const recentFeed = computed(() => feedDisplayItems(props.feed).slice(0, 2))
function agentOf (m) { return avatarAgentOfMember(m, props.agents) }
function memberIndex (m) {
  const i = props.members.findIndex(x => x.sessionId === m.sessionId)
  return i < 0 ? 0 : i
}
</script>

<style scoped>
.tab-body { flex: 1; min-height: 0; display: flex; flex-direction: column; gap: 8px; overflow: hidden; }
.sec-hd { display: flex; align-items: center; gap: 6px; margin: 2px 2px 0; flex: none; }
.sec-t { font-size: 11px; font-weight: 700; color: var(--app-text2); letter-spacing: .02em; }
.sec-n { font-size: 10px; color: var(--app-text3); }
.sec-link { margin-left: auto; font-size: 10.5px; color: var(--app-violet); font-weight: 600; cursor: pointer; }
.empty-small { padding: 12px 10px; font-size: 11px; color: var(--app-text3); text-align: center; border: 1px dashed var(--app-border); border-radius: 9px; background: var(--app-panel); }
.wk-card { flex: none; border: 1px solid var(--app-border); border-radius: 10px; background: var(--app-panel); padding: 8px 10px 9px 12px; position: relative; overflow: hidden; }
.wk-card::before { content: ''; position: absolute; left: 0; top: 0; bottom: 0; width: 3px; background: var(--app-border-strong); }
.wk-card.run::before { background: var(--app-ok); }
.wk-card.wait::before { background: var(--app-warn); }
.wk-top { display: flex; align-items: center; gap: 6px; }
.wk-top .avatar { width: 24px; height: 24px; border-radius: 7px; font-size: 10px; flex: none; }
.wk-name { font-size: 12px; font-weight: 650; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.wk-state { margin-left: auto; display: inline-flex; align-items: center; gap: 4px; font-size: 10px; padding: 0 6px; height: 18px; border-radius: 5px; font-weight: 600; flex: none; }
.wk-state.run { background: var(--app-ok-weak); color: var(--app-ok-text); border: 1px solid var(--app-ok-border); }
.wk-state.wait { background: var(--app-warn-weak); color: var(--app-warn-text); border: 1px solid var(--app-warn-border); }
.wk-task { margin-top: 5px; font-size: 11.5px; font-weight: 600; color: var(--app-text); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.wk-live { margin-top: 2px; display: flex; align-items: center; gap: 5px; font-size: 10.5px; color: var(--app-text2); }
.wk-live .pulse { width: 6px; height: 6px; border-radius: 50%; background: var(--app-ok); box-shadow: 0 0 0 3px rgba(59, 143, 78, .14); flex: none; }
.wk-live .pulse.amber { background: var(--app-warn); box-shadow: 0 0 0 3px rgba(199, 124, 20, .14); }
.wk-live .sub { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; min-width: 0; }
.wk-live .tm { margin-left: auto; font-size: 9.5px; color: var(--app-text3); flex: none; }
.wk-acts { margin-top: 6px; display: flex; gap: 5px; }
.wk-btn { height: 23px; padding: 0 8px; border-radius: 6px; border: 1px solid var(--app-border); background: var(--app-panel); color: var(--app-text2); font-size: 10.5px; display: inline-flex; align-items: center; gap: 3px; cursor: pointer; }
.wk-btn.warn { border-color: var(--app-warn-border); color: var(--app-warn-text); background: var(--app-warn-weak); font-weight: 600; }
.wk-btn.danger { border-color: var(--app-danger-border); color: var(--app-danger-text); background: var(--app-danger-weak); }
.flow { flex: none; display: flex; flex-direction: column; }
.flow-row { display: flex; gap: 7px; padding: 4px 4px 4px 0; cursor: pointer; border-radius: 8px; }
.flow-row:hover { background: var(--app-panel-2); }
.flow-rail { width: 12px; flex: none; display: flex; flex-direction: column; align-items: center; padding-top: 4px; }
.flow-dot { width: 9px; height: 9px; border-radius: 50%; background: var(--app-border-strong); flex: none; border: 2px solid var(--app-panel); box-shadow: 0 0 0 1px var(--app-border-strong); }
.flow-row.prog .flow-dot { background: var(--app-accent); box-shadow: 0 0 0 1px var(--app-accent), 0 0 0 3px rgba(46, 107, 230, .12); }
.flow-row.done .flow-dot { background: var(--app-ok); box-shadow: 0 0 0 1px var(--app-ok); }
.flow-row.ready .flow-dot { background: var(--app-warn); box-shadow: 0 0 0 1px var(--app-warn); }
.flow-row.fail .flow-dot { background: var(--app-danger); box-shadow: 0 0 0 1px var(--app-danger); }
.flow-line { flex: 1; width: 1px; background: var(--app-border); margin: 2px 0 -2px; }
.flow-main { flex: 1; min-width: 0; padding-bottom: 2px; }
.flow-title-line { display: flex; align-items: center; gap: 6px; }
.flow-title { font-size: 11.5px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.flow-owner { margin-left: auto; flex: none; display: inline-flex; align-items: center; gap: 4px; font-size: 10px; color: var(--app-text3); max-width: 88px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.flow-owner .mini-av { width: 16px; height: 16px; border-radius: 5px; flex: none; color: #fff; font-size: 8px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center; }
.flow-state { flex: none; font-size: 9.5px; height: 17px; padding: 0 5px; border-radius: 4px; display: inline-flex; align-items: center; background: var(--app-bg-layer-3); color: var(--app-text3); }
.flow-state.done { background: var(--app-ok-weak); color: var(--app-ok-text); }
.flow-state.prog { background: var(--app-info-weak); color: var(--app-accent); }
.flow-state.ready { background: var(--app-warn-weak); color: var(--app-warn-text); }
.flow-state.fail { background: var(--app-danger-weak); color: var(--app-danger-text); }
.flow-result { margin-top: 4px; font-size: 10.5px; color: var(--app-text2); background: var(--app-panel-2); border: 1px solid var(--app-border); border-radius: 6px; padding: 4px 7px; line-height: 1.5; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.mini-feed { flex: none; display: flex; flex-direction: column; gap: 1px; }
.mf-row { display: flex; align-items: flex-start; gap: 6px; padding: 4px 4px; border-radius: 7px; }
.mf-tag { flex: none; height: 15px; padding: 0 5px; border-radius: 4px; font-size: 9px; font-weight: 650; display: inline-flex; align-items: center; margin-top: 1px; }
.mf-tag.msg { background: var(--app-violet-weak); color: var(--app-violet); }
.mf-tag.task { background: var(--app-info-weak); color: var(--app-accent); }
.mf-text { flex: 1; min-width: 0; font-size: 11px; color: var(--app-text2); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.mf-text b { color: var(--app-text); font-weight: 600; }
.mf-time { flex: none; font-size: 9.5px; color: var(--app-text3); margin-top: 1px; }
.avatar { display: inline-flex; align-items: center; justify-content: center; color: #fff; font-weight: 700; }
.av-purple { background: linear-gradient(135deg, #8B7CF6, #6D28D9); }
.av-orange { background: linear-gradient(135deg, #F5A442, #C2761B); }
.av-blue { background: linear-gradient(135deg, #5E93F5, #2A5FE0); }
.av-pink { background: linear-gradient(135deg, #EC6F9E, #B02A5B); }
.av-teal { background: linear-gradient(135deg, #22B8A6, #0E7490); }
</style>
