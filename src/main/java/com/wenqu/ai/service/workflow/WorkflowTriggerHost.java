package com.wenqu.ai.service.workflow;

import java.util.Map;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.service.user.UserRoleService;
import lombok.RequiredArgsConstructor;

/**
 * {@link WorkflowTriggerService.Host} 的实现（从 {@link WorkflowService} 抽出）。
 */
@Component
@RequiredArgsConstructor
final class WorkflowTriggerHost implements WorkflowTriggerService.Host {

    private final WorkflowMapper workflowMapper;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final WorkflowQueryFacade queryFacade;
    private final WorkflowRunAssembler assembler;
    private final WorkflowRunExecutor executor;
    private final WorkflowDispatchService dispatchService;
    private final WorkflowRunStreamService stream;

    @Override
    public WorkflowMapper workflowMapper() {
        return workflowMapper;
    }

    @Override
    public Workflow requireManage(String id) {
        return queryFacade.requireManage(id);
    }

    @Override
    public void assertWorkspaceArchived(Workflow row, String scene) {
        assembler.assertWorkspaceArchived(row, scene);
    }

    @Override
    public void assertNoApprovalNode(WorkflowDsl dsl, String scene) {
        WorkflowRunEntryService.assertNoApprovalNode(dsl, scene);
    }

    @Override
    public WorkflowDsl parseDsl(String dslText) {
        return assembler.parseDsl(dslText);
    }

    @Override
    public WorkflowService.Principal principalOf(String uid) {
        return WorkflowService.Principal.ofUser(uid, userMapper, userRoleService);
    }

    @Override
    public WorkflowRun newRun(WorkflowTriggerService.NewRunCommand cmd) {
        return assembler.newRun(new WorkflowRunAssembler.NewRunCmd(
                cmd.row(), cmd.dslText(), cmd.triggerType(), cmd.triggeredBy(), null,
                cmd.row().getPublishedVersion(), cmd.dslSource(), cmd.inputs()));
    }

    @Override
    public WorkflowRunCtx newCtx(WorkflowRun run, WorkflowService.Principal p, Map<String, Object> inputs) {
        WorkflowRunCtx ctx = assembler.newCtx(run.getId(), p, inputs, null, null);
        stream.beginRun(run.getId(), run.getTriggeredBy());
        return ctx;
    }

    @Override
    public void installStreamSinks(String runId, WorkflowRunCtx ctx) {
        assembler.installStreamSinks(runId, ctx);
    }

    @Override
    public void submitAsync(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl) {
        dispatchService.submitAsync(run, ctx, row, dsl);
    }

    @Override
    public WorkflowRun executePublished(Workflow row, WorkflowService.Principal p) {
        return executor.execute(new WorkflowRunExecutor.RunCmd(
                row, row.getPublishedDsl(), "schedule", row.getUid(), null,
                row.getPublishedVersion(), "published", Map.of(), null, null, p, 0));
    }
}
