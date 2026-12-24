<template>
  <div class="dag-board">
    <div class="dag-tools">
      <span class="legend">
        <span><i class="lg prog"></i>执行中</span>
        <span><i class="lg ready"></i>可认领</span>
        <span><i class="lg done"></i>完成</span>
        <span><i class="lg wait"></i>待前置</span>
        <span><i class="lg fail"></i>失败</span>
      </span>
      <span class="zoom">
        <button type="button" title="缩小" @click="scale = Math.max(0.6, Math.round((scale - 0.1) * 10) / 10)">−</button>
        <span class="pct">{{ Math.round(scale * 100) }}%</span>
        <button type="button" title="放大" @click="scale = Math.min(1.5, Math.round((scale + 0.1) * 10) / 10)">＋</button>
        <button type="button" class="fit" @click="scale = 1">适应</button>
      </span>
    </div>
    <div class="dag-wrap">
      <div class="dag-canvas" :style="{ width: layout.width + 'px', height: layout.height + 'px', zoom: scale }">
        <svg class="dag-edges" :width="layout.width" :height="layout.height">
          <defs>
            <marker id="dag-ar" markerWidth="9" markerHeight="9" refX="7" refY="3" orient="auto">
              <path d="M0,0 L7,3 L0,6" fill="none" stroke="var(--app-border-strong)" stroke-width="1.4" />
            </marker>
            <marker id="dag-ar-done" markerWidth="9" markerHeight="9" refX="7" refY="3" orient="auto">
              <path d="M0,0 L7,3 L0,6" fill="none" stroke="var(--app-text3)" stroke-width="1.4" />
            </marker>
          </defs>
          <path v-for="(e, i) in edgePaths" :key="i" :d="e.d" fill="none"
                :stroke="e.done ? 'var(--app-text3)' : 'var(--app-border-strong)'" :stroke-width="e.done ? 1.7 : 1.5"
                :stroke-dasharray="e.done ? '0' : '4 3'" :marker-end="e.done ? 'url(#dag-ar-done)' : 'url(#dag-ar)'" />
        </svg>
        <div v-for="n in positioned" :key="n.id" class="dag-node" :class="[nodeClass(n.state), { sel: n.id === selectedId }]"
             :style="{ left: n.x + 'px', top: n.y + 'px', width: NODE_W + 'px', height: NODE_H + 'px' }" @click="select(n)">
          <span class="dn-chip" :class="chipClass(n.state)">{{ taskStateLabel(n.state) }}</span>
          <div class="dn-title" :title="n.subject">{{ n.subject }}</div>
          <div class="dn-meta">
            <span class="dn-owner">{{ ownerNameOf(n) || '未认领' }}</span>
            <span v-if="n.blockedCount > 0" class="dn-dep">待前置 {{ n.blockedCount }}</span>
          </div>
        </div>
        <div v-if="!nodes.length" class="dag-empty">还没有任务。复杂协作可让模型先建任务节点，或在任务页上方「展开画布」查看。</div>
      </div>

      <aside class="dag-side">
        <template v-if="selected">
          <div class="ds-head">
            <div class="ds-title">{{ selected.subject }}</div>
            <div v-if="selected.description" class="ds-desc">{{ selected.description }}</div>
            <div class="ds-meta">
              <span class="chip" :class="chipClass(selected.state)">{{ taskStateLabel(selected.state) }}</span>
              <template v-if="selectedOwner">
                <span>负责人</span>
                <button class="owner-link" type="button" @click="$emit('open-member', selectedOwner)">
                  <span class="mini-av" :class="ownerAvClass">{{ initialOf(selectedOwner) }}</span>{{ displayNameOf(selectedOwner) }} ›
                </button>
              </template>
              <span v-else>{{ selected.ownerName || '未认领' }}</span>
            </div>
          </div>
          <div class="ds-sec">结果</div>
          <div class="ds-result" :class="{ empty: !selected.result }">{{ selected.result || '（暂无结果）' }}</div>
          <div class="ds-sec">事件时间线</div>
          <div v-if="!events.length" class="ds-empty">{{ loadingEvents ? '加载中…' : '暂无事件' }}</div>
          <div v-else class="ds-tl">
            <div v-for="(e, i) in events" :key="i" class="ds-ev">
              <i class="ds-dot"></i>
              <div>
                <div class="ds-kind">{{ eventLabel(e.kind) }}</div>
                <div class="ds-at">{{ e.at }}</div>
                <div v-if="e.detail" class="ds-detail">{{ e.detail }}</div>
              </div>
            </div>
          </div>
        </template>
        <div v-else class="ds-placeholder">点左侧任一节点，看它的说明、结果、负责人与事件时间线。</div>
      </aside>
    </div>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import * as api from '../api'
