<template>
  <Teleport to="body">
    <template v-if="teamDrawer.open && selected">
      <div class="md-mask" @click="close"></div>
      <aside class="member-drawer" role="dialog" aria-label="成员会话">
        <div class="md-head">
          <div class="md-head-top">
            <AgentAvatar v-if="agentOf(selected)" :agent="agentOf(selected)" :size="34" />
            <span v-else class="avatar" :class="avatarClass(selectedIndex)">{{ initialOf(selected) }}</span>
            <div class="md-id">
              <div class="md-name">{{ displayNameOf(selected) }}</div>
              <div class="md-role">{{ rootTitle || '本会话' }} · 团队成员</div>
            </div>
            <div class="md-acts">
              <button v-if="isBusy" class="md-btn danger" type="button" :disabled="acting" @click="onInterrupt">叫停</button>
              <button class="md-btn primary" type="button" @click="expand">展开整页 ↗</button>
              <button class="md-x" type="button" title="关闭" aria-label="关闭" @click="close">×</button>
            </div>
          </div>
          <div class="md-tags">
            <span v-if="agentLabel" class="md-tag">智能体 · {{ agentLabel }}</span>
            <span class="md-tag" :class="{ live: liveStatus === 'live' }"><i v-if="liveStatus === 'live'" class="dot"></i>{{ statusText }}</span>
            <span v-if="selectedPending.length" class="md-tag warn">待确认 {{ selectedPending.length }}</span>
          </div>
        </div>

        <div class="md-switcher">
          <button v-for="(m, i) in members" :key="m.sessionId" class="sw" :class="{ on: m.sessionId === teamDrawer.memberSessionId }"
                  type="button" @click="selectMember(m.sessionId)">
            <AgentAvatar v-if="agentOf(m)" :agent="agentOf(m)" :size="16" />
            <span v-else class="mini-av" :class="avatarClass(i)">{{ initialOf(m) }}</span>
            {{ displayNameOf(m) }}
            <span v-if="queuedOf(m.sessionId)" class="sw-badge">{{ queuedOf(m.sessionId) }}</span>
            <span class="sd" :class="memberStateClass(m.state)"></span>
          </button>
        </div>

        <div class="md-body">
          <TeamInboxDock :items="selectedInbox" :loading="inboxLoading" :error="inboxError"
                         :dropping-id="droppingId" @drop="onDropInbox" @retry="onRetryInbox" />
          <div v-if="selectedPending.length" class="md-pending">
            <div class="md-pending-top">
              <span class="ap-ic">!</span>
              <div class="md-pending-main">
                <div class="md-pending-t">待确认 · {{ toolLabel(selectedPending[0].tool || '', selectedPending[0].label) }}</div>
                <div v-if="selectedPending[0].hint || selectedPending[0].reason" class="md-pending-s">{{ selectedPending[0].hint || selectedPending[0].reason }}</div>
              </div>
              <button class="md-btn warn" type="button" @click="expand">展开处理</button>
            </div>
            <pre v-if="selectedPending[0].args" class="md-pending-args">{{ previewArgs(selectedPending[0].args) }}</pre>
          </div>

          <div v-if="currentTask" class="md-task-card">
            <div class="md-task-top">
              <span class="task-state" :class="taskStateClass(currentTask.state)">{{ taskStateLabel(currentTask.state) }}</span>
              <span class="md-task-t">当前任务 · {{ currentTask.subject }}</span>
            </div>
            <div v-if="currentTask.result" class="md-task-res">{{ currentTask.result }}</div>
            <div v-else-if="currentStepText" class="md-task-res">{{ currentStepText }}</div>
          </div>

          <div class="md-chat">
            <div ref="msgBox" class="md-msgs">
              <div v-if="loadingHistory && !allMessages.length" class="md-empty">加载中…</div>
              <div v-else-if="!allMessages.length" class="md-empty">还没有对话</div>
              <template v-for="(m, i) in allMessages" :key="i">
                <div v-if="m.role === 'user'" class="md-u">{{ m.content }}</div>
                <div v-else class="md-a">
                  <div class="md-a-name">{{ displayNameOf(selected) }} · 成员会话</div>
                  <div v-for="(t, ti) in (m.toolCalls || [])" :key="ti" class="tool-card">
                    <span class="ok" :class="t.status || ''">{{ t.status === 'error' || t.status === 'denied' ? '×' : '✓' }}</span>
                    <span>{{ toolLabel(t.name || '', t.label) || '工具调用' }}</span>
                  </div>
                  <div class="md-a-text">{{ m.content }}<span v-if="m.live && m.loading" class="cursor"></span></div>
                </div>
              </template>
            </div>
            <div class="md-input">
              <div class="md-input-box">
                <input v-model="input" :disabled="!selected" :placeholder="'给' + displayNameOf(selected) + '发消息…'" @keyup.enter="onSend" />
                <button class="md-send" type="button" :disabled="!input.trim() || sending" @click="onSend">{{ sending ? '…' : '发送' }}</button>
              </div>
            </div>
          </div>
        </div>
        <div class="md-foot"><button type="button" @click="expand">在主会话中展开整页 ↗</button></div>
      </aside>
    </template>
  </Teleport>
