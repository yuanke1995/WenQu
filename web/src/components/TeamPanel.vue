<template>
  <div class="team-panel">
    <header class="tp-head">
      <div class="tp-head-l">
        <span class="tp-ic">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <circle cx="9" cy="8" r="3" /><path d="M3 20c0-3 2.7-5 6-5s6 2 6 5" /><circle cx="17" cy="9" r="2" /><path d="M16 20c0-2 1.5-3.5 3.5-3.5S23 18 23 20" />
          </svg>
        </span>
        <div class="tp-title">智能体团队</div>
      </div>
      <div class="tp-head-r">
        <button class="tp-switch" :class="{ off: !enabled }" type="button"
                :title="enabled ? '关闭智能体团队' : '开启智能体团队'" :aria-label="enabled ? '关闭智能体团队' : '开启智能体团队'"
                @click="onToggle(!enabled)"></button>
        <button v-if="closable" class="tp-close" type="button" title="关闭" aria-label="关闭" @click="$emit('close')">×</button>
      </div>
    </header>

    <div v-if="!ready" class="tp-off"><div class="tp-off-s">加载中…</div></div>
    <div v-else-if="!enabled" class="tp-off">
      <div class="tp-off-ic">◎</div>
      <div class="tp-off-t">团队未开启</div>
      <button class="tp-off-btn" type="button" @click="onToggle(true)">开启智能体团队</button>
    </div>

    <template v-else>
      <TeamMissionHeader :session-title="sessionTitle || '本会话'" :summary="summary" :pending="pending" @open-pending="onOpenPending" />

      <div class="itabs">
        <button v-for="t in tabs" :key="t.key" class="itab" :class="{ on: tab === t.key }" type="button" @click="tab = t.key">
          {{ t.label }}<span v-if="t.n !== undefined" class="n">{{ t.n }}</span>
        </button>
      </div>

      <TeamOverviewTab v-if="tab === 'overview'" :members="members" :tasks="tasks" :pending="pending" :feed="feed" :agents="agents"
                       @open-member="onOpenMember" @interrupt="onInterrupt" @open-task="openTask" @open-dag="dagOpen = true" @open-tab="tab = $event" />
      <TeamMemberTab v-else-if="tab === 'members'" :session-title="sessionTitle" :agent-name="agentName" :agent="agent"
                     :members="members" :tasks="tasks" :pending="pending" :feed="feed" :agents="agents" :msg="msg"
                     :inbox="inbox" :inbox-loading="!ready" :inbox-error="inboxError" :dropping-id="droppingInboxId"
                     @open-member="onOpenMember" @interrupt="onInterrupt" @delegate="onDelegate"
                     @drop-inbox="onDropInbox" @retry-inbox="onRetryInbox" />
      <TeamTaskTab v-else-if="tab === 'tasks'" :tasks="tasks" :members="members"
                   @open-task="openTask" @open-dag="dagOpen = true" />
      <TeamFeedTab v-else-if="tab === 'feed'" :feed="feed" :members="members" :tasks="tasks"
                   @open-member="onOpenMember" @open-task="openTask" />

      <div class="quick-send">
        <a-dropdown :trigger="['click']" placement="topLeft">
          <button class="fs-sel" type="button" :disabled="!members.length">
            <span v-if="targetMember" class="mini-av" :class="avatarClass(memberIndex(targetMember))">{{ initialOf(targetMember) }}</span>
            <span class="sel-name">{{ targetMember ? displayNameOf(targetMember) : '暂无成员' }}</span>
            <span class="caret">▾</span>
          </button>
          <template #overlay>
            <a-menu @click="onPickTarget">
              <a-menu-item v-for="(m, i) in members" :key="m.sessionId">
                <span class="menu-ar">
                  <span class="mini-av" :class="avatarClass(i)">{{ initialOf(m) }}</span>
                  <span>{{ displayNameOf(m) }}</span>
                  <span class="sd" :class="memberStateClass(m.state)"></span>
                </span>
              </a-menu-item>
            </a-menu>
          </template>
        </a-dropdown>
        <input v-model="quickText" class="fs-inp" :disabled="!members.length" placeholder="发给成员…" @keyup.enter="sendQuick" />
        <button class="fs-btn" type="button" :disabled="!quickText.trim() || !targetMember || sending" @click="sendQuick">{{ sending ? '…' : '发送' }}</button>
      </div>
    </template>

    <a-modal v-model:open="taskOpen" :title="taskDetail ? taskDetail.subject : '任务'" :footer="null" width="560px">
      <template v-if="taskDetail">
        <TeamTaskDetail :task="taskDetail" :members="members" :events="taskEvents" :loading="taskEventsLoading"
                        @open-member="onOpenOwner" />
        <div class="task-actions">
          <button v-if="ownerMember" class="btn primary" type="button" @click="onOpenOwner(ownerMember)">查看负责人会话</button>
          <button v-if="ownerMember" class="btn" type="button" :disabled="nudging" @click="nudgeOwner">催办</button>
          <button class="btn" type="button" @click="taskOpen = false">关闭</button>
        </div>
      </template>
    </a-modal>

    <a-modal v-model:open="dagOpen" title="任务图 · 本会话" :footer="null" width="min(1120px, 94vw)" :body-style="{ padding: '0' }">
      <TaskDagBoard :session-id="sessionId" :nodes="tasks.nodes" :edges="tasks.edges" :members="members" @open-member="onOpenMemberByName" />
    </a-modal>
  </div>
