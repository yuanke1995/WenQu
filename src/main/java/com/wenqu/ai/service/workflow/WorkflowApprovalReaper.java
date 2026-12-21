package com.wenqu.ai.service.workflow;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.model.WorkflowRun;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 审批挂起的回收与运行记录的清理（从 {@link WorkflowService} 抽出）。
 *
 * <p>两块都是「后台兜底」，共同点是<b>宁可落终态也不留永久挂起</b>：
 * <ul>
 *   <li><b>审批超时</b>：挂起超过节点 timeoutSeconds 的 run 落 timeout、审批记录落 TIMEOUT。
 *       审核等待是人在回路，没有自动恢复语义——超时即终止，重跑新开一轮；</li>
 *   <li><b>记录丢失</b>：状态还挂着 waiting_approval 但 PENDING 记录不见了（异常态），按记录丢失终止；</li>
 *   <li><b>超期清理</b>：dsl_snapshot/node_traces 是大字段，不清理会随运行次数无限膨胀；
 *       但<b>挂起审批的 run 不删</b>——审批表还引用着它，删了会丢人工裁决现场。</li>
 * </ul>
 */
final class WorkflowApprovalReaper {

    /** 审批超时下限：小于它一律按 30 秒算（节点登记 0/负数时不该立刻回收）。 */
    private static final int MIN_TIMEOUT_SECONDS = 30;
    /** 未登记超时时的默认值（与审批卡的默认提示一致）。 */
    private static final int DEFAULT_TIMEOUT_SECONDS = 120;

    private final WorkflowRunMapper runMapper;
    private final ToolApprovalMapper toolApprovalMapper;

    WorkflowApprovalReaper(WorkflowRunMapper runMapper, ToolApprovalMapper toolApprovalMapper) {
        this.runMapper = runMapper;
        this.toolApprovalMapper = toolApprovalMapper;
    }

    /**
     * 审批超时回收（ScheduleCenter 周期调用）。
     *
     * @return 本轮回收的 run 数
     */
    int reapTimeouts() {
        List<WorkflowRun> waiting = runMapper.selectList(new LambdaQueryWrapper<WorkflowRun>()
                .eq(WorkflowRun::getStatus, "waiting_approval")
                .last("LIMIT 100"));
        int reaped = 0;
        for (WorkflowRun run : waiting) {
            ToolApproval rec = pendingOf(run.getId());
            if (rec == null) {
                terminate(run, "failed", "审批记录丢失，运行终止", LocalDateTime.now());
                reaped++;
                continue;
            }
            int timeoutSeconds = timeoutOf(rec);
            LocalDateTime anchor = rec.getCreatedAt() == null ? LocalDateTime.now() : rec.getCreatedAt();
            if (anchor.plusSeconds(Math.max(MIN_TIMEOUT_SECONDS, timeoutSeconds)).isAfter(LocalDateTime.now())) {
                continue;
            }
            rec.setStatus("TIMEOUT");
            rec.setResolvedAt(LocalDateTime.now());
            toolApprovalMapper.updateById(rec);
            terminate(run, "timeout", "人工审核超时（" + timeoutSeconds + " 秒未处理），运行终止", anchor);
            reaped++;
        }
        return reaped;
    }

    /**
     * 运行记录超期物理清理（按 startedAt 删超期行）。挂起审批的 run 不删。
     */
    int cleanupExpired(int retentionDays) {
        return runMapper.delete(new LambdaQueryWrapper<WorkflowRun>()
                .lt(WorkflowRun::getStartedAt, LocalDateTime.now().minusDays(retentionDays))
                .ne(WorkflowRun::getStatus, "waiting_approval"));
    }

    private ToolApproval pendingOf(String runId) {
        return toolApprovalMapper.selectOne(new LambdaQueryWrapper<ToolApproval>()
                .eq(ToolApproval::getSessionId, runId)
                .eq(ToolApproval::getStatus, "PENDING")
                .last("LIMIT 1"));
    }

    /** 节点登记的 timeoutSeconds（未登记/非法 → 默认值）。 */
    private static int timeoutOf(ToolApproval rec) {
        Map<String, Object> args = WorkflowDslCodecs.parseJsonObject(rec.getRequestArgs());
        Object ts = args.get("timeoutSeconds");
        return ts instanceof Number num ? num.intValue() : DEFAULT_TIMEOUT_SECONDS;
    }

    /** 落终态：状态 + 原因 + 结束时刻 + 耗时（起点缺失时用 anchor 兜底，不留 null 耗时）。 */
    private void terminate(WorkflowRun run, String status, String error, LocalDateTime anchor) {
        run.setStatus(status);
        run.setError(error);
        LocalDateTime end = LocalDateTime.now();
        run.setFinishedAt(end);
        run.setDurationMs(Duration.between(run.getStartedAt() == null ? anchor : run.getStartedAt(), end).toMillis());
        runMapper.updateById(run);
    }
}