</template>

<script setup>
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import * as api from '../../api'
import AgentAvatar from '../AgentAvatar.vue'
import TeamInboxDock from './TeamInboxDock.vue'
import { subscribeMemberLive } from '../../api'
import { createMemberLive } from '../../chat/memberLive.js'
import { createMemberLiveState } from '../../chat/memberLiveState.js'
import { toolLabel } from '../../chat/projections'
import {
  teamDrawer, teamStateOf, loadTeam, closeMemberDrawer, sendTeamMsg, interruptTeamMember,
  dropInboxItem
} from '../../chat/teamStore'
import {
  displayNameOf, initialOf, agentOfMember, avatarAgentOfMember, pendingOfMember, currentTaskOf, latestEventForTask
} from '../../chat/teamView.js'
import {
  memberStateLabel, memberStateClass, memberIsBusy, taskStateLabel, taskStateClass, avatarClass
} from '../../chat/teamStatus.js'

const props = defineProps({
  agents: { type: Array, default: () => [] },
  rootTitle: { type: String, default: '' }
})
const router = useRouter()

const state = computed(() => (teamDrawer.rootId ? teamStateOf(teamDrawer.rootId) : null))
const members = computed(() => (state.value && Array.isArray(state.value.members)) ? state.value.members : [])
const pending = computed(() => (state.value && Array.isArray(state.value.pending)) ? state.value.pending : [])
const feed = computed(() => (state.value && Array.isArray(state.value.feed)) ? state.value.feed : [])
const inbox = computed(() => (state.value && Array.isArray(state.value.inbox)) ? state.value.inbox : [])
const inboxError = computed(() => (state.value && state.value.inboxError) || '')
const inboxLoading = computed(() => !(state.value && state.value.loaded))
const droppingId = ref('')
const queuedOf = sid => inbox.value.filter(i => i && i.status === 'QUEUED' && i.memberSessionId === sid).length
const selectedInbox = computed(() => {
  const sid = selected.value && selected.value.sessionId
  return sid ? inbox.value.filter(i => i && i.memberSessionId === sid) : []
})
const selected = computed(() => members.value.find(m => m.sessionId === teamDrawer.memberSessionId) || null)
const selectedIndex = computed(() => {
  const i = members.value.findIndex(m => selected.value && m.sessionId === selected.value.sessionId)
  return i < 0 ? 0 : i
})
const selectedPending = computed(() => pendingOfMember(selected.value, pending.value))
const currentTask = computed(() => currentTaskOf(selected.value, state.value && state.value.tasks))
const currentStepText = computed(() => {
  const ev = currentTask.value ? latestEventForTask(currentTask.value.id, feed.value) : null
  return ev && ev.detail ? ev.detail : ''
})
const agentObj = computed(() => agentOfMember(selected.value, props.agents))
const agentLabel = computed(() => {
  if (!selected.value) return ''
  const name = selected.value.agentName || (agentObj.value && agentObj.value.name) || ''
  return name && name !== displayNameOf(selected.value) ? name : ''
})
const isBusy = computed(() => memberIsBusy(selected.value && selected.value.state))
const statusText = computed(() => {
  if (liveStatus.value === 'live') return '直播中'
  if (liveStatus.value === 'reconnecting') return '重连中…'
  return selected.value ? memberStateLabel(selected.value.state) : ''
})

