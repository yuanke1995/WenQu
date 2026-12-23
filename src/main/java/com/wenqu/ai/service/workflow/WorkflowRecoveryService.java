package com.wenqu.ai.service.workflow;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.util.RequestUser;

/**
 * 「挂起-快照-短路重放」的恢复侧：人工审核裁决后续跑、失败检查点续跑（从 {@link WorkflowService} 抽出）。
 *
 * <p>两条路径共用同一套机制，但状态门不同，混写会把门判错：
 * <ul>
 *   <li><b>审批</b>：仅 {@code waiting_approval} + 有 PENDING 审批记录可裁决；裁决值随快照交给审核节点路由；</li>
 *   <li><b>续跑</b>：仅 {@code failed}/{@code timeout} 且带检查点快照；续跑撞上审核节点要<b>落回</b>
 *       {@code waiting_approval}（审批超时终止后再续跑就会走到这里）。</li>
 * </ul>
 *
 * <p>共同点：只有运行发起人能操作；已成功节点<b>短路回放</b>（不再消耗 LLM），执行用 run 锁定的 DSL
 * 快照而非当前草稿——改画布不影响这次运行的延续语义。
 *
 * <p>拆出来的理由：这是「状态机恢复」一族，与触发/编排/查询无关；它自己不做执行，只经
 * {@link Host} 拿到图执行与收口能力。
 */
final class WorkflowRecoveryService {

    /** 宿主出口：run 读取、审批表、图执行与收口（都在 WorkflowService 上，不复制依赖）。 */
    interface Host {
        WorkflowRun getRun(String workflowId, String runId);

        ToolApprovalMapper toolApprovalMapper();

        WorkflowDsl parseDsl(String dslText);

        /** 装运行上下文：与调试运行同一套全局取值口径。 */
        WorkflowRunCtx newResumeCtx(WorkflowRun run);

        /** 续跑同样要在总线上并边跑边亮。 */
        void attachStream(String runId, WorkflowRunCtx ctx);

        WorkflowEngine engine();

        Optional<com.alibaba.cloud.ai.graph.OverAllState> invokeGraph(
                com.alibaba.cloud.ai.graph.CompiledGraph compiled) throws Exception;

        /** 失败检查点：已成功节点的全量输出进快照（空则不写）。 */
        void writeCheckpoint(WorkflowRun run, WorkflowRunCtx ctx);

        WorkflowRun finish(WorkflowRun run, WorkflowRunCtx ctx, String error);

        WorkflowSuspendException findSuspend(Throwable t);

        /** run 级超时信号（由宿主定义，携带秒数）。 */
        int timeoutSecondsOf(RuntimeException e);

        boolean isTimeout(RuntimeException e);
    }

    /**
     * 审批裁决并恢复续跑：仅运行发起人可裁决；快照里的已完成节点输出直接回放（不再执行节点体），
     * 只有挂起的审核节点与其下游真正执行。恢复在本次请求内同步完成——接口返回的就是终态 run。
     */
    WorkflowRun approve(Host host, String workflowId, String runId, boolean approved) {
        WorkflowRun run = host.getRun(workflowId, runId);
        if (!WorkflowRunStatus.WAITING_APPROVAL.equals(run.getStatus())) {
            throw new BizException("该运行不在等待审批状态（当前：" + run.getStatus() + "）");
        }
        if (!RequestUser.uid().equals(run.getTriggeredBy())) {
            throw new BizException(403, "仅运行发起人可审批");
        }
        ToolApproval rec = host.toolApprovalMapper().selectOne(new LambdaQueryWrapper<ToolApproval>()
                .eq(ToolApproval::getSessionId, runId)
                .eq(ToolApproval::getStatus, "PENDING")
                .last("LIMIT 1"));
        if (rec == null) {
            throw new BizException("未找到待处理的审批记录（可能已超时回收）");
        }
        rec.setStatus(approved ? "APPROVED" : "REJECTED");
        rec.setResolvedAt(LocalDateTime.now());
        host.toolApprovalMapper().updateById(rec);

        Map<String, Object> snapshot = JSON.parseObject(run.getStateSnapshot() == null ? "{}" : run.getStateSnapshot());
        String pendingNode = snapshot.get("pendingNode") == null ? "" : String.valueOf(snapshot.get("pendingNode"));
        WorkflowDsl dsl = host.parseDsl(run.getDslSnapshot());
        WorkflowRunCtx ctx = host.newResumeCtx(run);
        host.attachStream(runId, ctx);
        // 快照回填：已完成节点输出短路回放；裁决传给审核节点路由
        restoreOutputs(snapshot, ctx, false);
        ctx.approvalDecisions.put(pendingNode, approved);
        restoreTraces(run, ctx);
        try {
            host.engine().resolveModels(dsl, ctx);
            Optional<com.alibaba.cloud.ai.graph.OverAllState> result =
                    host.invokeGraph(host.engine().compile(dsl, ctx));
            if (result.isEmpty()) {
                throw new BizException("恢复执行未返回终态（可能被步数上限截断，workflow.maxSteps=" + ctx.maxSteps + "）");
            }
            run.setStatus(WorkflowRunStatus.SUCCESS);
            run.setOutputs(JSON.toJSONString(host.engine().extractOutputs(dsl, result.get())));
            run.setStateSnapshot(null);
            return host.finish(run, ctx, null);
        } catch (RuntimeException e) {
            return finishApprovalFailure(host, run, ctx, e);
        } catch (Exception e) {
            return host.finish(run, ctx, messageOf(e));
        }
    }

