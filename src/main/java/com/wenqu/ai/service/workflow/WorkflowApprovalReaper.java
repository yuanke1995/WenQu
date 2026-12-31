package com.wenqu.ai.service.workflow;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.mapper.WorkflowRunMapper;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.quota.QuotaCounterService;

/**
 * 审批挂起的状态兜底与运行记录的清理（从 {@link WorkflowService} 抽出）。
 *
 * <p>人工审核等待不设时限，挂起的 run 保持 {@code waiting_approval} 直到人工裁决或取消；
 * 这里只处理异常态与历史膨胀：
 * <ul>
 *   <li><b>记录丢失</b>：状态还挂着 waiting_approval 但 PENDING 记录不见了（异常态），按记录丢失终止；</li>
 *   <li><b>超期清理</b>：dsl_snapshot/node_traces 是大字段，不清理会随运行次数无限膨胀；
 *       但<b>挂起审批的 run 不删</b>——审批表还引用着它，删了会丢人工裁决现场。</li>
 * </ul>
 */
final class WorkflowApprovalReaper {

    private final WorkflowRunMapper runMapper;
    private final ToolApprovalMapper toolApprovalMapper;
    private final QuotaCounterService quotaCounters;

    WorkflowApprovalReaper(WorkflowRunMapper runMapper, ToolApprovalMapper toolApprovalMapper,
                           QuotaCounterService quotaCounters) {
        this.runMapper = runMapper;
        this.toolApprovalMapper = toolApprovalMapper;
        this.quotaCounters = quotaCounters;
    }

    /**
     * 挂起审批的孤儿记录回收（ScheduleCenter 周期调用）：只收口 PENDING 记录已丢失的 run，不按时间判死。
     *
     * @return 本轮回收的 run 数
     */
    int reapOrphans() {
        List<WorkflowRun> waiting = runMapper.selectList(new LambdaQueryWrapper<WorkflowRun>()
                .eq(WorkflowRun::getStatus, "waiting_approval")
                .last("LIMIT 100"));
        int reaped = 0;
        for (WorkflowRun run : waiting) {
            ToolApproval rec = pendingOf(run.getId());
            if (rec == null) {
                terminate(run, "failed", "审批记录丢失，运行终止", LocalDateTime.now());
                reaped++;
            }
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
                .eq(ToolApproval::getOwnerType, WorkflowApprovalAdapter.OWNER_TYPE)
                .eq(ToolApproval::getOwnerId, runId)
                .eq(ToolApproval::getStatus, "PENDING")
                .last("LIMIT 1"));
    }

    /** 落终态：状态 + 原因 + 结束时刻 + 耗时（起点缺失时用 anchor 兜底，不留 null 耗时）。 */
    private void terminate(WorkflowRun run, String status, String error, LocalDateTime anchor) {
        run.setStatus(status);
        run.setError(error);
        LocalDateTime end = LocalDateTime.now();
        run.setFinishedAt(end);
        run.setDurationMs(Duration.between(run.getStartedAt() == null ? anchor : run.getStartedAt(), end).toMillis());
        runMapper.updateById(run);
        quotaCounters.releaseWorkflow(run.getTenantId(), run.getTriggeredBy(), run.getApiKeyId());
    }
}