const history = ref([])
const liveMsgs = ref([])
const loadingHistory = ref(false)
const liveStatus = ref('')
const input = ref('')
const sending = ref(false)
const acting = ref(false)
const msgBox = ref(null)
const allMessages = computed(() => [...history.value, ...liveMsgs.value])

let live = null
const liveState = createMemberLiveState({
  appendMessage: m => { liveMsgs.value = [m]; scrollSoon() },
  reload: sid => { liveMsgs.value = []; loadHistory(sid) },
  onScroll: () => { scrollSoon() },
  setTodos: () => {}
})

function scrollSoon () {
  nextTick(() => { if (msgBox.value) msgBox.value.scrollTop = msgBox.value.scrollHeight })
}

function agentOf (m) { return avatarAgentOfMember(m, props.agents) }
function previewArgs (args) {
  const s = String(args || '').replace(/\s+/g, ' ').trim()
  return s.length > 220 ? s.slice(0, 220) + '…' : s
}

async function loadHistory (sid) {
  if (!sid || !teamDrawer.rootId) return
  loadingHistory.value = true
  try {
    const res = await api.getTeamMemberHistory(teamDrawer.rootId, sid)
    if (sid === teamDrawer.memberSessionId) { history.value = Array.isArray(res) ? res : []; scrollSoon() }
  } catch (e) {
    if (sid === teamDrawer.memberSessionId) history.value = []
  } finally {
    if (sid === teamDrawer.memberSessionId) loadingHistory.value = false
  }
}

function stopLive () {
  if (live) { try { live.stop() } catch (e) { /* 已停止 */ } live = null }
  liveStatus.value = ''
}

function startLive (sid) {
  stopLive()
  if (!sid) return
  live = createMemberLive({
    subscribe: (id, opts) => subscribeMemberLive(id, opts),
    onFrame: (cb, content) => liveState.onFrame(cb, content),
    onSnapshot: (snap, id) => liveState.applySnapshot(snap, id),
    onEnd: reason => {
      liveStatus.value = 'closed'
      live = null
      if (liveState.current()) liveState.finish(reason || 'live-done')
    },
    onStatus: st => { liveStatus.value = st },
    setTimer: (fn, ms) => setTimeout(fn, ms),
    clearTimer: t => clearTimeout(t),
    onWarn: () => {}
  })
  live.start(sid)
}

function selectMember (sid) {
  if (!sid || sid === teamDrawer.memberSessionId) return
  teamDrawer.memberSessionId = sid
}

function close () {
  stopLive()
  closeMemberDrawer()
}

function expand () {
  const m = selected.value
  if (!m) return
  const root = teamDrawer.rootId
  close()
  router.push({ path: '/chat', query: { sid: m.sessionId, teamRoot: root, memberName: displayNameOf(m) } }).catch(() => {})
}

async function onSend () {
  const text = input.value.trim()
  if (!text || !selected.value || sending.value) return
  sending.value = true
  try {
    const busy = isBusy.value
    await sendTeamMsg(teamDrawer.rootId, selected.value, text)
    input.value = ''
    message.success(busy ? '已进入收件箱，本轮结束后处理' : '已唤醒成员')
  } catch (e) {
    message.error('发送失败：成员未收到')
  } finally {
    sending.value = false
  }
}

