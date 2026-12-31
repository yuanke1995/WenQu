package com.wenqu.ai.service.workflow;

import java.util.Optional;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.util.RequestUser;

/**
 * {@link WorkflowRecoveryService.Host} 的实现（从 {@link WorkflowService} 抽出）。
 */
final class WorkflowRecoveryHost implements WorkflowRecoveryService.Host {

    private final ToolApprovalMapper toolApprovalMapper;
    private final WorkflowApprovalAdapter approvalAdapter;
    private final WorkflowRunReadService runReadService;
    private final WorkflowRunAssembler assembler;
    private final WorkflowRunSettler settler;
    private final WorkflowRunStreamService stream;
    private final WorkflowEngine engine;
    private final WorkflowGraphRunner graphRunner;

    WorkflowRecoveryHost(ToolApprovalMapper toolApprovalMapper, WorkflowApprovalAdapter approvalAdapter,
                         WorkflowRunReadService runReadService, WorkflowRunAssembler assembler,
                         WorkflowRunSettler settler, WorkflowRunStreamService stream,
                         WorkflowEngine engine, WorkflowGraphRunner graphRunner) {
        this.toolApprovalMapper = toolApprovalMapper;
        this.approvalAdapter = approvalAdapter;
        this.runReadService = runReadService;
        this.assembler = assembler;
        this.settler = settler;
        this.stream = stream;
        this.engine = engine;
        this.graphRunner = graphRunner;
    }

    @Override
    public WorkflowRun getRun(String workflowId, String runId) {
        return runReadService.getRun(workflowId, runId);
    }

    @Override
    public ToolApprovalMapper toolApprovalMapper() {
        return toolApprovalMapper;
    }

    @Override
    public WorkflowApprovalAdapter approvalAdapter() {
        return approvalAdapter;
    }

    @Override
    public WorkflowDsl parseDsl(String dslText) {
        return assembler.parseDsl(dslText);
    }

    @Override
    public WorkflowRunCtx newResumeCtx(WorkflowRun run) {
        return assembler.newResumeCtx(run);
    }

    @Override
    public void attachStream(String runId, WorkflowRunCtx ctx) {
        stream.beginRun(runId, RequestUser.uid());
        assembler.installStreamSinks(runId, ctx);
    }

    @Override
    public WorkflowEngine engine() {
        return engine;
    }

    @Override
    public Optional<OverAllState> invokeGraph(CompiledGraph compiled) throws Exception {
        return graphRunner.invoke(compiled);
    }

    @Override
    public void writeCheckpoint(WorkflowRun run, WorkflowRunCtx ctx) {
        settler.writeCheckpoint(run, ctx);
    }

    @Override
    public WorkflowRun finish(WorkflowRun run, WorkflowRunCtx ctx, String error) {
        return settler.finish(run, ctx, error);
    }

    @Override
    public WorkflowSuspendException findSuspend(Throwable t) {
        return settler.findSuspend(t);
    }

    @Override
    public int timeoutSecondsOf(RuntimeException e) {
        return WorkflowGraphRunner.RunTimeoutException.secondsOf(e);
    }

    @Override
    public boolean isTimeout(RuntimeException e) {
        return WorkflowGraphRunner.RunTimeoutException.is(e);
    }
}
