package com.wenqu.ai.service.workflow;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.UserMapper;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.user.UserRoleService;
import com.wenqu.ai.service.workflowtool.WorkflowToolService;

/**
 * 运行入口：外部 API Key 触发、智能体绑定触发、画布调试（同步/异步）（从 {@link WorkflowService} 抽出）。
 *
 * <p>三条入口的差别只在「跑哪份 DSL」与「谁来当触发者」：
 * <ul>
 *   <li><b>api / agent</b>：跑已发布版本；触发者 = API Key 归属用户 / 传入的 Principal；</li>
 *   <li><b>调试</b>：有管理权跑<b>草稿</b>（改画布即改行为），共享只读跑已发布版本。</li>
 * </ul>
 *
 * <p>两条硬口径：
 * <ul>
 *   <li><b>不存在与不可见一律 404</b>，不泄露存在性；</li>
 *   <li><b>没有审批交互面的入口遇到审核节点 fail-loud</b>，绝不静默自动放行。</li>
 * </ul>
 *
 * <p>拆出来的理由：这是「谁、跑哪份、按什么身份」的入口判定，与执行内核/发布/查询无关。
 */
final class WorkflowRunEntryService {

    private final QuotaCounterService quotaCounters;

    WorkflowRunEntryService(QuotaCounterService quotaCounters) {
        this.quotaCounters = quotaCounters;
    }

    /** 宿主出口：可见性、执行、派发与上下文装配。 */
    interface Host {
        WorkflowMapper workflowMapper();

        WorkflowRunMapper runMapper();

        ApiKeyMapper apiKeyMapper();

        UserMapper userMapper();

        UserRoleService userRoleService();

        ResourceVisibilityService visibility();

        WorkflowDsl parseDsl(String dslText);

        /** 归属工作区已归档则不许运行（fail-loud）。 */
        void assertWorkspaceActive(Workflow row);

        /** 建 run 记录（未落库）。 */
        WorkflowRun newRun(NewRunSpec spec);

        WorkflowRunCtx newCtx(String runId, WorkflowService.Principal p, Map<String, Object> inputs,
                              Consumer<String> tokenSink, Consumer<List<String>> imageSink);

        void installStreamSinks(String runId, WorkflowRunCtx ctx);

        /** 挂运行总线（排队期即可订阅）。 */
        void beginStream(String runId, String uid);

        void submitAsync(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl);

        /** 终态关流（取消排队也要让订阅者收到终态）。 */
        void publishDone(String runId, WorkflowRun run);

        /** 同步执行（语义见 WorkflowService#execute）。 */
        WorkflowRun execute(ExecuteSpec spec);
    }

    /** 建 run 记录的输入。 */
    record NewRunSpec(Workflow row, String dslText, String triggerType, String triggeredBy,
                      String apiKeyId, Integer version, String dslSource, Map<String, Object> inputs) {
        WorkflowRunAssembler.NewRunCmd toCmd() {
            return new WorkflowRunAssembler.NewRunCmd(row, dslText, triggerType, triggeredBy,
                    apiKeyId, version, dslSource, inputs);
        }
    }

    /** 同步执行的输入。 */
    record ExecuteSpec(Workflow row, String dslText, String triggerType, String triggeredBy,
                       String apiKeyId, Integer version, String dslSource,
                       Map<String, Object> inputs, Consumer<String> tokenSink,
                       Consumer<List<String>> imageSink, WorkflowService.Principal p, int wfDepth) {
        WorkflowRunExecutor.RunCmd toCmd() {
            return new WorkflowRunExecutor.RunCmd(row, dslText, triggerType, triggeredBy,
                    apiKeyId, version, dslSource, inputs, tokenSink, imageSink, p, wfDepth);
        }
    }

    /** 智能体对话触发的输入。 */
    record AgentRunSpec(String workflowId, Map<String, Object> inputs, WorkflowService.Principal p,
                        Consumer<String> tokenSink, Consumer<List<String>> imageSink, int wfDepth) {
    }

    /** 本次运行要跑哪份 DSL。 */
    private record RunTarget(String dslText, Integer version, String dslSource) {
    }

    /**
     * 外部 API Key 触发：跑<b>已发布</b> DSL。未发布 → fail-loud（外部集成在发布前调会拿到明确原因，
     * 而不是跑一份随时会变的草稿）。
     */
    WorkflowRun runByApi(Host host, String workflowId, Map<String, Object> inputs, String apiKeyId) {
        WorkflowService.Principal p = resolvePrincipal(host, apiKeyId);
        Workflow row = loadVisible(host, workflowId, p);
        requirePublished(row, "API 触发只跑已发布版本（请先在画布发布）");
        assertNoApprovalNode(host.parseDsl(row.getPublishedDsl()), "API 触发");
        return host.execute(new ExecuteSpec(row, row.getPublishedDsl(), "api", p.uid(), apiKeyId,
                row.getPublishedVersion(), "published", inputs, null, null, p, 0));
    }

