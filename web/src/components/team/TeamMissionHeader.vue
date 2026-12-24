<template>
  <div class="mission-block">
    <div class="mission-card">
      <div class="mission-top">
        <span class="mission-title" :title="sessionTitle">{{ sessionTitle || '本会话' }}</span>
        <span class="mission-count"><b>{{ summary.done || 0 }}</b> / {{ summary.total || 0 }} 完成</span>
      </div>
      <div v-if="summary.total" class="mission-bar">
        <i v-for="(seg, i) in summary.segments" :key="i" :class="seg"></i>
      </div>
      <div class="mission-foot">
        <span class="dot"></span>{{ summary.busy || 0 }} 执行中
        <template v-if="summary.idle">· {{ summary.idle }} 空闲</template>
        <template v-if="summary.suspended">· {{ summary.suspended }} 已暂停</template>
        <template v-if="summary.stopped">· {{ summary.stopped }} 已停止</template>
        <template v-if="summary.offline">· {{ summary.offline }} 离线</template>
        <span class="live"><i></i>实时</span>
      </div>
    </div>

    <button v-if="firstPending" class="approval-card" type="button" @click="$emit('open-pending')">
      <span class="ap-ic">!</span>
      <span class="ap-main">
        <span class="ap-t">{{ firstPending.memberName || '成员' }} · 等待确认</span>
        <span class="ap-s">{{ toolLabel(firstPending.tool || '', firstPending.label) || '工具调用' }} · {{ relTime(firstPending.createdAt) }}</span>
      </span>
      <span class="ap-btn">去确认{{ pending.length > 1 ? ' ' + pending.length : '' }}</span>
    </button>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { relTime } from '../../chat/teamStatus.js'
import { toolLabel } from '../../chat/projections'

const props = defineProps({
  sessionTitle: { type: String, default: '' },
  summary: { type: Object, default: () => ({}) },
  pending: { type: Array, default: () => [] }
})
defineEmits(['open-pending'])

const firstPending = computed(() => (Array.isArray(props.pending) && props.pending.length ? props.pending[0] : null))
</script>

<style scoped>
.mission-block { display: flex; flex-direction: column; gap: 9px; flex: none; }
.mission-card { border-radius: 12px; padding: 10px 12px; background: linear-gradient(135deg, var(--app-violet-weak), var(--app-info-weak)); border: 1px solid var(--app-violet-border); }
.mission-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.mission-title { font-size: 12px; font-weight: 650; color: var(--app-text); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.mission-count { font-size: 10.5px; color: var(--app-text2); flex: none; }
.mission-count b { font-size: 14px; color: var(--app-violet-text); font-weight: 700; font-variant-numeric: tabular-nums; }
.mission-bar { display: flex; gap: 3px; margin: 7px 0 6px; }
.mission-bar i { flex: 1; height: 5px; border-radius: 3px; background: var(--app-border-strong); }
.mission-bar i.done { background: var(--app-ok); }
.mission-bar i.prog { background: var(--app-accent); }
.mission-bar i.ready { background: var(--app-warn); }
.mission-bar i.fail { background: var(--app-danger); }
.mission-foot { display: flex; align-items: center; gap: 4px; font-size: 10px; color: var(--app-text2); white-space: nowrap; overflow: hidden; }
.mission-foot .dot { width: 5px; height: 5px; border-radius: 50%; background: var(--app-ok); flex: none; }
.mission-foot .live { margin-left: auto; color: var(--app-ok-text); display: inline-flex; align-items: center; gap: 4px; flex: none; }
.mission-foot .live i { width: 6px; height: 6px; border-radius: 50%; background: var(--app-ok); box-shadow: 0 0 0 2px rgba(59, 143, 78, .16); }

.approval-card { display: flex; align-items: center; gap: 8px; width: 100%; padding: 7px 9px; border-radius: 10px; background: var(--app-warn-weak); border: 1px solid var(--app-warn-border); text-align: left; cursor: pointer; }
.approval-card:hover { border-color: var(--app-warn-text); }
.ap-ic { width: 24px; height: 24px; border-radius: 7px; background: var(--app-warn-weak); color: var(--app-warn-text); display: flex; align-items: center; justify-content: center; font-weight: 800; font-size: 12px; flex: none; }
.ap-main { min-width: 0; flex: 1; display: flex; flex-direction: column; }
.ap-t { font-size: 11.5px; font-weight: 650; color: var(--app-warn-text); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.ap-s { font-size: 10px; color: var(--app-warn-text); margin-top: 1px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.ap-btn { margin-left: auto; height: 24px; padding: 0 8px; border-radius: 6px; border: 1px solid var(--app-warn-border); background: var(--app-panel); color: var(--app-warn-text); font-size: 10.5px; font-weight: 650; flex: none; display: inline-flex; align-items: center; }
</style>