    private static WorkflowRun finishApprovalFailure(Host host, WorkflowRun run, WorkflowRunCtx ctx,
                                                     RuntimeException e) {
        if (host.isTimeout(e)) {
            run.setStatus(WorkflowRunStatus.TIMEOUT);
            return host.finish(run, ctx, "恢复执行超时（" + host.timeoutSecondsOf(e)
                    + " 秒未跑完，workflow.runTimeoutSeconds，0=不限制）");
        }
        if (e instanceof BizException biz){ return host.finish(run, ctx, biz.getMessage()); }
        return host.finish(run, ctx, messageOf(e));
    }

    /**
     * 失败检查点续跑：仅运行发起人可续跑；按 run 锁定的 DSL 快照恢复执行，
     * <b>已成功节点短路回放</b>（不重复消耗 LLM 调用），只有失败节点与其下游真正执行。
     * <p>状态门：failed / timeout 且带检查点快照才可续跑（waiting_approval 走审批接口；
     * running / success 没有续跑语义）；成功后清快照，再失败则落<b>新的</b>检查点。
     */
    WorkflowRun resume(Host host, String workflowId, String runId) {
        WorkflowRun run = host.getRun(workflowId, runId);
        if (!WorkflowRunStatus.FAILED.equals(run.getStatus()) && !WorkflowRunStatus.TIMEOUT.equals(run.getStatus())) {
            throw new BizException("仅失败（failed）或超时（timeout）的运行可续跑（当前：" + run.getStatus()
                    + "；待审批请走审批接口）");
        }
        if (!RequestUser.uid().equals(run.getTriggeredBy())) {
            throw new BizException(403, "仅运行发起人可续跑");
        }
        if (run.getStateSnapshot() == null || run.getStateSnapshot().isBlank()) {
            throw new BizException("该运行没有检查点快照（失败发生在首个节点完成之前），请直接重新运行");
        }
        Map<String, Object> snapshot = JSON.parseObject(run.getStateSnapshot());
        Map<String, Object> outputs = (Map<String, Object>) snapshot.get("outputs");
        if (outputs == null || outputs.isEmpty()) {
            throw new BizException("检查点快照为空（失败发生在首个节点完成之前），请直接重新运行");
        }
        // 执行不可变：续跑沿用 run 锁定的 DSL 快照（不是当前草稿——改画布不影响这次运行的延续语义）
        WorkflowDsl dsl = host.parseDsl(run.getDslSnapshot());
        WorkflowRunCtx ctx = host.newResumeCtx(run);
        host.attachStream(runId, ctx);
        // 快照回填：同时登记进 fullOutputs——本轮再失败时新检查点仍完整
        restoreOutputs(snapshot, ctx, true);
        restoreTraces(run, ctx);
        try {
            host.engine().resolveModels(dsl, ctx);
            Optional<com.alibaba.cloud.ai.graph.OverAllState> result =
                    host.invokeGraph(host.engine().compile(dsl, ctx));
            if (result.isEmpty()) {
                throw new BizException("续跑未返回终态（可能被步数上限截断，workflow.maxSteps=" + ctx.maxSteps + "）");
            }
            run.setStatus(WorkflowRunStatus.SUCCESS);
            run.setOutputs(JSON.toJSONString(host.engine().extractOutputs(dsl, result.get())));
            run.setStateSnapshot(null);
            run.setError(null);
            return host.finish(run, ctx, null);
        } catch (RuntimeException e) {
            return finishResumeFailure(host, run, ctx, e);
        } catch (Exception e) {
            WorkflowSuspendException suspend = host.findSuspend(e);
            if (suspend != null){ return suspendAgain(host, run, ctx, suspend); }
            host.writeCheckpoint(run, ctx);
            return host.finish(run, ctx, messageOf(e));
        }
    }

