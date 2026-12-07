// @ts-check
// 工作流页「运行」域（从 FlowEditor.vue 抽出）：异步提交 + SSE 边跑边亮、终态收口、
// 审批裁决续跑、运行历史与详情回放。拆成三个工厂：run 本体 / 收尾动作 / 历史回放。
//
// 抽出理由：约 220 行，只关心「跑一次、看它跑到哪、结果是什么」；
// 与画布交互、节点表单、保存发布无关。

import { onBeforeUnmount, ref } from 'vue'
import { message } from 'ant-design-vue'
import {
  runWorkflowAsync, cancelWorkflowRun, subscribeWorkflowRun,
  listWorkflowRuns, getWorkflowRun, getWorkflowPendingApproval, resolveWorkflowApproval
} from '../../api'
import { safeParse } from './flowUtils'

function useFlowRunOps({ workflowId, busy, runResult, approvalInfo, findNode, updateNodeData, closeStream }) {
  /** 取消排队（仅 queued 可取消；后端条件更新，已在运行会报错） */
  async function doCancelQueued() {
    const runId = runResult.value?.runId
    if (!runId) return
    try {
      await cancelWorkflowRun(workflowId.value, runId)
      message.success('已取消排队')
    } catch (e) {
      message.error('取消失败：' + (e.message || ''))
    }
  }

  onBeforeUnmount(closeStream)

  /** 审批裁决：批准/拒绝后后端按快照恢复续跑，返回终态 run——直接替换 runResult 重放染色 */
  async function doApprove(approved) {
    if (!runResult.value?.runId) return
    busy.value = true
    try {
      const r = await resolveWorkflowApproval(workflowId.value, runResult.value.runId, approved)
      const run = r.data || {}
      runResult.value = {
        status: run.status,
        outputs: safeParse(run.outputs),
        error: run.error,
        traces: safeParse(run.nodeTraces) || [],
        runId: run.id
      }
      approvalInfo.value = null
      await replayTraces()
      if (runResult.value.status === 'success') {
        message.success(`已${approved ? '批准' : '拒绝'}，续跑完成`)
      } else {
        message.error('续跑失败：' + (runResult.value.error || '未知原因'))
      }
    } catch (e) {
      message.error('审批失败：' + (e.message || ''))
    } finally {
      busy.value = false
    }
  }

  /** 逐节点点亮（跑完即全量定格） */
  async function replayTraces() {
    const traces = runResult.value.traces
    for (const t of traces) {
      if (!findNode(t.nodeId)) continue   // 运行快照里的节点可能已被删
      updateNodeData(t.nodeId, { run: { status: t.status, elapsedMs: t.elapsedMs } })
      await new Promise(res => setTimeout(res, 120))
    }
  }

  return { doCancelQueued, doApprove, replayTraces }
}

/**
 * 运行历史与详情（从 useFlowRun 再拆）：列表弹窗、点开某次运行回放染色。
 * @param {object} deps
 */
function useFlowHistory({ workflowId, findNode, updateNodeData, runResult, approvalInfo, historyModal, historyLoading, history, clearTrace, focusAfterRun }) {
  const closeHistory = () => { historyModal.value = false }
  function showHistory() {
    historyModal.value = true
    historyLoading.value = true
    history.value = []
    listWorkflowRuns(workflowId.value)
      .then(r => { history.value = r.data || [] })
      .catch(e => message.error('运行历史加载失败：' + (e.message || '')))
      .finally(() => { historyLoading.value = false })
  }

  async function openRunDetail(row) {
    try {
      const r = await getWorkflowRun(workflowId.value, row.id)
      const run = r.data || {}
      runResult.value = {
        status: run.status, outputs: safeParse(run.outputs), error: run.error,
        traces: safeParse(run.nodeTraces) || [], runId: run.id
      }
      approvalInfo.value = null
      if (run.status === 'waiting_approval') {
        try {
          const ar = await getWorkflowPendingApproval(workflowId.value, run.id)
          approvalInfo.value = ar.data
        } catch (e) { approvalInfo.value = null }
      }
      historyModal.value = false
      clearTrace()
      for (const t of runResult.value.traces) {
        if (findNode(t.nodeId)) updateNodeData(t.nodeId, { run: { status: t.status, elapsedMs: t.elapsedMs } })
      }
      focusAfterRun()
    } catch (e) {
      message.error('运行详情加载失败：' + (e.message || ''))
    }
  }

  return { historyModal, historyLoading, history, showHistory, openRunDetail, closeHistory }
}