    /** 外部调用方查运行记录（补查/回溯用）：可见性口径与触发一致（不可见一律 404） */
    WorkflowRun getRunForApi(Host host, String workflowId, String runId, String apiKeyId) {
        WorkflowService.Principal p = resolvePrincipal(host, apiKeyId);
        loadVisible(host, workflowId, p);
        WorkflowRun r = host.runMapper().selectById(runId);
        if (r == null || !workflowId.equals(r.getWorkflowId())) {
            throw new BizException(404, "运行记录不存在");
        }
        return r;
    }

    /**
     * 触发者身份解析：带 API Key → Key 的归属用户（外部调用方没有登录令牌，
     * ThreadLocal 里是 SYSTEM，必须回查 Key 归属）；否则 → 当前登录用户。
     */
    private static WorkflowService.Principal resolvePrincipal(Host host, String apiKeyId) {
        if (apiKeyId != null && !apiKeyId.isBlank()) {
            var key = host.apiKeyMapper().selectById(apiKeyId);
            if (key == null || key.getCreatedBy() == null) {
                throw new BizException(403, "API Key 无效（未绑定归属用户）");
            }
            return WorkflowService.Principal.ofUser(key.getCreatedBy(), host.userMapper(), host.userRoleService());
        }
        return WorkflowService.Principal.current();
    }

    /** 按可见性取工作流（不存在与不可见都按 404，不泄露存在性） */
    private static Workflow loadVisible(Host host, String workflowId, WorkflowService.Principal p) {
        Workflow row = host.workflowMapper().selectById(workflowId);
        if (row == null){ throw new BizException(404, "工作流不存在"); }
        if (!host.visibility().canRead(vp(p), row.getUid())) {
            throw new BizException(404, "工作流不存在");
        }
        return row;
    }

    /**
     * 智能体对话触发（chatflow）：跑<b>已发布</b> DSL，llm 节点的流式 token 经 {@code tokenSink} 透传。
     * <p>{@code wfDepth} 是本轮已处于的嵌套层数（0=顶层轮），超过防环上限直接拒绝——
     * 工作流的子智能体节点会再起完整一轮问答，那轮若再调工作流就形成递归。
     */
    WorkflowRun runForAgent(Host host, AgentRunSpec spec) {
        String workflowId = spec.workflowId();
        Map<String, Object> inputs = spec.inputs();
        WorkflowService.Principal p = spec.p();
        Consumer<String> tokenSink = spec.tokenSink();
        Consumer<List<String>> imageSink = spec.imageSink();
        int wfDepth = spec.wfDepth();
        if (wfDepth > WorkflowToolService.MAX_WF_DEPTH) {
            throw new BizException("工作流嵌套过深（已连续 " + (wfDepth - 1) + " 层）：工作流的子智能体节点"
                    + "与智能体的工作流工具/工作流绑定相互调用会形成递归，已按防环上限（"
                    + WorkflowToolService.MAX_WF_DEPTH
                    + " 层）截断，请检查相关配置");
        }
        Workflow row = host.workflowMapper().selectById(workflowId);
        if (row == null){ throw new BizException(404, "工作流不存在"); }
        requirePublished(row, "请先在画布发布后再使用该智能体");
        if (!host.visibility().canRead(vp(p), row.getUid())) {
            throw new BizException(404, "工作流不存在");
        }
        assertNoApprovalNode(host.parseDsl(row.getPublishedDsl()), "智能体对话");
        return host.execute(new ExecuteSpec(row, row.getPublishedDsl(), "agent", p.uid(), null,
                row.getPublishedVersion(), "published", inputs, tokenSink, imageSink, p, wfDepth));
    }

    /**
     * 同步调试运行：失败不抛（返回 status=failed 的 run，error 带原因）——调试入口要让用户拿到 trace。
     */
    WorkflowRun run(Host host, String id, Map<String, Object> inputs) {
        WorkflowService.Principal p = WorkflowService.Principal.current();
        Workflow row = loadVisible(host, id, p);
        host.assertWorkspaceActive(row);
        RunTarget t = resolveRunTarget(host, row, p);
        return host.execute(new ExecuteSpec(row, t.dslText(), "manual", p.uid(), null, t.version(),
                t.dslSource(), inputs, null, null, p, 0));
    }