</template>

<script setup>
import { computed, inject, onMounted, ref, watch } from 'vue'
import { Modal, message } from 'ant-design-vue'
import * as api from '../api'
import TaskDagBoard from './TaskDagBoard.vue'
import TeamMissionHeader from './team/TeamMissionHeader.vue'
import TeamOverviewTab from './team/TeamOverviewTab.vue'
import TeamMemberTab from './team/TeamMemberTab.vue'
import TeamTaskTab from './team/TeamTaskTab.vue'
import TeamFeedTab from './team/TeamFeedTab.vue'
import TeamTaskDetail from './team/TeamTaskDetail.vue'
import { teamStateOf, useTeamSync, toggleTeam, sendTeamMsg, interruptTeamMember, openMemberDrawer, dropInboxItem, loadTeam } from '../chat/teamStore'
import { teamSummary, displayNameOf, initialOf, memberKeys } from '../chat/teamView.js'
import { memberIsBusy, memberStateClass, avatarClass } from '../chat/teamStatus.js'
import { getCachedAgents, loadAgentsShared } from '../chat/teamPanelCache'
import { uidSync } from '../utils/auth'

const props = defineProps({
  sessionId: { type: String, default: '' },
  sessionTitle: { type: String, default: '' },
  agentName: { type: String, default: '' },
  agent: { type: Object, default: null },
  agents: { type: Array, default: () => [] },
  msg: { type: Object, default: null },
  closable: { type: Boolean, default: false }
})
defineEmits(['close'])
const chat = inject('chatCtx', null)

const sid = computed(() => props.sessionId || '')
useTeamSync(sid)
const st = computed(() => teamStateOf(sid.value))
const ready = computed(() => !!(st.value && st.value.ready))
const enabled = computed(() => !!(st.value && st.value.enabled))
const members = computed(() => (st.value && Array.isArray(st.value.members)) ? st.value.members : [])
const tasks = computed(() => (st.value && st.value.tasks) || { nodes: [], edges: [] })
const pending = computed(() => (st.value && Array.isArray(st.value.pending)) ? st.value.pending : [])
const feed = computed(() => (st.value && Array.isArray(st.value.feed)) ? st.value.feed : [])
const inbox = computed(() => (st.value && Array.isArray(st.value.inbox)) ? st.value.inbox : [])
const inboxError = computed(() => (st.value && st.value.inboxError) || '')
const droppingInboxId = ref('')
const summary = computed(() => teamSummary(members.value, tasks.value, pending.value))