import { taskStateLabel, taskStateClass, taskStateBarClass, eventLabel, avatarClass } from '../chat/teamStatus.js'
import { displayNameOf, initialOf, memberKeys } from '../chat/teamView.js'

const props = defineProps({
  sessionId: { type: String, default: '' },
  nodes: { type: Array, default: () => [] },
  edges: { type: Array, default: () => [] },
  members: { type: Array, default: () => [] }
})
defineEmits(['open-member'])

const NODE_W = 196
const NODE_H = 64
const COL_GAP = 92
const ROW_GAP = 24
const PAD = 26

const scale = ref(1)
const selectedId = ref('')
const events = ref([])
const loadingEvents = ref(false)

const nodeClass = s => taskStateBarClass(s)
const chipClass = s => taskStateClass(s)
function ownerNameOf (n) {
  if (!n || !n.ownerName) return ''
  const m = props.members.find(x => memberKeys(x).includes(n.ownerName))
  return m ? displayNameOf(m) : n.ownerName
}

const levels = computed(() => {
  const ids = new Set(props.nodes.map(n => n.id))
  const lv = new Map(props.nodes.map(n => [n.id, 0]))
  let guard = 0
  let changed = true
  while (changed && guard++ < props.nodes.length + 2) {
    changed = false
    for (const e of props.edges) {
      if (!ids.has(e.from) || !ids.has(e.to)) continue
      const nl = (lv.get(e.from) || 0) + 1
      if (nl > (lv.get(e.to) || 0)) { lv.set(e.to, nl); changed = true }
    }
  }
  return lv
})

const positioned = computed(() => {
  const byLevel = new Map()
  for (const n of props.nodes) {
    const l = levels.value.get(n.id) || 0
    if (!byLevel.has(l)) byLevel.set(l, [])
    byLevel.get(l).push(n)
  }
  const out = []
  for (const [l, arr] of [...byLevel.entries()].sort((a, b) => a[0] - b[0])) {
    arr.forEach((n, i) => {
      out.push({ ...n, x: PAD + l * (NODE_W + COL_GAP), y: PAD + i * (NODE_H + ROW_GAP) })
    })
  }
  return out
})

const posMap = computed(() => new Map(positioned.value.map(n => [n.id, n])))

const edgePaths = computed(() => {
  const out = []
  for (const e of props.edges) {
    const a = posMap.value.get(e.from)
    const b = posMap.value.get(e.to)
    if (!a || !b) continue
    const x1 = a.x + NODE_W
    const y1 = a.y + NODE_H / 2
    const x2 = b.x
    const y2 = b.y + NODE_H / 2
    const mx = (x1 + x2) / 2
    out.push({
      d: `M${x1},${y1} C${mx},${y1} ${mx},${y2} ${x2},${y2}`,
      done: a.state === 'COMPLETED'
    })
  }
  return out
})

const layout = computed(() => {
  let maxLvl = 0
  let maxRows = 1
  const counts = new Map()
  for (const n of props.nodes) {
    const l = levels.value.get(n.id) || 0
    maxLvl = Math.max(maxLvl, l)
    const c = (counts.get(l) || 0) + 1
    counts.set(l, c)
    maxRows = Math.max(maxRows, c)
  }
  const cols = props.nodes.length ? maxLvl + 1 : 1
  return {
    width: PAD * 2 + cols * NODE_W + (cols - 1) * COL_GAP,
    height: PAD * 2 + maxRows * NODE_H + (maxRows - 1) * ROW_GAP
  }
})

