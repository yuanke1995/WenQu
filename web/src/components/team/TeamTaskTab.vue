<template>
  <div class="tab-body">
    <div class="bar">
      <div class="seg-filter">
        <button v-for="f in filters" :key="f.key" type="button" :class="{ on: filter === f.key }" @click="filter = f.key">{{ f.label }} {{ countOf(f.key) }}</button>
      </div>
      <button class="bar-link" type="button" @click="$emit('open-dag')">展开画布</button>
    </div>
    <div v-if="!filtered.length" class="hint">这个状态下没有任务</div>
    <div v-else class="task-list">
      <div v-for="n in filtered" :key="n.id" class="task-card" :class="taskStateClass(n.state)" @click="$emit('open-task', n)">
        <span class="tbox" :class="taskStateClass(n.state)">{{ markOf(n.state) }}</span>
        <div class="task-main">
          <span class="task-name" :title="n.subject">{{ n.subject }}</span>
          <div class="task-owner">
            <template v-if="ownerOf(n)">
              <span class="mini-av" :class="avatarClass(memberIndex(ownerOf(n)))">{{ initialOf(ownerOf(n)) }}</span>
              <span>{{ displayNameOf(ownerOf(n)) }}</span>
            </template>
            <span v-else>未认领</span>
            <span v-if="n.blockedCount > 0" class="dep">· 待前置 {{ n.blockedCount }}</span>
          </div>
          <div v-if="n.state === 'COMPLETED' && n.result" class="task-result">{{ n.result }}</div>
        </div>
        <span class="task-state" :class="taskStateClass(n.state)">{{ taskStateLabel(n.state) }}</span>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { taskStateLabel, taskStateClass, avatarClass } from '../../chat/teamStatus.js'
import { displayNameOf, initialOf, memberKeys } from '../../chat/teamView.js'

const props = defineProps({
  tasks: { type: Object, default: () => ({ nodes: [], edges: [] }) },
  members: { type: Array, default: () => [] }
})
defineEmits(['open-task', 'open-dag'])

const filter = ref('ALL')
const filters = [
  { key: 'ALL', label: '全部' },
  { key: 'IN_PROGRESS', label: '进行中' },
  { key: 'READY', label: '可认领' },
  { key: 'PENDING', label: '待前置' },
  { key: 'COMPLETED', label: '完成' }
]
const nodes = computed(() => (props.tasks && Array.isArray(props.tasks.nodes)) ? props.tasks.nodes : [])
const countOf = key => key === 'ALL' ? nodes.value.length : nodes.value.filter(n => n.state === key).length
const filtered = computed(() => filter.value === 'ALL' ? nodes.value : nodes.value.filter(n => n.state === filter.value))
function markOf (state) {
  if (state === 'COMPLETED') return '✓'
  if (state === 'IN_PROGRESS') return '…'
  if (state === 'FAILED') return '×'
  return '·'
}
function ownerOf (n) {
  if (!n || !n.ownerName) return null
  return props.members.find(m => memberKeys(m).includes(n.ownerName)) || null
}
function memberIndex (m) {
  const i = props.members.findIndex(x => x.sessionId === m.sessionId)
  return i < 0 ? 0 : i
}
</script>

<style scoped>
.tab-body { flex: 1; min-height: 0; display: flex; flex-direction: column; gap: 8px; overflow: hidden; }
.bar { display: flex; align-items: center; gap: 6px; flex: none; }
.seg-filter { display: flex; gap: 4px; flex-wrap: wrap; flex: 1; min-width: 0; }
.seg-filter button { height: 22px; padding: 0 8px; border-radius: 6px; border: 1px solid var(--app-border); background: var(--app-panel); font-size: 10px; color: var(--app-text2); cursor: pointer; }
.seg-filter button.on { background: var(--app-violet-weak); border-color: var(--app-violet-border); color: var(--app-violet-text); font-weight: 600; }
.bar-link { flex: none; border: 0; background: transparent; padding: 0; font-size: 10.5px; color: var(--app-violet); font-weight: 600; cursor: pointer; }
.task-list { flex: 1; min-height: 0; overflow: auto; display: flex; flex-direction: column; gap: 5px; padding-right: 2px; }
.task-card { display: flex; align-items: flex-start; gap: 8px; padding: 8px 9px 8px 11px; border-radius: 9px; border: 1px solid var(--app-border); background: var(--app-panel); cursor: pointer; position: relative; flex: none; }
.task-card:hover { border-color: var(--app-accent-border); box-shadow: var(--app-shadow-sm); }
.task-card::before { content: ''; position: absolute; left: 0; top: 8px; bottom: 8px; width: 3px; border-radius: 3px; background: var(--app-border-strong); }
.task-card.prog::before { background: var(--app-accent); }
.task-card.done::before { background: var(--app-ok); }
.task-card.ready::before { background: var(--app-warn); }
.task-card.fail::before { background: var(--app-danger); }
.tbox { width: 16px; height: 16px; border-radius: 5px; flex: none; display: flex; align-items: center; justify-content: center; font-size: 9px; font-weight: 800; border: 1px solid var(--app-border-strong); color: var(--app-text3); background: var(--app-bg-layer-3); margin-top: 1px; }
.tbox.done { background: var(--app-ok-weak); border-color: var(--app-ok-border); color: var(--app-ok-text); }
.tbox.prog { background: var(--app-info-weak); border-color: var(--app-info-border); color: var(--app-accent); }
.tbox.ready { background: var(--app-warn-weak); border-color: var(--app-warn-border); color: var(--app-warn-text); }
.tbox.fail { background: var(--app-danger-weak); border-color: var(--app-danger-border); color: var(--app-danger-text); }
.task-main { flex: 1; min-width: 0; }
.task-name { font-size: 11.5px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; display: block; }
.task-owner { display: flex; align-items: center; gap: 4px; font-size: 10px; color: var(--app-text3); margin-top: 2px; }
.task-owner .mini-av { width: 15px; height: 15px; border-radius: 4px; color: #fff; font-size: 8px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center; flex: none; }
.task-owner .dep { color: var(--app-warn-text); }
.task-result { margin-top: 4px; font-size: 10px; color: var(--app-text2); background: var(--app-panel-2); border: 1px solid var(--app-border); border-radius: 5px; padding: 3px 6px; line-height: 1.45; display: -webkit-box; -webkit-line-clamp: 1; -webkit-box-orient: vertical; overflow: hidden; }
.task-state { flex: none; font-size: 9.5px; padding: 0 6px; height: 17px; border-radius: 4px; display: inline-flex; align-items: center; background: var(--app-bg-layer-3); color: var(--app-text3); }
.task-state.done { background: var(--app-ok-weak); color: var(--app-ok-text); }
.task-state.prog { background: var(--app-info-weak); color: var(--app-accent); }
.task-state.ready { background: var(--app-warn-weak); color: var(--app-warn-text); }
.task-state.fail { background: var(--app-danger-weak); color: var(--app-danger-text); }
.hint { padding: 20px 12px; font-size: 11.5px; color: var(--app-text3); text-align: center; }
.av-purple { background: linear-gradient(135deg, #8B7CF6, #6D28D9); }
.av-orange { background: linear-gradient(135deg, #F5A442, #C2761B); }
.av-blue { background: linear-gradient(135deg, #5E93F5, #2A5FE0); }
.av-pink { background: linear-gradient(135deg, #EC6F9E, #B02A5B); }
.av-teal { background: linear-gradient(135deg, #22B8A6, #0E7490); }
</style>