const extraAgents = ref(getCachedAgents(uidSync()))
const agents = computed(() => [...(props.agents || []), ...(extraAgents.value || [])])

const tab = ref('overview')
const tabs = computed(() => [
  { key: 'overview', label: '总览' },
  { key: 'members', label: '成员', n: members.value.length },
  { key: 'tasks', label: '任务', n: tasks.value.length },
  { key: 'feed', label: '动态' }
])

const targetId = ref('')
function defaultTarget () {
  return members.value.find(m => memberIsBusy(m.state)) || members.value[0] || null
}
const targetMember = computed(() => members.value.find(m => m.sessionId === targetId.value) || defaultTarget())
watch(members, list => {
  if (!list.length) { targetId.value = ''; return }
  if (!list.some(m => m.sessionId === targetId.value)) {
    const def = list.find(m => memberIsBusy(m.state)) || list[0]
    targetId.value = def ? def.sessionId : ''
  }
}, { immediate: true })
const quickText = ref('')
const sending = ref(false)
function memberIndex (m) {
  const i = members.value.findIndex(x => m && x.sessionId === m.sessionId)
  return i < 0 ? 0 : i
}
function onPickTarget ({ key }) { targetId.value = key }
async function sendQuick () {
  const text = quickText.value.trim()
  if (!text || !targetMember.value || sending.value) return
  sending.value = true
  try {
    const busy = memberIsBusy(targetMember.value.state)
    await sendTeamMsg(props.sessionId, targetMember.value, text)
    quickText.value = ''
    message.success(busy ? '已进入收件箱，本轮结束后处理' : '已唤醒成员')
  } catch (e) {
    message.error('发送失败：成员未收到')
  } finally {
    sending.value = false
  }
}

async function onDropInbox (it) {
  if (!it || !it.id || droppingInboxId.value) return
  droppingInboxId.value = it.id
  try {
    const ok = await dropInboxItem(props.sessionId, it.id)
    if (ok) message.success('已取消，将不会被模型读到')
    else message.warning('该条已不在排队中')
  } catch (e) {
    message.error('取消失败，请重试')
  } finally {
    droppingInboxId.value = ''
  }
}
async function onRetryInbox () {
  await loadTeam(props.sessionId, { force: true })
}

function onToggle (next) {
  if (next === enabled.value) return
  const busy = members.value.filter(m => memberIsBusy(m.state)).length
  const doToggle = async () => {
    try {
      await toggleTeam(props.sessionId, next)
    } catch (e) {
      message.error('团队开关设置失败')
    }
  }
  if (!next && (busy > 0 || pending.value.length > 0)) {
    Modal.confirm({
      title: '关闭智能体团队？',
      content: `当前有 ${busy || 1} 位成员在执行。已派成员与任务会保留，可随时重新开启。`,
      okText: '关闭团队',
      okType: 'danger',
      cancelText: '取消',
      onOk: doToggle
    })
    return
  }
  doToggle()
}

function onOpenMember (m) { if (m) openMemberDrawer(props.sessionId, m.sessionId) }
function onOpenMemberByName (name) {
  const m = members.value.find(x => memberKeys(x).includes(name) || displayNameOf(x) === name)
  if (m) openMemberDrawer(props.sessionId, m.sessionId)
}
function onOpenPending () {
  const first = pending.value[0]
  if (first) openMemberDrawer(props.sessionId, first.memberSessionId)
}
async function onInterrupt (m) {
  if (!m) return
  try {
    await interruptTeamMember(props.sessionId, m.sessionId)
    message.success('已叫停该成员当前轮')
  } catch (e) {
    message.error('叫停失败')
  }
}
function onDelegate () {
  if (!chat) return
  if (!String(chat.text || '').trim()) {
    chat.text = '请把这件事拆成几步，派成员并行处理：'
  }
}

