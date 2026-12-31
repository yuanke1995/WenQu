package com.wenqu.ai.service.workflow;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.WorkflowMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Workspace;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.service.ops.ScheduledJobService;
import com.wenqu.ai.service.workspace.WorkspaceService;
import com.wenqu.ai.thread.ThreadPoolManager;
import lombok.extern.slf4j.Slf4j;

/**
 * 「不是人点的」三类触发：定时、webhook 入站、事件订阅（从 {@link WorkflowService} 抽出）。
 *
 * <p>三者守卫完全同口径，差别只在失败处理面：
 * <ul>
 *   <li><b>定时</b>：没人看报错 → 跳过本轮并告警，不留失败记录；失败自动重试 1 次；</li>
 *   <li><b>webhook</b>：外部系统在等响应 → fail-loud（未发布 400、令牌错/未启用一律 404 不给枚举者探明）；</li>
 *   <li><b>事件</b>：调用方按「跳过并告警」处理 → 抛 BizException 由调用方兜。</li>
 * </ul>
 *
 * <p>三者都<b>只跑已发布版本</b>、都<b>拒绝含人工审核节点</b>（背后没有审批交互面，静默跳过审核比直接
 * 报错更危险），触发身份一律是<b>工作流创建者</b>（背后没有登录身份，资源判权全部收敛到归属人）。
 *
 * <p>拆出来的理由：这是「谁来触发」的一族，与运行编排/发布/查询无关；混在一起时，改一条守卫要在
 * 执行代码里翻找，而三条守卫一旦漂移就是某一路悄悄跑起了草稿。
 */
@Slf4j
final class WorkflowTriggerService {

    /** 单轮扫描最多触发的定时工作流数（防一次积压打满线程池） */
    private static final int SCHEDULE_SCAN_LIMIT = 20;
    /** 定时运行失败自动重试次数（计划：失败重试 1 次） */
    private static final int SCHEDULE_MAX_RETRY = 1;

    /** 定时/事件触发建 run 的参数包。 */
    record NewRunCommand(Workflow row, String dslText, String triggerType, String triggeredBy,
                         String dslSource, Map<String, Object> inputs) {
    }

    /** 宿主出口：建 run / 派发 / 执行与守卫所需的一切，都由 WorkflowService 提供。 */
    interface Host {
        WorkflowMapper workflowMapper();

        /** 取一条并要求管理权（不存在/无权按 404）。 */
        Workflow requireManage(String id);

        /** 归属工作区已归档则抛错（场景名进文案）。 */
        void assertWorkspaceArchived(Workflow row, String scene);

        /** 含人工审核节点则抛 BizException（场景名进文案）。 */
        void assertNoApprovalNode(WorkflowDsl dsl, String scene);

        WorkflowDsl parseDsl(String dslText);

        /** 触发者身份 = 归属人（无登录身份时的唯一口径）。 */
        WorkflowService.Principal principalOf(String uid);

        /** 建 run 记录（未落库）。 */
        WorkflowRun newRun(NewRunCommand cmd);

        /** 建运行上下文并挂上观测流。 */
        WorkflowRunCtx newCtx(WorkflowRun run, WorkflowService.Principal p, Map<String, Object> inputs);

        void installStreamSinks(String runId, WorkflowRunCtx ctx);

        /** 投异步派发池（排队/取消语义与调试运行一致）。 */
        void submitAsync(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl);

        /** 同步跑一次已发布版本（定时立即触发用）。 */
        WorkflowRun executePublished(Workflow row, WorkflowService.Principal p);
    }

    private final WorkflowMapper workflowMapper;
    private final WorkflowRunMapper runMapper;
    private final WorkspaceService projectService;
    private final QuotaCounterService quotaCounters;

    WorkflowTriggerService(WorkflowMapper workflowMapper, WorkflowRunMapper runMapper,
                           WorkspaceService projectService, QuotaCounterService quotaCounters) {
        this.workflowMapper = workflowMapper;
        this.runMapper = runMapper;
        this.projectService = projectService;
        this.quotaCounters = quotaCounters;
    }

