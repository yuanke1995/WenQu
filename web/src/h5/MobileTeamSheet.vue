<template>
  <Teleport to="body">
    <template v-if="open">
      <div class="mts-mask" @click="$emit('close')"></div>
      <section class="mts-sheet" role="dialog" aria-label="智能体团队">
        <div class="mts-grip"></div>
        <div class="mts-body">
          <TeamPanel :session-id="sid" :session-title="sessionTitle" :agent-name="agentName" :agent="agent" :agents="agents" :msg="msg" closable @close="$emit('close')" />
        </div>
      </section>
    </template>
  </Teleport>
</template>

<script setup>
import { onUnmounted, watch } from 'vue'
import { addSheet, removeSheet } from './sheetStack'
import TeamPanel from '../components/TeamPanel.vue'

const props = defineProps({
  open: { type: Boolean, default: false },
  sid: { type: String, default: '' },
  sessionTitle: { type: String, default: '' },
  agentName: { type: String, default: '' },
  agent: { type: Object, default: null },
  agents: { type: Array, default: () => [] },
  msg: { type: Object, default: null }
})
const emit = defineEmits(['close'])
let token = 0
watch(() => props.open, v => {
  if (v && !token) token = addSheet(() => emit('close'), 1100)
  else if (!v && token) { removeSheet(token); token = 0 }
}, { immediate: true })
onUnmounted(() => { if (token) { removeSheet(token); token = 0 } })
</script>

<style scoped>
.mts-mask { position: fixed; inset: 0; z-index: 1100; background: rgba(16, 24, 40, .36); }
.mts-sheet { position: fixed; left: 0; right: 0; bottom: 0; top: 56px; z-index: 1101; background: var(--app-panel-2); border-radius: 16px 16px 0 0; box-shadow: 0 -10px 30px rgba(16, 24, 40, .18); display: flex; flex-direction: column; overflow: hidden; }
.mts-grip { width: 34px; height: 4px; border-radius: 2px; background: #d8dde3; margin: 7px auto 2px; flex: none; }
.mts-body { flex: 1; min-height: 0; padding: 0 10px 10px; display: flex; flex-direction: column; }
.mts-body :deep(.team-panel) { height: 100%; }
</style>