    /**
     * 异步调试运行——创建即返回 {@code status=queued} 的 run，实际执行在派发池里跑。
     * DSL 在入队前先解析（坏图 fail-loud，不占队列）。
     */
    WorkflowRun runAsync(Host host, String id, Map<String, Object> inputs) {
        WorkflowService.Principal p = WorkflowService.Principal.current();
        Workflow row = loadVisible(host, id, p);
        host.assertWorkspaceActive(row);
        RunTarget t = resolveRunTarget(host, row, p);
        WorkflowDsl dsl = host.parseDsl(t.dslText());   // 入队前解析：坏 DSL 立即报错，不占用队列
        WorkflowRun run = host.newRun(new NewRunSpec(row, t.dslText(), "manual", p.uid(), null,
                t.version(), t.dslSource(), inputs));
        run.setStatus("queued");
        WorkflowRunCtx ctx = host.newCtx(run.getId(), p, inputs, null, null);
        host.beginStream(run.getId(), p.uid());   // 排队期就能订阅，中途刷新也接得回时间线
        host.installStreamSinks(run.getId(), ctx);
        if (!quotaCounters.acquireWorkflow(run.getTenantId(), run.getTriggeredBy(), run.getApiKeyId())) {
            throw new BizException(429, "工作流并发运行数已达上限，请稍后再试");
        }
        try {
            host.runMapper().insert(run);
        } catch (RuntimeException e) {
            quotaCounters.releaseWorkflow(run.getTenantId(), run.getTriggeredBy(), run.getApiKeyId());
            throw e;
        }
        host.submitAsync(run, ctx, row, dsl);
        return run;
    }

    /**
     * 取消排队中的运行：条件更新 queued→failed，与任务启动的 queued→running 互斥——
     * 只有一个能成功。已在运行 / 已结束则报错（不做中断式取消：运行中的 LLM/HTTP 节点无法安全打断）。
     */
    WorkflowRun cancelQueued(Host host, String workflowId, String runId) {
        WorkflowService.Principal p = WorkflowService.Principal.current();
        loadVisible(host, workflowId, p);
        WorkflowRun run = host.runMapper().selectById(runId);
        if (run == null || !workflowId.equals(run.getWorkflowId())) {
            throw new BizException(404, "运行记录不存在");
        }
        String reason = "已取消排队（用户取消）";
        int updated = host.runMapper()
            .update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<WorkflowRun>()
                .eq(WorkflowRun::getId, runId)
                .eq(WorkflowRun::getStatus, "queued")
                .set(WorkflowRun::getStatus, "failed")
                .set(WorkflowRun::getError, reason)
                .set(WorkflowRun::getFinishedAt, java.time.LocalDateTime.now()));
        if (updated == 0) {
            throw new BizException("该运行已开始或已结束，无法取消排队");
        }
        run.setStatus("failed");
        run.setError(reason);
        run.setFinishedAt(java.time.LocalDateTime.now());
        run.setDurationMs(0L);
        quotaCounters.releaseWorkflow(run.getTenantId(), run.getTriggeredBy(), run.getApiKeyId());
        host.publishDone(runId, run);
        return run;
    }

    /** 本次调试运行要跑哪份 DSL（管理权→草稿；非创建者走不到这里——可见即本人）。 */
    private static RunTarget resolveRunTarget(Host host, Workflow row, WorkflowService.Principal p) {
        if (host.visibility().canManage(vp(p), row.getUid())) {
            return new RunTarget(row.getDsl(), null, "draft");
        }
        requirePublished(row, "请先在画布发布后再运行");
        return new RunTarget(row.getPublishedDsl(), row.getPublishedVersion(), "published");
    }

    /** 人工审核节点在无审批交互面的触发方式下 fail-loud（不静默自动放行）。 */
    static void assertNoApprovalNode(WorkflowDsl dsl, String triggerName) {
        if (dsl.getNodes() == null){ return; }
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if ("approval".equals(n.getType())) {
                throw new BizException(triggerName + "不支持人工审核节点（节点「" + n.getId()
                        + "」）：审核需要人在回路的交互面，请在画布调试运行中处理，或从发布版本里移除该节点");
            }
        }
    }

    private static void requirePublished(Workflow row, String hint) {
        if ("published".equals(row.getStatus())
                && row.getPublishedDsl() != null && !row.getPublishedDsl().isBlank()) {
            return;
        }
        throw new BizException("工作流「" + row.getName() + "」尚未发布：" + hint);
    }

    private static ResourceVisibilityService.Principal vp(WorkflowService.Principal p) {
        return new ResourceVisibilityService.Principal(p.uid(), p.departmentId(), p.role());
    }
}