/**
 * @param {object} deps
 * @param {any} deps.workflowId 当前工作流 id ref
 * @param {any} deps.nodes 画布节点 ref
 * @param {any} deps.startInputs start 节点入参 computed
 * @param {any} deps.busy 全局忙 ref
 * @param {any} deps.drawer 抽屉开关 ref
 * @param {any} deps.drawerTab 抽屉页签 ref
 * @param {any} deps.selectNode 选中节点（focus 用）
 * @param {any} deps.findNode vue-flow 的节点查找
 * @param {any} deps.updateNodeData vue-flow 的节点数据更新
 */
export function useFlowRun({ workflowId, nodes, startInputs, busy, drawer, drawerTab, selectNode, findNode, updateNodeData }) {
  const runModal = ref(false)
  const runInputs = ref(/** @type {any} */ ({}))
  const runResult = ref(/** @type {any} */ (null))     // {status, outputs, error, traces, runId}
  const approvalInfo = ref(/** @type {any} */ (null))  // waiting_approval 时的待审批信息
  const historyModal = ref(false)
  const historyLoading = ref(false)
  const history = ref([])
  /** 正在观看的运行流的中断函数（开始新一轮 / 离开画布时调用，避免泄漏与串台） */
  const streamAbort = ref(/** @type {any} */ (null))

  function openRun() {
    for (const k of Object.keys(runInputs.value)) delete runInputs.value[k]
    runModal.value = true
  }
  const closeRunModal = () => { runModal.value = false }

  /** 关掉当前进度流（幂等） */
  function closeStream() {
    if (streamAbort.value) {
      try { streamAbort.value() } catch (e) { /* 已关闭 */ }
      streamAbort.value = null
    }
  }

  /** 把一条 trace 立即染到画布节点上（流式；节点可能已被删则跳过） */
  function applyTrace(t) {
    if (!t || !findNode(t.nodeId)) return
    updateNodeData(t.nodeId, { run: { status: t.status, elapsedMs: t.elapsedMs } })
  }

  /** 清掉画布上所有节点的运行染色 */
  function clearTrace() {
    for (const n of nodes.value) if (n.data.run) updateNodeData(n.id, { run: null })
  }

  /** 运行结束后抽屉自动聚焦的节点：失败→失败节点、挂起→审批节点、成功→end 节点 */
  function pickFocusNodeId() {
    const traces = runResult.value?.traces || []
    if (!traces.length) return ''
    const lastOf = s => { for (let i = traces.length - 1; i >= 0; i--) if (traces[i].status === s) return traces[i]; return null }
    const t = (runResult.value.status === 'failed' && lastOf('failed'))
      || (runResult.value.status === 'waiting_approval' && lastOf('waiting'))
      || [...traces].reverse().find(x => findNode(x.nodeId)?.data.nodeType === 'end')
      || traces[traces.length - 1]
    return (t && findNode(t.nodeId)) ? t.nodeId : ''
  }

  /** 收尾定位：聚焦关键节点并切到「运行输出」页签 */
  function focusAfterRun() {
    const focusId = pickFocusNodeId()
    if (focusId) selectNode(focusId)
    drawerTab.value = 'run'
    drawer.value = !!focusId
  }

  async function doRun() {
    // 必填入参前端先拦一层
    for (const p of startInputs.value) {
      if (p.required && !(runInputs.value[p.key] || '').trim()) { message.warning(`请填写入参 ${p.key}`); return }
    }
    closeStream()
    runModal.value = false
    clearTrace()
    try {
      // 异步提交：创建即返回 queued 的 run，随后订阅进度流
      const r = await runWorkflowAsync(workflowId.value, { ...runInputs.value })
      const run = r.data || {}
      runResult.value = { status: run.status, outputs: null, error: null, traces: [], runId: run.id }
      approvalInfo.value = null
      // 抽屉 body 依赖选中节点（v-if="selected"）：先聚焦关键节点再开，否则弹空壳
      drawerTab.value = 'run'
      if (run.status === 'queued') message.info('已进入运行队列…')
      streamAbort.value = subscribeWorkflowRun(workflowId.value, run.id, onStreamEvent, e => {
        message.error('进度流中断：' + (e.message || ''))
      })
    } catch (e) {
      message.error('运行失败：' + (e.message || ''))
    }
  }

  /** 进度流事件分发：按事件名转给各自的处理函数 */
  function onStreamEvent(name, payload) {
    if (name === 'snapshot') return onSnapshot(payload)
    if (name === 'trace') return onTrace(payload)
    if (name === 'node_start') return onNodeStart(payload)
    if (name === 'status') return onStatus(payload)
    if (name === 'done') return finalizeRun(payload)
    if (name === 'close') return onClose()
  }

  /** 订阅瞬间的快照：补齐订阅前已完成的节点（重连/迟到订阅不丢时间线） */
  function onSnapshot(payload) {
    const traces = (payload && payload.traces) || []
    runResult.value = { ...(runResult.value || {}), status: (payload && payload.status) || 'running', traces }
    for (const t of traces) applyTrace(t)
  }

  function onTrace(payload) {
    if (!payload) return
    if (runResult.value) runResult.value.traces = [...(runResult.value.traces || []), payload]
    applyTrace(payload)
  }

  /** 第 4 期并发可视化：节点开始执行 → 呼吸灯点亮；完成 trace 到达后按终态覆盖徽章 */
  function onNodeStart(payload) {
    if (payload && findNode(payload.nodeId)) updateNodeData(payload.nodeId, { run: { status: 'running' } })
  }

  function onStatus(payload) {
    if (!payload) return
    if (runResult.value) runResult.value.status = payload.status
    if (payload.status === 'running') message.info('开始执行…')
  }

  /** 流关闭但没收到 done：多为网络中断；提示用户可刷新查看 */
  function onClose() {
    if (runResult.value && !['success', 'failed', 'timeout'].includes(runResult.value.status)) {
      message.warning('进度流已断开，运行可能仍在后台进行；可打开「运行历史」查看最终结果')
    }
    closeStream()
  }

  /** 终态收口：用 done 事件里的 run 全量信息定格（traces 以服务端为准） */
  async function finalizeRun(payload) {
    closeStream()
    const traces = safeParse(payload && payload.nodeTraces) || (runResult.value?.traces || [])
    runResult.value = {
      status: (payload && payload.status) || 'failed',
      outputs: safeParse(payload && payload.outputs),
      error: payload && payload.error,
      traces,
      runId: (payload && payload.runId) || (runResult.value?.runId)
    }
    // 兜底：done 里若有增量未覆盖的节点（正常不会），按终态重染一遍
    for (const t of traces) applyTrace(t)
    // 清残留呼吸灯：终态仍未完成的节点（run 在该节点前失败/被跳过）不能一直亮着
    for (const n of nodes.value) {
      if (n.data.run && n.data.run.status === 'running') updateNodeData(n.id, { run: null })
    }
    if (runResult.value.status === 'success') {
      message.success('运行成功')
    } else if (runResult.value.status === 'waiting_approval') {
      try {
        const ar = await getWorkflowPendingApproval(workflowId.value, runResult.value.runId)
        approvalInfo.value = ar.data
      } catch (e) { approvalInfo.value = null }
      message.info('运行已挂起：等待人工审核')
    } else {
      message.error('运行失败：' + (runResult.value.error || '未知原因'))
    }
    focusAfterRun()
  }

  const ops = useFlowRunOps({ workflowId, busy, runResult, approvalInfo, findNode, updateNodeData, closeStream })

  const hist = useFlowHistory({ workflowId, findNode, updateNodeData, runResult, approvalInfo, historyModal, historyLoading, history, clearTrace, focusAfterRun })

  return {
    runModal, runInputs, runResult, approvalInfo,
    openRun, closeRunModal, doRun,
    closeStream, applyTrace, clearTrace,
    ...ops, ...hist
  }
}
