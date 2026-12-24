<template>
  <div v-if="show" class="inbox-dock" :class="{ compact }">
    <div class="inbox-hd">
      <span class="ic">收</span>
      <span class="inbox-t">收件箱队列</span>
      <span class="inbox-count">排队中 <b>{{ queued.length }}</b><template v-if="applied.length"> · 已读 {{ applied.length }}</template></span>
      <div class="inbox-hd-right">
        <label v-if="!compact" class="chk">
          <input v-model="showApplied" type="checkbox" /> 显示已读
        </label>
        <button class="inbox-toggle" type="button" @click="collapsed = !collapsed">
          {{ collapsed ? '展开 ▾' : '收起 ▴' }}
        </button>
      </div>
    </div>
    <div v-show="!collapsed" class="inbox-list">
      <template v-if="loading">
        <div class="inbox-skeleton">
          <div class="sk-line" style="width:62%"></div>
          <div class="sk-line" style="width:88%"></div>
          <div class="sk-line" style="width:45%"></div>
        </div>
      </template>
      <template v-else-if="error">
        <div class="inbox-error">
          <span>收件箱加载失败：{{ error }}</span>
          <button class="mini-retry" type="button" @click="$emit('retry')">重试</button>
        </div>
      </template>
      <template v-else-if="!visible.length">
        <div class="inbox-empty">队列已清空：没有待处理消息，也不会补起额外轮次</div>
      </template>
      <template v-else>
        <div v-for="it in visible" :key="it.id" class="inbox-item" :class="{ applied: it.status === 'APPLIED' }">
          <div class="ii-kind"><span class="kind-pill" :class="kindClass(it.kind)">{{ kindLabel(it.kind) }}</span></div>
          <div class="ii-main">
            <div class="ii-text">{{ it.textPreview }}</div>
            <div class="ii-meta">
              <span class="ii-status" :class="statusClass(it.status)">{{ statusLabel(it.status) }}</span>
              <span class="from">来自 {{ it.sender || 'team' }}</span>
              <span>{{ fmtTime(it.createdAt) }}</span>
              <span v-if="it.status === 'APPLIED' && it.turnId">turn {{ it.turnId }}</span>
              <span v-if="it.lastError && (it.status === 'FAILED' || it.status === 'QUEUED')" class="err">{{ it.lastError }}</span>
            </div>
          </div>
          <div v-if="canDrop && it.status === 'QUEUED'" class="ii-act">
            <button class="ii-drop" type="button" :disabled="droppingId === it.id" @click="$emit('drop', it)">
              {{ droppingId === it.id ? '…' : '取消' }}
            </button>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import {
  inboxQueued, inboxApplied, inboxVisible, inboxKindLabel, inboxKindClass,
  inboxStatusLabel, inboxStatusClass, inboxTime
} from '../../chat/teamInbox.js'

const props = defineProps({
  items: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  compact: { type: Boolean, default: false },
  canDrop: { type: Boolean, default: true },
  hideWhenEmpty: { type: Boolean, default: false },
  droppingId: { type: String, default: '' }
})
defineEmits(['drop', 'retry'])

const showApplied = ref(false)
const collapsed = ref(false)

const queued = computed(() => inboxQueued(props.items))
const applied = computed(() => inboxApplied(props.items))
const visible = computed(() => inboxVisible(props.items, showApplied.value))
const show = computed(() => {
  if (props.loading || props.error) return true
  if (queued.value.length) return true
  if (!props.hideWhenEmpty) return true
  return showApplied.value && applied.value.length > 0
})

function kindLabel (k) { return inboxKindLabel(k) }
function kindClass (k) { return inboxKindClass(k) }
function statusLabel (s) { return inboxStatusLabel(s) }
function statusClass (s) { return inboxStatusClass(s) }
function fmtTime (ms) { return inboxTime(ms) }

</script>

