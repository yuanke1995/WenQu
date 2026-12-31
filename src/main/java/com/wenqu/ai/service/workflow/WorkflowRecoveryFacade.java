package com.wenqu.ai.service.workflow;

import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.model.WorkflowRun;

/**
 * 恢复侧门面（从 {@link WorkflowService} 抽出）：
 * 包装 {@link WorkflowRecoveryService} 并持有其宿主出口。
 */
@Component
final class WorkflowRecoveryFacade {

    private final WorkflowRecoveryService service = new WorkflowRecoveryService();
    private final WorkflowRecoveryService.Host host;

    WorkflowRecoveryFacade(ToolApprovalMapper toolApprovalMapper, WorkflowApprovalAdapter approvalAdapter,
                           WorkflowRunReadService runReadService, WorkflowRunAssembler assembler,
                           WorkflowRunSettler settler, WorkflowRunStreamService stream,
                           WorkflowEngine engine, WorkflowGraphRunner graphRunner) {
        this.host = new WorkflowRecoveryHost(toolApprovalMapper, approvalAdapter, runReadService, assembler,
                settler, stream, engine, graphRunner);
    }

    /** 审批裁决并恢复续跑（挂起-快照-短路重放，语义见 {@link WorkflowRecoveryService#approve}）。 */
    WorkflowRun approveRun(String workflowId, String runId, boolean approved) {
        return service.approve(host, workflowId, runId, approved);
    }

    /** 失败检查点续跑（语义见 {@link WorkflowRecoveryService#resume}）。 */
    WorkflowRun resumeRun(String workflowId, String runId) {
        return service.resume(host, workflowId, runId);
    }

    /** 某次运行的待审批信息（前端审批卡）；无则返回 null。 */
    ToolApproval pendingApproval(String workflowId, String runId) {
        return service.pendingApproval(host, workflowId, runId);
    }
}
