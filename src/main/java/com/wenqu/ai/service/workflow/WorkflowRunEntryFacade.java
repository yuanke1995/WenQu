package com.wenqu.ai.service.workflow;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.user.UserRoleService;

/**
 * 运行入口门面（从 {@link WorkflowService} 抽出）：
 * 包装 {@link WorkflowRunEntryService} 并持有其宿主出口。
 */
@Component
final class WorkflowRunEntryFacade {

    private final WorkflowRunEntryService service;
    private final WorkflowRunEntryService.Host host;

    WorkflowRunEntryFacade(WorkflowMapper workflowMapper, WorkflowRunMapper runMapper,
                           ApiKeyMapper apiKeyMapper, UserMapper userMapper,
                           UserRoleService userRoleService, ResourceVisibilityService visibility,
                           WorkflowRunAssembler assembler, WorkflowRunExecutor executor,
                           WorkflowDispatchService dispatchService, WorkflowRunStreamService stream,
                           QuotaCounterService quotaCounters) {
        this.service = new WorkflowRunEntryService(quotaCounters);
        this.host = new WorkflowRunEntryHost(workflowMapper, runMapper, apiKeyMapper, userMapper,
                userRoleService, visibility, assembler, executor, dispatchService, stream);
    }

    /** 外部 API Key 触发（语义见 {@link WorkflowRunEntryService#runByApi}）。 */
    WorkflowRun runByApi(String workflowId, Map<String, Object> inputs, String apiKeyId) {
        return service.runByApi(host, workflowId, inputs, apiKeyId);
    }

    /** 外部调用方查运行记录：可见性口径与触发一致（不可见一律 404） */
    WorkflowRun getRunForApi(String workflowId, String runId, String apiKeyId) {
        return service.getRunForApi(host, workflowId, runId, apiKeyId);
    }

    /** 智能体对话触发的可选通道：图片回调与嵌套深度。 */
    record AgentRunOptions(Consumer<List<String>> imageSink, int wfDepth) {
    }

    /** 智能体绑定的对话型运行（跑已发布版本，token 流式透传）。 */
    WorkflowRun runForAgent(String workflowId, Map<String, Object> inputs, WorkflowService.Principal p,
                            Consumer<String> tokenSink) {
        return runForAgent(workflowId, inputs, p, tokenSink, new AgentRunOptions(null, 0));
    }

    /** 智能体对话触发（带图片通道）：retrieval 节点完成图片编号后回调有序 URL 列表。 */
    WorkflowRun runForAgent(String workflowId, Map<String, Object> inputs, WorkflowService.Principal p,
                            Consumer<String> tokenSink, Consumer<List<String>> imageSink) {
        return runForAgent(workflowId, inputs, p, tokenSink, new AgentRunOptions(imageSink, 0));
    }

    /** 智能体对话触发（带嵌套深度，防环上限见 {@link WorkflowRunEntryService#runForAgent}）。 */
    WorkflowRun runForAgent(String workflowId, Map<String, Object> inputs, WorkflowService.Principal p,
                            Consumer<String> tokenSink, AgentRunOptions opts) {
        return service.runForAgent(host, new WorkflowRunEntryService.AgentRunSpec(
                workflowId, inputs, p, tokenSink, opts.imageSink(), opts.wfDepth()));
    }

    /** 同步调试运行：失败不抛（返回 status=failed 的 run，error 带原因）。 */
    WorkflowRun run(String id, Map<String, Object> inputs) {
        return service.run(host, id, inputs);
    }

    /** 异步调试运行：创建即返回 queued，执行在派发池里跑。 */
    WorkflowRun runAsync(String id, Map<String, Object> inputs) {
        return service.runAsync(host, id, inputs);
    }

    /** 取消排队中的运行（语义见 {@link WorkflowRunEntryService#cancelQueued}）。 */
    WorkflowRun cancelQueuedRun(String workflowId, String runId) {
        return service.cancelQueued(host, workflowId, runId);
    }
}