    /**
     * 定时触发扫描（ScheduleCenter 周期调用）：取到期的启用定时工作流，<b>先推进 next_run_at 再异步派发</b>，
     * 防同一轮重复触发（与定时智能体任务同一范式）。只跑已发布版本；失败自动重试 1 次。
     *
     * @return 本轮派发的数量
     */
    int tickSchedules(Host host) {
        LocalDateTime now = LocalDateTime.now();
        List<Workflow> due = workflowMapper.selectList(new LambdaQueryWrapper<Workflow>()
                .eq(Workflow::getScheduleEnabled, 1)
                .isNotNull(Workflow::getScheduleNextRunAt)
                .le(Workflow::getScheduleNextRunAt, now)
                .orderByAsc(Workflow::getScheduleNextRunAt)
                .last("LIMIT " + SCHEDULE_SCAN_LIMIT));
        for (Workflow w : due) {
            LocalDateTime next = ScheduledJobService.nextRunAt(w.getScheduleCron(), w.getScheduleTimezone(), now);
            workflowMapper.update(null, new LambdaUpdateWrapper<Workflow>()
                    .eq(Workflow::getId, w.getId())
                    .set(Workflow::getScheduleNextRunAt, next));
            final String wid = w.getId();
            ThreadPoolManager.execute(() -> runScheduled(host, wid, 0));
        }
        return due.size();
    }

    /** 手动立即触发一次定时运行（管理权）：同步返回终态 run，便于在界面直接看 trace */
    WorkflowRun runScheduleNow(Host host, String id) {
        Workflow row = host.requireManage(id);
        assertActive(row);
        WorkflowRun run = runScheduledSync(host, row.getId());
        if (run == null){ throw new BizException("该工作流尚未发布：定时运行只跑已发布版本"); }
        return run;
    }

    /** 异步派发的定时运行：只跑已发布版本；失败重试 1 次 */
    private void runScheduled(Host host, String workflowId, int attempt) {
        try {
            WorkflowRun run = runScheduledSync(host, workflowId);
            if (run == null){ return; }
            if (attempt < SCHEDULE_MAX_RETRY
                    && (WorkflowRunStatus.FAILED.equals(run.getStatus())
                    || WorkflowRunStatus.TIMEOUT.equals(run.getStatus()))) {
                log.warn("[WORKFLOW] 定时运行失败将重试一次：workflow={} run={} err={}",
                        workflowId, run.getId(), run.getError());
                runScheduled(host, workflowId, attempt + 1);
            }
        } catch (Exception e) {
            log.warn("[WORKFLOW] 定时运行异常（已跳过本轮）：workflow={} err={}", workflowId, e.getMessage());
        }
    }

    /**
     * 跑一次已发布版本（定时触发）。未发布 / 已删除则跳过并告警（不产生 run 记录）；
     * 含人工审核节点也跳过（定时无审批交互面，与 API 触发同口径 fail-loud）。
     */
    private WorkflowRun runScheduledSync(Host host, String workflowId) {
        Workflow row = workflowMapper.selectById(workflowId);
        if (row == null){ return null; }
        if (archived(row)) {
            // 定时扫描没有人看报错：跳过本轮并告警（与「未发布」同口径），不留失败记录
            log.warn("[WORKFLOW] 定时触发跳过：{}（{}）归属的工作区已归档", row.getName(), row.getId());
            return null;
        }
        if (!published(row)) {
            log.warn("[WORKFLOW] 定时触发跳过：{}（{}）未发布（定时只跑已发布版本）", row.getName(), row.getId());
            return null;
        }
        try {
            host.assertNoApprovalNode(host.parseDsl(row.getPublishedDsl()), "定时触发");
        } catch (BizException e) {
            log.warn("[WORKFLOW] 定时触发跳过：{}（{}）{}", row.getName(), row.getId(), e.getMessage());
            return null;
        }
        return host.executePublished(row, host.principalOf(row.getUid()));
    }