    private static WorkflowRun finishResumeFailure(Host host, WorkflowRun run, WorkflowRunCtx ctx, RuntimeException e) {
        if (host.isTimeout(e)) {
            run.setStatus(WorkflowRunStatus.TIMEOUT);
            host.writeCheckpoint(run, ctx);
            return host.finish(run, ctx, "续跑超时（" + host.timeoutSecondsOf(e)
                    + " 秒未跑完，workflow.runTimeoutSeconds，0=不限制）");
        }
        WorkflowSuspendException suspend = host.findSuspend(e);
        if (suspend != null){ return suspendAgain(host, run, ctx, suspend); }
        host.writeCheckpoint(run, ctx);
        if (e instanceof BizException biz){ return host.finish(run, ctx, biz.getMessage()); }
        return host.finish(run, ctx, messageOf(e));
    }

    /** 续跑撞上人工审核节点（如审批超时终止后的续跑）：落回 waiting_approval，走正常审批流。 */
    private static WorkflowRun suspendAgain(Host host, WorkflowRun run, WorkflowRunCtx ctx,
                                            WorkflowSuspendException suspend) {
        run.setStatus(WorkflowRunStatus.WAITING_APPROVAL);
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("outputs", ctx.fullOutputs);
        snap.put("pendingNode", suspend.nodeId);
        run.setStateSnapshot(JSON.toJSONString(snap));
        return host.finish(run, ctx, null);
    }

    /** 快照里的节点输出 → resumeOutputs（续跑时同时进 fullOutputs，保证新检查点完整）。 */
    private static void restoreOutputs(Map<String, Object> snapshot, WorkflowRunCtx ctx, boolean alsoFull) {
        Object raw = snapshot.get("outputs");
        if (!(raw instanceof Map<?, ?> outputs)){ return; }
        for (Map.Entry<?, ?> e : outputs.entrySet()) {
            Map<String, Object> nodeOut = new LinkedHashMap<>();
            if (e.getValue() instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> en : m.entrySet()){ nodeOut.put(String.valueOf(en.getKey()), en.getValue()); }
            }
            ctx.resumeOutputs.put(String.valueOf(e.getKey()), nodeOut);
            if (alsoFull){ ctx.fullOutputs.put(String.valueOf(e.getKey()), nodeOut); }
        }
    }

    /** 之前的 trace 原样保留（恢复运行的短路与新增节点续写在后面，时间线连续可回放）。 */
    private static void restoreTraces(WorkflowRun run, WorkflowRunCtx ctx) {
        List<Map<String, Object>> prevTraces = WorkflowDslCodecs.parseTraceList(run.getNodeTraces());
        ctx.traces.addAll(prevTraces);
    }

    private static String messageOf(Exception e) {
        Throwable cause = e.getCause() != null ? e.getCause() : e;
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }

    /** 某次运行的待审批信息（前端审批卡：prompt/超时/挂起时刻）；无则返回 null。 */
    ToolApproval pendingApproval(Host host, String workflowId, String runId) {
        host.getRun(workflowId, runId);
        return host.toolApprovalMapper().selectOne(new LambdaQueryWrapper<ToolApproval>()
                .eq(ToolApproval::getSessionId, runId)
                .eq(ToolApproval::getStatus, "PENDING")
                .last("LIMIT 1"));
    }

}
