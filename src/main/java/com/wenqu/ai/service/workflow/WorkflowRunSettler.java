package com.wenqu.ai.service.workflow;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.service.org.NotificationService;

/**
 * 运行终态收口（从 {@link WorkflowService} 抽出）：写终态、进度流收口、终态回调与站内通知、检查点快照。
 */
@Component
final class WorkflowRunSettler {

    private final WorkflowMapper workflowMapper;
    private final WorkflowRunMapper runMapper;
    private final WorkflowRunStreamService stream;
    private final NotificationService notificationService;
    private final WorkflowCallbackNotifier callbackNotifier;
    private final QuotaCounterService quotaCounters;

    WorkflowRunSettler(WorkflowMapper workflowMapper, WorkflowRunMapper runMapper,
                       WorkflowRunStreamService stream, NotificationService notificationService,
                       QuotaCounterService quotaCounters) {
        this.workflowMapper = workflowMapper;
        this.runMapper = runMapper;
        this.stream = stream;
        this.notificationService = notificationService;
        this.callbackNotifier = new WorkflowCallbackNotifier(workflowMapper);
        this.quotaCounters = quotaCounters;
    }

    /** 收口：写终态 + trace + 耗时（error 非空时仅在 run 还在 running 才置 failed——timeout 等终态由调用方先行设定） */
    WorkflowRun finish(WorkflowRun run, WorkflowRunCtx ctx, String error) {
        if (error != null && WorkflowRunStatus.RUNNING.equals(run.getStatus())){
            run.setStatus(WorkflowRunStatus.FAILED);
        }
        run.setError(error == null ? null : WorkflowRunCtx.abbreviate(error, 1000));
        run.setNodeTraces(JSON.toJSONString(ctx.tracesSnapshot()));
        run.setFinishedAt(LocalDateTime.now());
        run.setDurationMs(System.currentTimeMillis() - ctx.t0);
        runMapper.updateById(run);
        if (WorkflowRunStreamService.isTerminal(run.getStatus())) {
            // 终态释放 concurrency.workflow（挂起 waiting_approval 仍占并发，等终态收口释放）
            quotaCounters.releaseWorkflow(run.getTenantId(), run.getTriggeredBy(), run.getApiKeyId());
        }
        callbackNotifier.fire(run);   // 终态回调（配置了才发；异步、失败不影响收口）
        notifyRunOutcome(run);           // 站内通知（旁路，失败不影响收口）
        // 进度流收口：终态关流；挂起（非终态）只推状态、保持流打开（等审批/超时回收再关）
        if (WorkflowRunStreamService.isTerminal(run.getStatus())) {
            stream.publishDone(run.getId(), run);
        } else {
            stream.publishStatus(run.getId(), run.getStatus(), null);
        }
        return run;
    }

    /**
     * 运行终态/挂起的站内通知（通知是旁路，内部已全捕获，失败不影响收口）：
     * <ul>
     *   <li><b>挂起待审核</b>：一律通知发起人——挂起意味着"等人裁决"，人在画布前也可能中途离开；</li>
     *   <li><b>失败/超时</b>：非 manual 触发才通知——manual 的发起人正在画布前看 SSE 实时进度，
     *       通知是噪音；schedule/api/agent 触发的发起人此时不在现场，必须可感知。</li>
     * </ul>
     */
    private void notifyRunOutcome(WorkflowRun run) {
        String status = run.getStatus();
        if (WorkflowRunStatus.WAITING_APPROVAL.equals(status)) {
            notificationService.create(new NotificationService.NotifyCmd(run.getTriggeredBy(),
                    Notification.TYPE_WORKFLOW_APPROVAL,
                    "工作流「" + workflowName(run.getWorkflowId()) + "」运行挂起待审核",
                    "运行已在人工审核节点暂停，前往工作流画布查看并裁决。",
                    "workflow", run.getWorkflowId(), "approve:" + run.getId(), run.getId()));
        } else if ((WorkflowRunStatus.FAILED.equals(status) || WorkflowRunStatus.TIMEOUT.equals(status))
                && !"manual".equals(run.getTriggerType())) {
            String type = WorkflowRunStatus.TIMEOUT.equals(status)
                    ? Notification.TYPE_WORKFLOW_TIMEOUT : Notification.TYPE_WORKFLOW_FAILED;
            notificationService.create(new NotificationService.NotifyCmd(run.getTriggeredBy(), type,
                    "工作流「" + workflowName(run.getWorkflowId()) + "」运行"
                            + (WorkflowRunStatus.TIMEOUT.equals(status) ? "超时" : "失败"),
                    (run.getError() == null || run.getError().isBlank()) ? null : run.getError(),
                    "workflow", run.getWorkflowId(), "wf:" + run.getWorkflowId(), null));
        }
    }

    /** 工作流名（通知文案用；行已删/不存在时回落 ID，不让通知发不出去） */
    private String workflowName(String workflowId) {
        Workflow w = workflowMapper.selectById(workflowId);
        return w == null ? workflowId : w.getName();
    }

    /**
     * 失败检查点：failed/timeout 收口前，把<b>已成功节点的全量输出</b>写进 run.state_snapshot
     * （挂起-快照-短路重放范式的失败场景复用）。快照为空（第一个节点都没跑成）时不写——
     * 没有可恢复的内容，续跑等价于重跑，前端不展示「续跑」入口。
     */
    void writeCheckpoint(WorkflowRun run, WorkflowRunCtx ctx) {
        if (ctx.fullOutputs.isEmpty()){ return; }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("outputs", ctx.fullOutputs);
        run.setStateSnapshot(JSON.toJSONString(snapshot));
    }

    /** 异常链里找挂起信号（框架会把节点异常包进 ExecutionException/CompletionException） */
    WorkflowSuspendException findSuspend(Throwable t) {
        while (t != null) {
            if (t instanceof WorkflowSuspendException s){ return s; }
            t = t.getCause();
        }
        return null;
    }
}
