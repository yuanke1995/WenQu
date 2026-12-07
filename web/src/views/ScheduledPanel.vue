<template>
  <!-- 定时任务页装配层：列表 / 编辑器弹窗 / 执行历史抽屉三个子视图 + 撤销条 -->
  <ScheduleListView />
  <ScheduleEditorModal />
  <ScheduleRunsDrawer />
</template>

<script setup>
// 定时任务页：状态与动作按域拆到 ./scheduled/*（列表与操作 / 编辑器 / 执行历史 / 纯函数），
// 模板拆成三个子视图。本文件只做三件事：组合各域、接深链与轮询、provide 给子视图。
//
// 为什么走 provide/inject 而不是 props：编辑器表单是双向绑定（a-input / a-select 直接改字段），
// props 只读且会被代理成只读对象。
import { onBeforeUnmount, onMounted, provide } from 'vue'
import { message } from 'ant-design-vue'
import { useRoute, useRouter } from 'vue-router'
import { writeClipboard } from '../utils/clipboard'
import { locateField } from '../utils/fieldLocate'
import ScheduleListView from './scheduled/ScheduleListView.vue'
import ScheduleEditorModal from './scheduled/ScheduleEditorModal.vue'
import ScheduleRunsDrawer from './scheduled/ScheduleRunsDrawer.vue'
import { useScheduleList, isAttention } from './scheduled/useScheduleList'
import { useScheduleEditor, TEMPLATES } from './scheduled/useScheduleEditor'
import { useScheduleRuns } from './scheduled/useScheduleRuns'
import {
  dotsOf, durationText, elapsed, failureTips, fmtDate, fmtDateTime, fmtTime, healthText,
  healthTitle, humanCron, lastClass, nextLabel, relative, runElapsed, runLabel,
  runStatusClass, shortError, zoneLabel
} from './scheduled/scheduleFormat'

const route = useRoute()
const router = useRouter()

const copyText = async text => {
  if (await writeClipboard(String(text || ''))) message.success('已复制')
  else message.warning('复制失败，请手动选择文本')
}

// 三个域互相有引用：列表刷新后要让抽屉同步、编辑器要能关抽屉。
// 用可变转发函数拆开这个环，避免「先建谁」的依赖顺序问题。
let onListLoaded = () => {}
const openSession = sid => { if (sid) router.push({ path: '/chat', query: { sid } }) }

const list = useScheduleList({ router, onLoaded: () => onListLoaded() })
const runs = useScheduleRuns({ rows: list.rows, openSession })
onListLoaded = () => runs.syncWithList()
const editor = useScheduleEditor({ reload: () => list.load(), showRuns: runs.showRuns })

/** 卡片菜单：复制 = 以该任务为种子开新建表单；跳过/删除走各自确认 */
const menuAction = (key, row) => {
  if (key === 'clone') editor.openCreate(editor.cloneSeed(row))
  else if (key === 'skip') list.doSkip(row)
  else if (key === 'delete') list.removeOne(row, () => runs.closeIfWatching(row.id))
}

// ==================== 深链 / 草稿 ====================
const applyJobDeepLink = () => {
  const id = typeof route.query.jobId === 'string' ? route.query.jobId : ''
  if (!id) return
  router.replace({ path: route.path, query: { ...route.query, jobId: undefined } })
  const row = list.rows.value.find(x => x.id === id)
  if (!row) { message.warning('这条定时任务不在你的列表里（可能已删除，或不是你建的）'); return }
  editor.openEdit(row)
  locateField('jobModelRef')
}
const applyDraft = () => {
  const hasDraftQuery = route.query.draft === '1'
  let raw = null
  try { raw = sessionStorage.getItem('wenqu.scheduledDraft') } catch (e) { /* ignore */ }
  if (raw) {
    try {
      editor.openCreate(JSON.parse(raw))
    } catch (e) { /* ignore */ }
    try { sessionStorage.removeItem('wenqu.scheduledDraft') } catch (e) { /* ignore */ }
  }
  if (hasDraftQuery) {
    router.replace({ path: route.path, query: { ...route.query, draft: undefined } })
  }
}

// ==================== 交给子视图 ====================
provide('schedPageCtx', {
  ...list,
  ...editor,
  ...runs,
  isAttention, TEMPLATES, copyText, menuAction,
  // 纯函数（模板里直接调用）
  dotsOf, durationText, elapsed, failureTips, fmtDate, fmtDateTime, fmtTime, healthText,
  healthTitle, humanCron, lastClass, nextLabel, relative, runElapsed, runLabel,
  runStatusClass, shortError, zoneLabel
})

let clockTimer = null
onMounted(async () => {
  await list.load()
  applyDraft()
  applyJobDeepLink()
  list.schedulePoll()
  clockTimer = setInterval(() => { list.nowTick.value = Date.now() }, 30000)
  document.addEventListener('visibilitychange', list.onVisibility)
})
onBeforeUnmount(() => {
  list.stopPoll()
  clearInterval(clockTimer)
  list.clearUndoTimer()
  editor.stopPreview()
  document.removeEventListener('visibilitychange', list.onVisibility)
})
</script>

<style scoped src="./scheduled/ScheduledPanel.css"></style>
