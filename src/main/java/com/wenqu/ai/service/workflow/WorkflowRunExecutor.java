package com.wenqu.ai.service.workflow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.Workflow;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.quota.QuotaCounterService;
import lombok.extern.slf4j.Slf4j;

/**
 * 运行执行内核（从 {@link WorkflowService} 抽出）：
 * 建 ctx + run 记录 → 图执行 → 收口；失败不抛（返回 status=failed 的 run，error 带原因）。
 * <p>
 * <b>人工审核挂起</b>：审核节点落 PENDING 审批记录后抛 WorkflowSuspendException，
 * run 落 waiting_approval + 状态快照（已完成节点全量输出），审批接口按快照恢复续跑。
 */
@Slf4j
@Component
final class WorkflowRunExecutor {

    private final WorkflowRunMapper runMapper;
    private final WorkflowEngine engine;
    private final WorkflowGraphRunner graphRunner;
    private final WorkflowRunAssembler assembler;
    private final WorkflowRunSettler settler;
    private final QuotaCounterService quotaCounters;

    WorkflowRunExecutor(WorkflowRunMapper runMapper, WorkflowEngine engine, WorkflowGraphRunner graphRunner,
                        WorkflowRunAssembler assembler, WorkflowRunSettler settler,
                        QuotaCounterService quotaCounters) {
        this.runMapper = runMapper;
        this.engine = engine;
        this.graphRunner = graphRunner;
        this.assembler = assembler;
        this.settler = settler;
        this.quotaCounters = quotaCounters;
    }

    /** 同步执行内核的参数包（wfDepth 为本次运行所处的嵌套层，0=顶层；防环链深随 ctx 贯穿到子智能体节点） */
    record RunCmd(Workflow row, String dslText, String triggerType, String triggeredBy,
                  String apiKeyId, Integer version, String dslSource,
                  Map<String, Object> inputs, Consumer<String> tokenSink,
                  Consumer<List<String>> imageSink, WorkflowService.Principal p, int wfDepth) {
    }

    /**
     * 同步执行内核（调试运行 / API / 智能体 / 定时共用）：建 ctx + run 记录 → 图执行 → 收口。
     * 失败不抛（返回 status=failed 的 run，error 带原因）——调试入口要让用户拿到 trace。
     */
    WorkflowRun execute(RunCmd cmd) {
        Workflow row = cmd.row();
        String dslText = cmd.dslText();
        Map<String, Object> inputs = cmd.inputs();
        WorkflowDsl dsl = assembler.parseDsl(dslText);
        WorkflowRun run = assembler.newRun(new WorkflowRunAssembler.NewRunCmd(
                row, dslText, cmd.triggerType(), cmd.triggeredBy(), cmd.apiKeyId(), cmd.version(),
                cmd.dslSource(), inputs));
        WorkflowRunCtx ctx = assembler.newCtx(new WorkflowRunAssembler.NewCtxCmd(
                run.getId(), cmd.p(), inputs, cmd.tokenSink(), cmd.imageSink(), cmd.wfDepth()));
        if (!quotaCounters.acquireWorkflow(run.getTenantId(), run.getTriggeredBy(), run.getApiKeyId())) {
            throw new BizException(429, "工作流并发运行数已达上限，请稍后再试");
        }
        try {
            runMapper.insert(run);
        } catch (RuntimeException e) {
            quotaCounters.releaseWorkflow(run.getTenantId(), run.getTriggeredBy(), run.getApiKeyId());
            throw e;
        }
        return runGraph(run, ctx, row, dsl);
    }

    /** 异步派发任务启动后的图执行入口（行为同同步路径）。 */
    void runGraphAsync(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl) {
        runGraph(run, ctx, row, dsl);
    }

    /** 图执行内核（同步/异步共用）：入参校验 → 模型预解析（fail-fast）→ 编译 → 执行 → 出参提取 → 收口 */
    private WorkflowRun runGraph(WorkflowRun run, WorkflowRunCtx ctx, Workflow row, WorkflowDsl dsl) {
        try {
            // 工作区归属：工作流挂工作区时，运行期创建的临时会话要带上同一个工作区 ——
            // 这样运行中产生的产物（presentArtifact / deliver_artifact）才会落进工作区
            ctx.workspaceId = row == null ? null : row.getWorkspaceId();
            WorkflowEngine.checkStartInputs(dsl, ctx.inputs);
            engine.resolveModels(dsl, ctx);
            CompiledGraph compiled = engine.compile(dsl, ctx);
            Optional<OverAllState> result = graphRunner.invoke(compiled);
            if (result.isEmpty()) {
                throw new BizException("图执行未返回终态（可能被步数上限截断，workflow.maxSteps=" + ctx.maxSteps + "）");
            }
            Map<String, Object> outputs = engine.extractOutputs(dsl, result.get());
            run.setStatus("success");
            run.setOutputs(JSON.toJSONString(outputs));
            log.info("[WORKFLOW] 运行成功：{}（{}）run={} 耗时 {}ms", row.getName(), row.getId(), run.getId(),
                    System.currentTimeMillis() - ctx.t0);
            return settler.finish(run, ctx, null);
        } catch (WorkflowGraphRunner.RunTimeoutException e) {
            // run 硬超时——落 timeout 终态（error 带原因与调参指引），执行线程已中断回收
            log.warn("[WORKFLOW] 运行超时：{}（{}）run={}：{} 秒", row.getName(), row.getId(), run.getId(), e.seconds);
            run.setStatus("timeout");
            settler.writeCheckpoint(run, ctx);   // 中断前已完成的节点进检查点，支持从失败点续跑
            return settler.finish(run, ctx, "运行超时（" + e.seconds + " 秒未跑完，workflow.runTimeoutSeconds，0=不限制）");
        } catch (BizException e) {
            log.warn("[WORKFLOW] 运行失败：{}（{}）run={}：{}", row.getName(), row.getId(), run.getId(), e.getMessage());
            settler.writeCheckpoint(run, ctx);   // 检查点：已完成的节点输出进快照（空则不写，无检查点可言）
            return settler.finish(run, ctx, e.getMessage());
        } catch (Exception e) {
            WorkflowSuspendException suspend = settler.findSuspend(e);
            if (suspend != null) {
                // 挂起收口：waiting_approval + 状态快照（已完成节点全量输出），等审批接口恢复
                run.setStatus("waiting_approval");
                Map<String, Object> snapshot = new LinkedHashMap<>();
                snapshot.put("outputs", ctx.fullOutputs);
                snapshot.put("pendingNode", suspend.nodeId);
                run.setStateSnapshot(JSON.toJSONString(snapshot));
                log.info("[WORKFLOW] 运行挂起待审核：{}（{}）run={} 节点={} approval={}",
                        row.getName(), row.getId(), run.getId(), suspend.nodeId, suspend.approvalId);
                return settler.finish(run, ctx, null);
            }
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.warn("[WORKFLOW] 运行异常：{}（{}）run={}：{}", row.getName(), row.getId(), run.getId(), cause.toString());
            settler.writeCheckpoint(run, ctx);   // 检查点：同上（引擎层失败重试耗尽后的终态收口）
            String message = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
            return settler.finish(run, ctx, message);
        }
    }
}