async function onDropInbox (it) {
  if (!it || !it.id || droppingId.value) return
  droppingId.value = it.id
  try {
    const ok = await dropInboxItem(teamDrawer.rootId, it.id)
    if (ok) message.success('已取消，将不会被模型读到')
    else message.warning('该条已不在排队中')
  } catch (e) {
    message.error('取消失败，请重试')
  } finally {
    droppingId.value = ''
  }
}
async function onRetryInbox () {
  await loadTeam(teamDrawer.rootId, { force: true })
}

async function onInterrupt () {
  if (!selected.value || acting.value) return
  acting.value = true
  try {
    await interruptTeamMember(teamDrawer.rootId, selected.value.sessionId)
    message.success('已叫停该成员当前轮')
  } catch (e) {
    message.error('叫停失败')
  } finally {
    acting.value = false
  }
}

watch(() => [teamDrawer.open, teamDrawer.memberSessionId, teamDrawer.rootId], ([open, sid, root]) => {
  if (open && root && sid) {
    loadTeam(root)
    history.value = []
    liveMsgs.value = []
    input.value = ''
    loadHistory(sid)
    startLive(sid)
  } else {
    stopLive()
    history.value = []
    liveMsgs.value = []
  }
}, { immediate: true })

// 成员状态由团队事件推送驱动：空闲→执行中时重挂直播台（否则发消息唤醒后等不到直播），
// 执行中→空闲且没接上直播时按历史对齐一次；不再用固定延时重拉。
watch(() => [teamDrawer.open, selected.value && selected.value.sessionId, isBusy.value],
  ([open, sid, busy], old) => {
    if (!open || !sid) return
    if (busy && !live) startLive(sid)
    else if (!busy && old && old[1] === sid && old[2] && !live) loadHistory(sid)
  }, { immediate: true })

onUnmounted(() => stopLive())
</script>

