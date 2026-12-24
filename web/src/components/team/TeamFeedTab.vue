<template>
  <div class="tab-body">
    <div class="feed-filter">
      <button v-for="f in filters" :key="f.key" type="button" :class="{ on: filter === f.key }" @click="filter = f.key">{{ f.label }}</button>
    </div>
    <div v-if="!filtered.length" class="hint">还没有动态</div>
    <div v-else class="feed-list">
      <div v-for="it in filtered" :key="it.key" class="feed" @click="openItem(it)">
        <span class="feed-tag" :class="it.kind">{{ it.tag }}</span>
        <div class="feed-body">
          <div class="feed-line"><b :title="it.title">{{ it.title }}</b><span class="feed-time">{{ it.timeText }}</span></div>
          <div class="feed-text">{{ it.text }}</div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { feedDisplayItems, memberKeys } from '../../chat/teamView.js'

const props = defineProps({
  feed: { type: Array, default: () => [] },
  members: { type: Array, default: () => [] },
  tasks: { type: Object, default: () => ({ nodes: [], edges: [] }) }
})
const emit = defineEmits(['open-member', 'open-task'])

const filter = ref('all')
const filters = [{ key: 'all', label: '全部' }, { key: 'msg', label: '消息' }, { key: 'task', label: '任务' }]
const items = computed(() => feedDisplayItems(props.feed))
const filtered = computed(() => filter.value === 'all' ? items.value : items.value.filter(it => it.kind === filter.value))

function openItem (it) {
  const raw = it.item || {}
  if (it.kind === 'task') {
    const task = ((props.tasks && props.tasks.nodes) || []).find(n => n.id === raw.taskId)
    if (task) emit('open-task', task)
    return
  }
  const targetName = raw.to && raw.to !== 'lead' ? raw.to : raw.from
  const member = props.members.find(m => memberKeys(m).includes(targetName) || m.name === targetName)
  if (member) emit('open-member', member)
}
</script>

<style scoped>
.tab-body { flex: 1; min-height: 0; display: flex; flex-direction: column; gap: 6px; overflow: hidden; }
.feed-filter { flex: none; display: inline-flex; gap: 1px; background: var(--app-panel); border: 1px solid var(--app-border); border-radius: 6px; padding: 1px; align-self: flex-start; }
.feed-filter button { border: none; background: transparent; height: 22px; padding: 0 10px; border-radius: 5px; font-size: 10.5px; color: var(--app-text3); cursor: pointer; }
.feed-filter button.on { background: var(--app-panel-3); color: var(--app-text); font-weight: 600; }
.feed-list { flex: 1; min-height: 0; overflow: auto; display: flex; flex-direction: column; gap: 1px; padding-right: 2px; }
.feed { display: flex; gap: 7px; padding: 8px 6px; border-radius: 8px; cursor: pointer; }
.feed:hover { background: var(--app-panel-2); }
.feed-tag { flex: none; height: 16px; margin-top: 1px; padding: 0 5px; border-radius: 4px; font-size: 9px; font-weight: 650; display: inline-flex; align-items: center; }
.feed-tag.msg { background: var(--app-violet-weak); color: var(--app-violet); }
.feed-tag.task { background: var(--app-info-weak); color: var(--app-accent); }
.feed-body { min-width: 0; flex: 1; }
.feed-line { display: flex; align-items: center; gap: 6px; }
.feed-line b { font-size: 11px; font-weight: 650; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.feed-time { margin-left: auto; flex: none; font-size: 9.5px; color: var(--app-text3); }
.feed-text { font-size: 11px; color: var(--app-text2); margin-top: 1px; line-height: 1.5; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.hint { padding: 20px 12px; font-size: 11.5px; color: var(--app-text3); text-align: center; }
</style>
