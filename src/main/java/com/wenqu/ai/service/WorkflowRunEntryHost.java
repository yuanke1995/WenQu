package com.wenqu.ai.service;

import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * {@link WorkflowRunEntryService.Host} 的实现（从 {@link WorkflowService} 抽出）。
 */
final class WorkflowRunEntryHost implements WorkflowRunEntryService.Host {

    private final WorkflowMapper workflowMapper;
    private final WorkflowRunMapper runMapper;
    private final ApiKeyMapper apiKeyMapper;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final ResourceVisibilityService visibility;
    private final WorkflowRunAssembler assembler;
    private final WorkflowRunExecutor executor;
    private final WorkflowDispatchService dispatchService;
    private final WorkflowRunStreamService stream;

    WorkflowRunEntryHost(WorkflowMapper workflowMapper, WorkflowRunMapper runMapper,
                         ApiKeyMapper apiKeyMapper, UserMapper userMapper,
                         UserRoleService userRoleService, ResourceVisibilityService visibility,
                         WorkflowRunAssembler assembler, WorkflowRunExecutor executor,
                         WorkflowDispatchService dispatchService, WorkflowRunStreamService stream) {
        this.workflowMapper = workflowMapper;
        this.runMapper = runMapper;
        this.apiKeyMapper = apiKeyMapper;
        this.userMapper = userMapper;
        this.userRoleService = userRoleService;
        this.visibility = visibility;
        this.assembler = assembler;
        this.executor = executor;
        this.dispatchService = dispatchService;
        this.stream = stream;
    }

    @Override
    public WorkflowMapper workflowMapper() {
        return workflowMapper;
    }

    @Override
    public WorkflowRunMapper runMapper() {
        return runMapper;
    }

    @Override
    public ApiKeyMapper apiKeyMapper() {
        return apiKeyMapper;
    }

    @Override
    public UserMapper userMapper() {
        return userMapper;
    }

    @Override
    public UserRoleService userRoleService() {
        return userRoleService;
    }

    @Override
    public ResourceVisibilityService visibility() {
        return visibility;
    }

    @Override
    public WorkflowDsl parseDsl(String dslText) {
        return assembler.parseDsl(dslText);
    }

    @Override
    public void assertProjectActive(Workflow row) {
        assembler.assertProjectActive(row);
    }

    @Override
    public WorkflowRun newRun(WorkflowRunEntryService.NewRunSpec spec) {
        return assembler.newRun(new WorkflowRunAssembler.NewRunCmd(
                spec.row(), spec.dslText(), spec.triggerType(), spec.triggeredBy(),
                spec.apiKeyId(), spec.version(), spec.dslSource(), spec.inputs()));
    }

    @Override
    public WorkflowRunCtx newCtx(String runId, WorkflowService.Principal p, Map<String, Object> inputs,
                                 Consumer<String> tokenSink, Consumer<List<String>> imageSink) {
        return assembler.newCtx(runId, p, inputs, tokenSink, imageSink);
    }

    @Override
    public void installStreamSinks(String runId, WorkflowRunCtx ctx) {
        assembler.installStreamSinks(runId, ctx);
    }

    @Override
    public void beginStream(String runId, String uid) {
        stream.beginRun(runId, uid);
    }

    @Override
    public void submitAsync(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl) {
        dispatchService.submitAsync(run, ctx, row, dsl);
    }

    @Override
    public void publishDone(String runId, WorkflowRun run) {
        stream.publishDone(runId, run);
    }

    @Override
    public WorkflowRun execute(WorkflowRunEntryService.ExecuteSpec spec) {
        return executor.execute(new WorkflowRunExecutor.RunCmd(
                spec.row(), spec.dslText(), spec.triggerType(), spec.triggeredBy(),
                spec.apiKeyId(), spec.version(), spec.dslSource(), spec.inputs(),
                spec.tokenSink(), spec.imageSink(), spec.p(), spec.wfDepth()));
    }
}