const taskOpen = ref(false)
const dagOpen = ref(false)
const taskDetail = ref(null)
const taskEvents = ref([])
const taskEventsLoading = ref(false)
const nudging = ref(false)
const ownerMember = computed(() => {
  const name = taskDetail.value && taskDetail.value.ownerName
  if (!name) return null
  return members.value.find(m => memberKeys(m).includes(name)) || null
})
async function openTask (node) {
  taskDetail.value = { ...node }
  taskEvents.value = []
  taskOpen.value = true
  taskEventsLoading.value = true
  try {
    const res = await api.getTeamTaskEvents(props.sessionId, node.id)
    if (taskDetail.value && taskDetail.value.id === node.id) taskEvents.value = Array.isArray(res) ? res : []
  } catch (e) {
    if (taskDetail.value && taskDetail.value.id === node.id) taskEvents.value = []
  } finally {
    taskEventsLoading.value = false
  }
}
function onOpenOwner (m) {
  if (!m) return
  taskOpen.value = false
  openMemberDrawer(props.sessionId, m.sessionId)
}
async function nudgeOwner () {
  if (!ownerMember.value || nudging.value) return
  nudging.value = true
  try {
    await sendTeamMsg(props.sessionId, ownerMember.value, `请同步一下「${taskDetail.value.subject}」的进展`)
    message.success('已发给负责人')
  } catch (e) {
    message.error('发送失败：成员未收到')
  } finally {
    nudging.value = false
  }
}

onMounted(() => {
  loadAgentsShared(uidSync(), {
    listAgents: () => api.listAgents(),
    listConsultable: () => api.listConsultableAgents()
  }).then(arr => { if (arr && arr.length) extraAgents.value = arr }).catch(() => {})
})
</script>

