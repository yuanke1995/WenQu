<template>
  <div class="task-detail">
    <div class="td-top">
      <span class="task-state" :class="taskStateClass(task.state)">{{ taskStateLabel(task.state) }}</span>
      <button v-if="owner" class="td-owner link" type="button" @click="$emit('open-member', owner)">
        <span class="mini-av" :class="avatarClass(ownerIndex)">{{ initialOf(owner) }}</span>{{ displayNameOf(owner) }} ›
      </button>
      <span v-else class="td-owner">未认领</span>
    </div>
    <div class="td-desc">{{ task.description || '（无说明）' }}</div>
    <div class="td-sec">结果</div>
    <div class="td-result" :class="{ empty: !task.result }">{{ task.result || '（暂无结果）' }}</div>
    <div class="td-sec">事件时间线</div>
    <div v-if="loading" class="td-empty">加载中…</div>
    <div v-else-if="!events.length" class="td-empty">暂无事件</div>
    <div v-else class="td-tl">
      <div v-for="(e, i) in events" :key="i" class="td-ev">
        <i class="td-dot"></i>
        <div>
          <div class="td-kind">{{ eventLabel(e.kind) }}</div>
          <div class="td-at">{{ e.at }}</div>
          <div v-if="e.detail" class="td-detail">{{ e.detail }}</div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { taskStateLabel, taskStateClass, eventLabel, avatarClass } from '../../chat/teamStatus.js'
import { displayNameOf, initialOf, memberKeys } from '../../chat/teamView.js'

const props = defineProps({
  task: { type: Object, required: true },
  members: { type: Array, default: () => [] },
  events: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false }
})
defineEmits(['open-member'])

const owner = computed(() => {
  const name = props.task && props.task.ownerName
  if (!name) return null
  return props.members.find(m => memberKeys(m).includes(name)) || null
})
const ownerIndex = computed(() => {
  const i = props.members.findIndex(m => owner.value && m.sessionId === owner.value.sessionId)
  return i < 0 ? 0 : i
})
</script>

<style scoped>
.task-detail { display: flex; flex-direction: column; }
.td-top { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; }
.td-owner { display: inline-flex; align-items: center; gap: 5px; font-size: 11.5px; color: var(--app-text2); border: 0; background: transparent; padding: 0; }
.td-owner.link { color: var(--app-violet); font-weight: 600; cursor: pointer; }
.td-owner .mini-av { width: 18px; height: 18px; border-radius: 5px; color: #fff; font-size: 9px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center; }
.td-desc { font-size: 12.5px; color: var(--app-text2); line-height: 1.7; }
.td-sec { font-size: 11px; font-weight: 700; color: var(--app-text3); margin: 14px 0 6px; display: flex; align-items: center; gap: 6px; }
.td-result { background: var(--app-panel-2); border: 1px solid var(--app-border); border-radius: 9px; padding: 10px 12px; font-size: 12px; color: var(--app-text); line-height: 1.7; white-space: pre-wrap; }
.td-result.empty { color: var(--app-text3); }
.td-empty { font-size: 11.5px; color: var(--app-text3); padding: 4px 0; }
.td-tl { display: flex; flex-direction: column; gap: 9px; border-left: 1px solid var(--app-border); padding-left: 14px; margin-left: 3px; }
.td-ev { position: relative; }
.td-dot { position: absolute; left: -19px; top: 4px; width: 8px; height: 8px; border-radius: 50%; background: var(--app-violet); border: 2px solid var(--app-panel); box-sizing: content-box; }
.td-kind { font-size: 12px; font-weight: 650; }
.td-at { font-size: 10.5px; color: var(--app-text3); }
.td-detail { font-size: 11.5px; color: var(--app-text2); margin-top: 1px; word-break: break-word; }
.task-state { font-size: 9.5px; padding: 0 6px; height: 17px; border-radius: 4px; display: inline-flex; align-items: center; background: var(--app-bg-layer-3); color: var(--app-text3); }
.task-state.done { background: var(--app-ok-weak); color: var(--app-ok-text); }
.task-state.prog { background: var(--app-info-weak); color: var(--app-accent); }
.task-state.ready { background: var(--app-warn-weak); color: var(--app-warn-text); }
.task-state.fail { background: var(--app-danger-weak); color: var(--app-danger-text); }
.av-purple { background: linear-gradient(135deg, #8B7CF6, #6D28D9); }
.av-orange { background: linear-gradient(135deg, #F5A442, #C2761B); }
.av-blue { background: linear-gradient(135deg, #5E93F5, #2A5FE0); }
.av-pink { background: linear-gradient(135deg, #EC6F9E, #B02A5B); }
.av-teal { background: linear-gradient(135deg, #22B8A6, #0E7490); }
</style>