<style scoped>
.sw-badge { display: inline-flex; align-items: center; justify-content: center; min-width: 16px; height: 16px; padding: 0 4px; border-radius: 999px; background: var(--app-warn-weak, #faf3e6); color: var(--app-warn-text, #a3691b); font-size: 10px; font-weight: 700; }
.md-mask { position: fixed; inset: 0; z-index: 110; background: rgba(16, 24, 40, .28); }
.member-drawer { position: fixed; top: 0; right: 0; bottom: 0; width: 480px; z-index: 111; background: var(--app-panel);
  border-left: 1px solid var(--app-border); box-shadow: -12px 0 32px rgba(16, 24, 40, .16); display: flex; flex-direction: column; }
.md-head { flex: none; padding: 12px 14px 10px; border-bottom: 1px solid var(--app-border); background: var(--app-panel); }
.md-head-top { display: flex; align-items: center; gap: 9px; }
.avatar { width: 34px; height: 34px; border-radius: 10px; flex: none; display: flex; align-items: center; justify-content: center; color: #fff; font-size: 13px; font-weight: 700; }
.md-id { min-width: 0; flex: 1; }
.md-name { font-size: 14px; font-weight: 650; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.md-role { font-size: 10.5px; color: var(--app-text3); margin-top: 1px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.md-acts { margin-left: auto; display: flex; align-items: center; gap: 5px; flex: none; }
.md-btn { height: 26px; padding: 0 8px; border-radius: 7px; border: 1px solid var(--app-border); background: var(--app-panel); color: var(--app-text2); font-size: 11px; display: inline-flex; align-items: center; gap: 4px; cursor: pointer; white-space: nowrap; }
.md-btn.danger { border-color: var(--app-danger-border); color: var(--app-danger-text); background: var(--app-danger-weak); }
.md-btn.primary { border-color: var(--app-violet-border); color: var(--app-violet-text); background: var(--app-violet-weak); font-weight: 600; }
.md-btn.warn { border-color: var(--app-warn-border); color: var(--app-warn-text); background: var(--app-warn-weak); font-weight: 600; flex: none; }
.md-btn:disabled { opacity: .55; cursor: default; }
.md-x { width: 26px; height: 26px; border: none; border-radius: 7px; background: transparent; color: var(--app-text3); font-size: 17px; padding: 0; cursor: pointer; }
.md-tags { display: flex; flex-wrap: wrap; gap: 5px; margin-top: 9px; }
.md-tag { display: inline-flex; align-items: center; gap: 4px; height: 22px; padding: 0 7px; border-radius: 6px; background: var(--app-panel-2); border: 1px solid var(--app-border); font-size: 10px; color: var(--app-text2); }
.md-tag.live { background: var(--app-ok-weak); border-color: var(--app-ok-border); color: var(--app-ok-text); }
.md-tag.warn { background: var(--app-warn-weak); border-color: var(--app-warn-border); color: var(--app-warn-text); }
.md-tag .dot { width: 6px; height: 6px; border-radius: 50%; background: var(--app-ok); }
.md-switcher { display: flex; align-items: center; gap: 4px; padding: 8px 14px; border-bottom: 1px solid var(--app-border); flex: none; overflow-x: auto; }
.sw { display: inline-flex; align-items: center; gap: 4px; height: 26px; padding: 0 7px; border-radius: 7px; border: 1px solid var(--app-border); background: var(--app-panel); font-size: 10.5px; color: var(--app-text2); flex: none; white-space: nowrap; cursor: pointer; }
.sw.on { border-color: var(--app-violet-border); background: var(--app-violet-weak); color: var(--app-violet-text); font-weight: 650; }
.sw .mini-av { width: 16px; height: 16px; border-radius: 4px; display: inline-flex; align-items: center; justify-content: center; color: #fff; font-size: 8px; font-weight: 700; }
.sw .sd { width: 5px; height: 5px; border-radius: 50%; background: var(--app-border-strong); flex: none; }
.sw .sd.run, .sw .sd.wait { background: var(--app-ok); }
.sw .sd.stop { background: var(--app-danger-text); }
.sw .sd.susp { background: var(--app-text3); }
.md-body { flex: 1; min-height: 0; overflow: hidden; display: flex; flex-direction: column; gap: 10px; padding: 12px 14px; background: var(--app-bg); }
.md-pending { flex: none; background: var(--app-warn-weak); border: 1px solid var(--app-warn-border); border-radius: 10px; padding: 9px 10px; }
.md-pending-top { display: flex; align-items: center; gap: 8px; }
.ap-ic { width: 24px; height: 24px; border-radius: 7px; background: var(--app-warn-weak); color: var(--app-warn-text); display: flex; align-items: center; justify-content: center; font-weight: 800; font-size: 12px; flex: none; }
.md-pending-main { min-width: 0; flex: 1; }
.md-pending-t { font-size: 11.5px; font-weight: 650; color: var(--app-warn-text); }
.md-pending-s { font-size: 10px; color: var(--app-warn-text); margin-top: 1px; }
.md-pending-args { margin: 7px 0 0; padding: 6px 8px; border-radius: 6px; background: var(--app-panel-2); border: 1px solid var(--app-warn-border); font-size: 10px; color: var(--app-warn-text); line-height: 1.5; white-space: pre-wrap; word-break: break-word; max-height: 82px; overflow: auto; font-family: var(--mono, ui-monospace, monospace); }
.md-task-card { flex: none; background: var(--app-panel); border: 1px solid var(--app-border); border-radius: 10px; padding: 9px 11px; }
.md-task-top { display: flex; align-items: center; gap: 6px; }
.md-task-t { font-size: 11.5px; font-weight: 650; }
.task-state { font-size: 9.5px; padding: 0 6px; height: 17px; border-radius: 4px; display: inline-flex; align-items: center; background: var(--app-bg-layer-3); color: var(--app-text3); flex: none; }
.task-state.done { background: var(--app-ok-weak); color: var(--app-ok-text); }
.task-state.prog { background: var(--app-info-weak); color: var(--app-accent); }
.task-state.ready { background: var(--app-warn-weak); color: var(--app-warn-text); }
.task-state.fail { background: var(--app-danger-weak); color: var(--app-danger-text); }
.md-task-res { margin-top: 5px; font-size: 10.5px; color: var(--app-text2); line-height: 1.55; white-space: pre-wrap; word-break: break-word; }
.md-chat { flex: 1; min-height: 0; background: var(--app-panel); border: 1px solid var(--app-border); border-radius: 10px; display: flex; flex-direction: column; overflow: hidden; }
.md-msgs { flex: 1; overflow: auto; padding: 10px; display: flex; flex-direction: column; gap: 10px; }
.md-empty { padding: 26px 10px; text-align: center; font-size: 11.5px; color: var(--app-text3); }
.md-u { align-self: flex-end; max-width: 88%; background: var(--app-accent-weak); border: 1px solid var(--app-accent-border); border-radius: 10px 10px 4px 10px; padding: 7px 9px; font-size: 11.5px; line-height: 1.65; white-space: pre-wrap; word-break: break-word; }
.md-a-name { font-size: 10px; color: var(--app-text3); margin-bottom: 2px; }
.md-a-text { font-size: 11.5px; line-height: 1.7; white-space: pre-wrap; word-break: break-word; }
.tool-card { display: inline-flex; align-items: center; gap: 5px; margin: 2px 0 5px; padding: 4px 7px; border: 1px solid var(--app-border); border-radius: 6px; background: var(--app-panel-2); font-size: 10px; color: var(--app-text2); }
.tool-card .ok { color: var(--app-ok-text); font-weight: 700; }
.tool-card .ok.error, .tool-card .ok.denied { color: var(--app-danger-text); }
.cursor { display: inline-block; width: 2px; height: 12px; background: var(--app-accent); vertical-align: -2px; margin-left: 1px; animation: blink 1s steps(2, start) infinite; }
@keyframes blink { to { visibility: hidden; } }
.md-input { flex: none; border-top: 1px solid var(--app-border); padding: 8px; }
.md-input-box { display: flex; align-items: center; gap: 6px; }
.md-input-box input { flex: 1; min-width: 0; height: 30px; border: 1px solid var(--app-border-strong); border-radius: 8px; padding: 0 9px; font-size: 11.5px; outline: none; background: var(--app-panel); color: var(--app-text); }
.md-input-box input:focus { border-color: var(--app-violet); box-shadow: 0 0 0 2px var(--app-violet-weak); }
.md-send { height: 30px; padding: 0 11px; border-radius: 8px; border: 1px solid var(--app-violet-border); background: var(--app-violet-weak); color: var(--app-violet-text); font-size: 11.5px; font-weight: 650; cursor: pointer; flex: none; }
.md-send:disabled { opacity: .55; cursor: default; }
.md-foot { flex: none; padding: 8px 14px 12px; background: var(--app-panel); border-top: 1px solid var(--app-border); display: flex; justify-content: center; }
.md-foot button { border: none; background: transparent; color: var(--app-violet); font-size: 11px; font-weight: 600; cursor: pointer; }
.mini-av { display: inline-flex; align-items: center; justify-content: center; color: #fff; font-size: 8px; font-weight: 700; }
.av-purple { background: linear-gradient(135deg, #8B7CF6, #6D28D9); }
.av-orange { background: linear-gradient(135deg, #F5A442, #C2761B); }
.av-blue { background: linear-gradient(135deg, #5E93F5, #2A5FE0); }
.av-pink { background: linear-gradient(135deg, #EC6F9E, #B02A5B); }
.av-teal { background: linear-gradient(135deg, #22B8A6, #0E7490); }
@media (max-width: 560px) {
  .member-drawer { width: 100%; }
}
</style>