<style scoped>
.team-panel { display: flex; flex-direction: column; gap: 9px; flex: 1; min-height: 0; padding: 2px 0 0; }
.tp-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 0 2px; flex: none; }
.tp-head-l { display: flex; align-items: center; gap: 10px; min-width: 0; }
.tp-ic { width: 32px; height: 32px; flex: none; border-radius: 9px; display: flex; align-items: center; justify-content: center; background: linear-gradient(135deg, #8B7CF6, #6D28D9); color: #fff; box-shadow: 0 2px 6px rgba(109, 40, 217, .28); }
.tp-ic svg { width: 18px; height: 18px; }
.tp-title { font-size: 14px; font-weight: 650; letter-spacing: -.01em; }
.tp-switch { width: 36px; height: 20px; border-radius: 10px; background: var(--app-accent); position: relative; flex: none; border: none; padding: 0; cursor: pointer; }
.tp-switch::after { content: ''; position: absolute; top: 2px; right: 2px; width: 16px; height: 16px; border-radius: 50%; background: #fff; box-shadow: 0 1px 2px rgba(0, 0, 0, .18); }
.tp-switch.off { background: var(--app-border-strong); }
.tp-switch.off::after { right: auto; left: 2px; }
.tp-head-r { display: flex; align-items: center; gap: 6px; flex: none; }
.tp-close { width: 26px; height: 26px; border: none; border-radius: 7px; background: transparent; color: var(--app-text3); font-size: 17px; padding: 0; cursor: pointer; }
.tp-off { border: 1px dashed var(--app-border); border-radius: 12px; padding: 24px 16px; text-align: center; background: var(--app-panel); }
.tp-off-ic { font-size: 22px; color: var(--app-violet-text); }
.tp-off-t { font-size: 13px; font-weight: 600; margin-top: 4px; }
.tp-off-s { font-size: 11.5px; color: var(--app-text3); }
.tp-off-btn { margin-top: 12px; height: 30px; padding: 0 14px; border-radius: 8px; border: 1px solid var(--app-violet-border); background: var(--app-violet-weak); color: var(--app-violet-text); font-size: 12px; font-weight: 600; cursor: pointer; }
.itabs { flex: none; display: flex; gap: 2px; background: var(--app-panel-3); border-radius: 9px; padding: 2px; }
.itab { flex: 1; height: 26px; border: none; background: transparent; border-radius: 7px; font-size: 11.5px; color: var(--app-text2); display: inline-flex; align-items: center; justify-content: center; gap: 4px; cursor: pointer; }
.itab .n { font-size: 10px; color: var(--app-text3); }
.itab.on { background: var(--app-panel); color: var(--app-text); font-weight: 650; box-shadow: 0 1px 2px rgba(16, 24, 40, .08); }
.itab.on .n { color: var(--app-violet); }
.quick-send { flex: none; display: flex; align-items: center; gap: 6px; padding: 6px 8px; border: 1px solid var(--app-border); border-radius: 10px; background: var(--app-panel); margin-top: auto; }
.fs-sel { flex: none; height: 26px; max-width: 132px; border: 1px solid var(--app-border); border-radius: 7px; background: var(--app-panel-2); display: inline-flex; align-items: center; gap: 5px; padding: 0 5px; font-size: 10.5px; color: var(--app-text2); cursor: pointer; }
.fs-sel .mini-av { width: 16px; height: 16px; border-radius: 4px; display: inline-flex; align-items: center; justify-content: center; color: #fff; font-size: 8px; font-weight: 700; flex: none; }
.fs-sel .sel-name { min-width: 0; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.fs-sel .caret { margin-left: auto; font-size: 9px; color: var(--app-text3); }
.fs-inp { flex: 1; min-width: 0; height: 26px; border: 1px solid var(--app-border); border-radius: 7px; padding: 0 8px; font-size: 11px; background: var(--app-panel); color: var(--app-text); outline: none; }
.fs-inp::placeholder { color: var(--app-text3); }
.fs-btn { flex: none; height: 26px; padding: 0 10px; border-radius: 7px; border: 1px solid var(--app-violet-border); background: var(--app-violet-weak); color: var(--app-violet-text); font-size: 11px; font-weight: 650; cursor: pointer; }
.fs-btn:disabled { opacity: .55; cursor: default; }
.menu-ar { display: inline-flex; align-items: center; gap: 6px; }
.menu-ar .mini-av { width: 18px; height: 18px; border-radius: 5px; display: inline-flex; align-items: center; justify-content: center; color: #fff; font-size: 9px; font-weight: 700; }
.menu-ar .sd { width: 6px; height: 6px; border-radius: 50%; background: var(--app-border-strong); }
.menu-ar .sd.run, .menu-ar .sd.wait { background: var(--app-ok); }
.menu-ar .sd.stop { background: var(--app-danger-text); }
.menu-ar .sd.susp { background: var(--app-text3); }
.task-actions { display: flex; gap: 8px; justify-content: flex-end; padding-top: 14px; margin-top: 14px; border-top: 1px solid var(--app-border); }
.btn { height: 30px; padding: 0 12px; border-radius: 7px; border: 1px solid var(--app-border-strong); background: var(--app-panel); color: var(--app-text2); font-size: 12px; cursor: pointer; }
.btn.primary { border-color: var(--app-violet-border); background: var(--app-violet-weak); color: var(--app-violet-text); font-weight: 600; }
.btn:disabled { opacity: .55; cursor: default; }
.av-purple { background: linear-gradient(135deg, #8B7CF6, #6D28D9); }
.av-orange { background: linear-gradient(135deg, #F5A442, #C2761B); }
.av-blue { background: linear-gradient(135deg, #5E93F5, #2A5FE0); }
.av-pink { background: linear-gradient(135deg, #EC6F9E, #B02A5B); }
.av-teal { background: linear-gradient(135deg, #22B8A6, #0E7490); }
</style>