<style scoped>
.inbox-dock { border: 1px solid var(--app-border, #e6e9ed); border-radius: 12px; background: var(--app-panel, #fff);
  box-shadow: 0 1px 2px rgba(16,24,40,.04); overflow: hidden; margin-bottom: 10px; }
.inbox-dock.compact { border-radius: 10px; margin-bottom: 0; }
.inbox-hd { display: flex; align-items: center; gap: 8px; padding: 8px 11px; background: var(--app-panel-2, #fafbfc);
  border-bottom: 1px solid var(--app-border, #e6e9ed); }
.inbox-hd .ic { width: 20px; height: 20px; border-radius: 6px; background: var(--app-accent-weak, #eef2f7);
  color: var(--app-accent, #2e6be6); display: inline-flex; align-items: center; justify-content: center;
  font-size: 11px; font-weight: 700; flex: none; }
.inbox-t { font-size: 12px; font-weight: 650; color: var(--app-text, #1f2329); }
.inbox-count { font-size: 11px; color: var(--app-text3, #98a0aa); }
.inbox-count b { color: var(--app-accent, #2e6be6); font-weight: 650; }
.inbox-hd-right { margin-left: auto; display: flex; align-items: center; gap: 8px; }
.inbox-toggle { border: none; background: transparent; color: var(--app-text3, #98a0aa); font-size: 11px; padding: 2px 3px; cursor: pointer; }
.inbox-toggle:hover { color: var(--app-text2, #5f6570); }
.chk { display: inline-flex; align-items: center; gap: 4px; font-size: 11px; color: var(--app-text2, #5f6570); cursor: pointer; user-select: none; }
.chk input { accent-color: var(--app-accent, #2e6be6); margin: 0; }
.inbox-list { display: flex; flex-direction: column; max-height: 230px; overflow: auto; }
.inbox-item { display: flex; align-items: flex-start; gap: 9px; padding: 8px 11px;
  border-top: 1px solid var(--app-border, #e6e9ed); }
.inbox-item:first-child { border-top: 0; }
.inbox-item.applied { background: var(--app-panel-2); }
.inbox-item.applied .ii-text { color: var(--app-text2, #5f6570); }
.ii-kind { flex: none; margin-top: 1px; }
.kind-pill { display: inline-flex; align-items: center; height: 19px; padding: 0 7px; border-radius: 6px;
  font-size: 10px; font-weight: 600; border: 1px solid transparent; white-space: nowrap; }
.kind-pill.spawn { color: var(--app-violet); background: var(--app-violet-weak); border-color: var(--app-violet-border); }
.kind-pill.assign { color: var(--app-accent); background: var(--app-info-weak); border-color: var(--app-info-border); }
.kind-pill.message { color: var(--app-ok-text); background: var(--app-ok-weak); border-color: var(--app-ok-border); }
.kind-pill.broadcast { color: var(--app-warn-text); background: var(--app-warn-weak); border-color: var(--app-warn-border); }
.kind-pill.settled { color: var(--app-violet); background: var(--app-violet-weak); border-color: var(--app-violet-border); }
.kind-pill.panel { color: var(--app-text2); background: var(--app-bg-layer-3); border-color: var(--app-border); }
.ii-main { min-width: 0; flex: 1; }
.ii-text { font-size: 12px; line-height: 1.6; color: var(--app-text, #1f2329); word-break: break-word; }
.ii-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 7px; margin-top: 4px; font-size: 10.5px; color: var(--app-text3, #98a0aa); }
.ii-meta .from { color: var(--app-text2, #5f6570); }
.ii-meta .err { color: var(--app-danger-text, #cf1322); }
.ii-status { display: inline-flex; align-items: center; height: 18px; padding: 0 6px; border-radius: 5px;
  font-size: 10px; font-weight: 600; }
.ii-status.queued { color: var(--app-warn-text); background: var(--app-warn-weak); border: 1px solid var(--app-warn-border); }
.ii-status.applied { color: var(--app-ok-text); background: var(--app-ok-weak); border: 1px solid var(--app-ok-border); }
.ii-status.dropped { color: var(--app-text3); background: var(--app-bg-layer-3); border: 1px solid var(--app-border); }
.ii-status.failed { color: var(--app-danger-text); background: var(--app-danger-weak); border: 1px solid var(--app-danger-border); }
.ii-act { flex: none; }
.ii-drop { height: 24px; padding: 0 8px; border: 1px solid var(--app-border, #e6e9ed); border-radius: 7px;
  background: var(--app-panel, #fff); color: var(--app-text2, #5f6570); font-size: 11px; cursor: pointer; }
.ii-drop:hover:not(:disabled) { border-color: var(--app-danger-border); color: var(--app-danger-text); background: var(--app-danger-weak); }
.ii-drop:disabled { opacity: .5; cursor: default; }
.inbox-empty { padding: 14px 11px; text-align: center; font-size: 11.5px; color: var(--app-text3, #98a0aa); }
.inbox-skeleton { padding: 11px; display: flex; flex-direction: column; gap: 8px; }
.sk-line { height: 10px; border-radius: 5px; background: linear-gradient(90deg, var(--app-panel-2) 25%, var(--app-panel-3) 50%, var(--app-panel-2) 75%);
  background-size: 200% 100%; animation: sk 1.2s ease-in-out infinite; }
@keyframes sk { 0% { background-position: 200% 0; } 100% { background-position: -200% 0; } }
.inbox-error { padding: 12px 11px; display: flex; align-items: center; gap: 10px; font-size: 11.5px;
  color: var(--app-danger-text, #cf1322); background: var(--app-danger-weak); }
.mini-retry { height: 24px; padding: 0 9px; border: 1px solid var(--app-border, #e6e9ed); border-radius: 7px;
  background: var(--app-panel, #fff); color: var(--app-text2, #5f6570); font-size: 11px; margin-left: auto; cursor: pointer; }
</style>