const selected = computed(() => props.nodes.find(n => n.id === selectedId.value) || null)
const selectedOwner = computed(() => {
  const name = selected.value && selected.value.ownerName
  if (!name) return null
  return props.members.find(m => memberKeys(m).includes(name)) || null
})
const ownerAvClass = computed(() => {
  const i = props.members.findIndex(m => selectedOwner.value && m.sessionId === selectedOwner.value.sessionId)
  return avatarClass(i < 0 ? 0 : i)
})

async function select (n) {
  selectedId.value = n.id
  events.value = []
  loadingEvents.value = true
  try {
    const res = await api.getTeamTaskEvents(props.sessionId, n.id)
    if (selectedId.value === n.id) events.value = Array.isArray(res) ? res : []
  } catch (e) {
    if (selectedId.value === n.id) events.value = []
  } finally {
    if (selectedId.value === n.id) loadingEvents.value = false
  }
}

watch(() => props.nodes, list => {
  if (selectedId.value && !list.some(n => n.id === selectedId.value)) {
    selectedId.value = ''
    events.value = []
  }
})
</script>

<style scoped>
.dag-board { padding: 12px 14px 14px; display: flex; flex-direction: column; gap: 8px; }
.dag-tools { display: flex; align-items: center; gap: 10px; font-size: 11px; color: var(--app-text3); }
.legend { display: inline-flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.legend span { display: inline-flex; align-items: center; gap: 4px; }
.legend i { width: 8px; height: 8px; border-radius: 3px; }
.lg.prog { background: var(--app-accent); }
.lg.ready { background: var(--app-warn); }
.lg.done { background: var(--app-ok); }
.lg.wait { background: var(--app-border-strong); }
.lg.fail { background: var(--app-danger); }
.zoom { margin-left: auto; display: inline-flex; align-items: center; gap: 2px; }
.zoom button { min-width: 24px; height: 24px; border: 1px solid var(--app-border); border-radius: 6px; background: var(--app-panel); color: var(--app-text2); font-size: 12px; padding: 0 5px; cursor: pointer; }
.zoom .pct { padding: 0 5px; font-variant-numeric: tabular-nums; }
.zoom .fit { width: auto; font-size: 10.5px; }
.dag-wrap { display: flex; gap: 16px; align-items: stretch; min-height: 420px; }
.dag-canvas { position: relative; flex: 1; min-width: 0; overflow: auto; border: 1px solid var(--app-border); border-radius: 12px;
  background: radial-gradient(circle at 1px 1px, var(--app-border) 1px, transparent 0) 0 0 / 18px 18px, var(--app-panel); }
.dag-edges { position: absolute; left: 0; top: 0; pointer-events: none; }
.dag-node { position: absolute; border-radius: 11px; background: var(--app-panel); border: 1px solid var(--app-border);
  box-shadow: 0 1px 2px rgba(16, 24, 40, .04); padding: 9px 12px 9px 13px; display: flex; flex-direction: column; justify-content: center; gap: 3px; cursor: pointer; transition: box-shadow .15s; }
.dag-node:hover { box-shadow: 0 4px 14px rgba(16, 24, 40, .10); }
.dag-node:before { content: ''; position: absolute; left: 0; top: 9px; bottom: 9px; width: 3px; border-radius: 3px; }
.dag-node.done:before { background: var(--app-ok); }
.dag-node.prog:before { background: var(--app-accent); }
.dag-node.ready:before { background: var(--app-warn); }
.dag-node.fail:before { background: var(--app-danger); }
.dag-node.wait:before { background: var(--app-border-strong); }
.dag-node.sel { box-shadow: 0 0 0 2px var(--app-violet-border), 0 4px 14px rgba(124, 58, 237, .16); }
.dn-chip { position: absolute; top: 8px; right: 8px; height: 16px; padding: 0 6px; border-radius: 4px; font-size: 9px; font-weight: 650; display: inline-flex; align-items: center; background: var(--app-bg-layer-3); color: var(--app-text3); }
.dn-chip.done { background: var(--app-ok-weak); color: var(--app-ok-text); }
.dn-chip.prog { background: var(--app-info-weak); color: var(--app-accent); }
.dn-chip.ready { background: var(--app-warn-weak); color: var(--app-warn-text); }
.dn-chip.fail { background: var(--app-danger-weak); color: var(--app-danger-text); }
.dn-title { font-size: 12px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; padding-right: 46px; }
.dn-meta { display: flex; gap: 8px; font-size: 10px; color: var(--app-text3); }
.dn-dep { color: var(--app-warn-text); }
.dag-empty { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center; font-size: 12px; color: var(--app-text3); }
.dag-side { width: 300px; flex: none; border: 1px solid var(--app-border); border-radius: 12px; background: var(--app-panel); padding: 14px; overflow: auto; }
.ds-head { border-bottom: 1px solid var(--app-border); padding-bottom: 11px; margin-bottom: 11px; }
.ds-title { font-size: 14px; font-weight: 700; line-height: 1.4; }
.ds-desc { font-size: 11.5px; color: var(--app-text2); margin-top: 5px; line-height: 1.65; }
.ds-meta { display: flex; gap: 8px; align-items: center; margin-top: 9px; font-size: 11px; color: var(--app-text3); flex-wrap: wrap; }
.chip { height: 17px; padding: 0 6px; border-radius: 4px; display: inline-flex; align-items: center; font-size: 9.5px; background: var(--app-bg-layer-3); color: var(--app-text3); }
.chip.done { background: var(--app-ok-weak); color: var(--app-ok-text); }
.chip.prog { background: var(--app-info-weak); color: var(--app-accent); }
.chip.ready { background: var(--app-warn-weak); color: var(--app-warn-text); }
.chip.fail { background: var(--app-danger-weak); color: var(--app-danger-text); }
.owner-link { display: inline-flex; align-items: center; gap: 4px; border: 0; background: transparent; padding: 0; color: var(--app-violet); font-weight: 600; font-size: 11px; cursor: pointer; }
.owner-link .mini-av { width: 18px; height: 18px; border-radius: 5px; display: inline-flex; align-items: center; justify-content: center; color: #fff; font-size: 9px; font-weight: 700; }
.mini-av { display: inline-flex; align-items: center; justify-content: center; color: #fff; font-size: 9px; font-weight: 700; }
.av-purple { background: linear-gradient(135deg, #8B7CF6, #6D28D9); }
.av-orange { background: linear-gradient(135deg, #F5A442, #C2761B); }
.av-blue { background: linear-gradient(135deg, #5E93F5, #2A5FE0); }
.av-pink { background: linear-gradient(135deg, #EC6F9E, #B02A5B); }
.av-teal { background: linear-gradient(135deg, #22B8A6, #0E7490); }
.ds-sec { font-size: 10.5px; font-weight: 700; color: var(--app-text3); margin: 12px 0 6px; letter-spacing: .03em; }
.ds-result { background: var(--app-panel-2); border: 1px solid var(--app-border); border-radius: 8px; padding: 8px 10px; font-size: 11.5px; color: var(--app-text); line-height: 1.65; white-space: pre-wrap; word-break: break-word; }
.ds-result.empty { color: var(--app-text3); }
.ds-empty, .ds-placeholder { font-size: 12px; color: var(--app-text3); line-height: 1.7; }
.ds-placeholder { padding: 20px 6px; text-align: center; }
.ds-tl { display: flex; flex-direction: column; gap: 10px; border-left: 1px solid var(--app-border); padding-left: 13px; margin-left: 3px; }
.ds-ev { position: relative; }
.ds-dot { position: absolute; left: -18px; top: 4px; width: 8px; height: 8px; border-radius: 50%; background: var(--app-violet); border: 2px solid var(--app-panel); box-sizing: content-box; }
.ds-kind { font-size: 11.5px; font-weight: 650; }
.ds-at { font-size: 10px; color: var(--app-text3); }
.ds-detail { font-size: 11px; color: var(--app-text2); margin-top: 1px; word-break: break-word; }
</style>