    /**
     * Webhook 入站触发：按令牌定位工作流（令牌即凭证，URL 不暴露工作流 id；令牌错/未启用一律 404 不区分——
     * 不给枚举者探明「存在但没开」的信息）。异步入派发池（排队/取消语义与调试运行完全一致），
     * 立即返回 run 供外部系统核对。
     *
     * @param inputs 请求体整体作为开始节点入参（{{start.key}} 取值来源）
     */
    WorkflowRun runByWebhook(Host host, String token, Map<String, Object> inputs) {
        if (token == null || token.isBlank()){ throw new BizException(404, "webhook 不存在"); }
        Workflow row = workflowMapper.selectOne(new LambdaQueryWrapper<Workflow>()
                .eq(Workflow::getWebhookToken, token.trim())
                .last("LIMIT 1"));
        if (row == null || !Integer.valueOf(1).equals(row.getWebhookEnabled())) {
            throw new BizException(404, "webhook 不存在");
        }
        host.assertWorkspaceArchived(row, "webhook 触发");
        if (!published(row)) {
            throw new BizException(400, "工作流尚未发布：webhook 只跑已发布版本");
        }
        WorkflowDsl dsl = host.parseDsl(row.getPublishedDsl());   // 入队前解析：坏 DSL 立即报错，不占队列
        host.assertNoApprovalNode(dsl, "webhook 触发");
        return startAsyncPublishedRun(host, row, "webhook", dsl, inputs);
    }

    /**
     * 事件触发运行（由 {@code WorkflowEventTriggerService} 派发）：守卫与定时同口径——
     * 未发布/含审批节点抛 BizException（调用方按「跳过并告警」处理），归档拒绝。
     */
    WorkflowRun runByEvent(Host host, String workflowId, Map<String, Object> inputs) {
        Workflow row = workflowMapper.selectById(workflowId);
        if (row == null){ return null; }
        if (!published(row)) {
            throw new BizException("工作流「" + row.getName() + "」未发布：事件触发只跑已发布版本");
        }
        host.assertWorkspaceArchived(row, "事件触发");
        WorkflowDsl dsl = host.parseDsl(row.getPublishedDsl());
        host.assertNoApprovalNode(dsl, "事件触发");
        return startAsyncPublishedRun(host, row, "event", dsl, inputs);
    }

    /** 已发布版本的异步入队（webhook/事件触发共用）：建 run+ctx、挂运行流、投派发池 */
    private WorkflowRun startAsyncPublishedRun(Host host, Workflow row, String triggerType, WorkflowDsl dsl,
                                               Map<String, Object> inputs) {
        WorkflowService.Principal p = host.principalOf(row.getUid());
        WorkflowRun run = host.newRun(new NewRunCommand(
                row, row.getPublishedDsl(), triggerType, row.getUid(), "published", inputs));
        run.setStatus("queued");
        WorkflowRunCtx ctx = host.newCtx(run, p, inputs);
        host.installStreamSinks(run.getId(), ctx);
        if (!quotaCounters.acquireWorkflow(run.getTenantId(), run.getTriggeredBy(), run.getApiKeyId())) {
            throw new BizException(429, "工作流并发运行数已达上限，请稍后再试");
        }
        try {
            runMapper.insert(run);
        } catch (RuntimeException e) {
            quotaCounters.releaseWorkflow(run.getTenantId(), run.getTriggeredBy(), run.getApiKeyId());
            throw e;
        }
        host.submitAsync(run, ctx, row, dsl);
        return run;
    }

    private static boolean published(Workflow row) {
        return "published".equals(row.getStatus())
                && row.getPublishedDsl() != null && !row.getPublishedDsl().isBlank();
    }

    /** 归档=收工：定时跳过本轮，其余触发 fail-loud（场景文案由宿主给）。 */
    private boolean archived(Workflow row) {
        if (row.getWorkspaceId() == null || row.getWorkspaceId().isBlank()){ return false; }
        Workspace p = projectService.byId(row.getWorkspaceId());
        return p != null && Workspace.STATUS_ARCHIVED.equals(p.getStatus());
    }

    /** 立即触发前的归档校验（管理面直接报错，让人知道为什么没跑）。 */
    private void assertActive(Workflow row) {
        if (archived(row)) {
            throw new BizException("工作区已归档：恢复后才能运行");
        }
    }
}
