package com.wenqu.ai.service.workflow;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.user.UserRoleService;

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
    public WorkflowRun newRun(Workflow row, String dslText, String triggerType, String triggeredBy,
                              String apiKeyId, Integer version, String dslSource, Map<String, Object> inputs) {
        return assembler.newRun(row, dslText, triggerType, triggeredBy, apiKeyId, version, dslSource, inputs);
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
    public WorkflowRun execute(Workflow row, String dslText, String triggerType, String triggeredBy,
                               String apiKeyId, Integer version, String dslSource,
                               Map<String, Object> inputs, Consumer<String> tokenSink,
                               Consumer<List<String>> imageSink, WorkflowService.Principal p, int wfDepth) {
        return executor.execute(row, dslText, triggerType, triggeredBy, apiKeyId, version, dslSource,
                inputs, tokenSink, imageSink, p, wfDepth);
    }
}
