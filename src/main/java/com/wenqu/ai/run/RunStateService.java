package com.wenqu.ai.run;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.service.webhook.AgentWebhookService;
import lombok.extern.slf4j.Slf4j;
import lombok.RequiredArgsConstructor;

/**
 * Run 持久状态机的执行侧写口：创建、lease 抢占/续期、挂起、完成/失败/停止收口。
 * <p>答复/停止/过期收敛在 {@link RunInteractionService}。硬不变量见架构方案第 3 节。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunStateService {

    public static final String OWNER_RUN = "run";
    public static final String OWNER_WORKFLOW_RUN = "workflow_run";
    public static final String ERROR_INTERRUPTED = "run_interrupted";

    private final RunMapper runMapper;
    private final RunEventStore eventStore;
    private final ToolApprovalMapper approvalMapper;
    private final QuotaCounterService quotaCounters;
    private final AgentWebhookService webhooks;

    @Transactional
    public Run create(Run run, String eventType, String payloadJson) {
        LocalDateTime now = LocalDateTime.now();
        normalizeDraft(run, now);
        try {
            runMapper.insert(run);
        } catch (DuplicateKeyException e) {
            throw new BizException(409, "该会话已有进行中的运行，或幂等键冲突");
        }
        eventStore.appendLocked(run, eventType == null ? "run.created" : eventType, payloadJson, now);
        return run;
    }

    private static void normalizeDraft(Run run, LocalDateTime now) {
        if (run.getTenantId() == null || run.getTenantId().isBlank()) {
            run.setTenantId("default");
        }
        if (run.getPrincipalType() == null || run.getPrincipalType().isBlank()) {
            run.setPrincipalType("user");
        }
        if (run.getPrincipalId() == null) {
            run.setPrincipalId(run.getUserId() == null ? "" : run.getUserId());
        }
        if (run.getSource() == null || run.getSource().isBlank()) {
            run.setSource("chat");
        }
        run.setStatus(RunStatus.QUEUED.name());
        run.setFencingToken(0L);
        run.setNextSeq(0L);
        run.setCreateTime(now);
        run.setUpdateTime(now);
    }

    /** 抢占 QUEUED Run 的 lease；抢不到返回 null。 */
    @Transactional
    public RunLease claim(String runId, String owner, Duration ttl) {
        Run run = runMapper.lockByRunId(runId);
        if (run == null || !RunStatus.QUEUED.name().equals(run.getStatus())
                || run.getStopRequestedAt() != null) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        long oldToken = run.getFencingToken() == null ? 0L : run.getFencingToken();
        long newToken = oldToken + 1L;
        LocalDateTime until = now.plus(ttl);
        RunMapper.ClaimSpec spec = new RunMapper.ClaimSpec(runId, owner, until, now, oldToken, newToken);
        if (runMapper.claim(spec) == 0) {
            return null;
        }
        run.setStatus(RunStatus.RUNNING.name());
        run.setFencingToken(newToken);
        eventStore.appendLocked(run, "run.started", null, now);
        return new RunLease(runId, owner, newToken, until);
    }

    /** 排队中被拒绝（流水线繁忙等）：不进入 RUNNING，直接 FAILED 并写错误事件。 */
    @Transactional
    public boolean failQueued(String runId, String errorCode, String errorMessage) {
        Run run = runMapper.lockByRunId(runId);
        if (run == null || !RunStatus.QUEUED.name().equals(run.getStatus())) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        if (runMapper.markQueuedFailed(runId, now, errorCode, errorMessage) == 0) {
            return false;
        }
        run.setStatus(RunStatus.FAILED.name());
        quotaCounters.releaseRun(run.getTenantId(), principalOf(run), run.getParentRunId());
        eventStore.appendLocked(run, "error", errorMessage, now);
        eventStore.appendLocked(run, "run.error",
                RunEventStore.kv("code", errorCode, "message", errorMessage), now);
        return true;
    }

    /** 心跳续期 lease；失败意味着已被抢占/已停止，worker 应停止后续写。 */
    @Transactional
    public boolean renew(RunLease lease, Duration ttl) {
        LocalDateTime now = LocalDateTime.now();
        return runMapper.renewLease(lease.runId(), lease.owner(), lease.fencingToken(),
                now.plus(ttl), now) > 0;
    }

    /** RUNNING → WAITING_HUMAN：先校验待办卡仍 PENDING，再清 lease 并写事件。 */
    @Transactional
    public boolean markWaitingHuman(String runId, long token, RunPendingSpec spec) {
        Run run = runMapper.lockByRunId(runId);
        if (!ownsRunning(run, token) || run.getStopRequestedAt() != null) {
            return false;
        }
        if ("interaction".equals(spec.waitingKind()) && spec.waitingRef() != null
                && !"PENDING".equals(approvalMapper.findStatusById(spec.waitingRef()))) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        RunPrincipal principal = principalOf(run);
        if (!quotaCounters.acquireSuspended(run.getTenantId(), principal)) {
            // 挂起配额已满：fail-closed，本轮直接失败收口（不挂死，也不占并发）
            if (runMapper.markFailed(runId, token, "suspended_limit", "挂起配额已满，请先处理已有挂起卡片", now) == 0) {
                return false;
            }
            run.setStatus(RunStatus.FAILED.name());
            eventStore.appendLocked(run, "error", "挂起配额已满，请先处理已有挂起卡片", now);
            eventStore.appendLocked(run, "run.error",
                    RunEventStore.kv("code", "suspended_limit", "message", "挂起配额已满"), now);
            quotaCounters.releaseRun(run.getTenantId(), principal, run.getParentRunId());
            return false;
        }
        if (runMapper.markWaitingHuman(runId, token, spec.waitingKind(), spec.waitingRef(), now) == 0) {
            quotaCounters.releaseSuspended(run.getTenantId(), principal);
            return false;
        }
        // 等待人工不计入并发：释放并发占位，改占挂起配额
        quotaCounters.releaseRun(run.getTenantId(), principal, run.getParentRunId());
        run.setStatus(RunStatus.WAITING_HUMAN.name());
        run.setWaitingKind(spec.waitingKind());
        run.setWaitingRef(spec.waitingRef());
        eventStore.appendLocked(run, spec.eventType(), spec.payloadJson(), now);
        return true;
    }

    /** WAITING_HUMAN → QUEUED（答复落卡与命令后触发冷恢复）。 */
    @Transactional
    public boolean requeueWaitingHuman(String runId, String eventType, String payloadJson) {
        Run run = runMapper.lockByRunId(runId);
        if (run == null || !RunStatus.WAITING_HUMAN.name().equals(run.getStatus())) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        if (runMapper.requeueWaitingHuman(runId, now) == 0) {
            return false;
        }
        RunPrincipal principal = principalOf(run);
        quotaCounters.releaseSuspended(run.getTenantId(), principal);
        // 复活不再过并发闸，但补记并发占位（与终态释放口径一致；最坏并发由挂起上限封顶）
        quotaCounters.reacquireRun(run.getTenantId(), principal, run.getParentRunId());
        run.setStatus(RunStatus.QUEUED.name());
        run.setWaitingKind(null);
        run.setWaitingRef(null);
        eventStore.appendLocked(run, eventType, payloadJson, now);
        return true;
    }

    @Transactional
    public boolean markSucceeded(String runId, long token, String eventType, String payloadJson) {
        Run run = runMapper.lockByRunId(runId);
        if (!ownsRunning(run, token)) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        if (runMapper.markSucceeded(runId, token, now) == 0) {
            return false;
        }
        run.setStatus(RunStatus.SUCCEEDED.name());
        quotaCounters.releaseRun(run.getTenantId(), principalOf(run), run.getParentRunId());
        eventStore.appendLocked(run, eventType == null ? "run.done" : eventType, payloadJson, now);
        publishRunFinished(run, "succeeded", null, null, payloadJson);
        return true;
    }

    @Transactional
    public boolean markFailed(RunFailureSpec spec) {
        Run run = runMapper.lockByRunId(spec.runId());
        if (!ownsRunning(run, spec.fencingToken())) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        if (runMapper.markFailed(spec.runId(), spec.fencingToken(), spec.errorCode(),
                spec.errorMessage(), now) == 0) {
            return false;
        }
        run.setStatus(RunStatus.FAILED.name());
        quotaCounters.releaseRun(run.getTenantId(), principalOf(run), run.getParentRunId());
        eventStore.appendLocked(run, spec.eventType() == null ? "run.error" : spec.eventType(),
                spec.payloadJson(), now);
        publishRunFinished(run, "failed", spec.errorCode(), spec.errorMessage(), spec.payloadJson());
        return true;
    }

    /** 同事务写 run.finished outbox；投递本身由扫描 worker 异步执行 */
    private void publishRunFinished(Run run, String status, String errorCode, String errorMessage,
                                    String payloadJson) {
        String content = "";
        try {
            if (payloadJson != null && !payloadJson.isBlank()) {
                var parsed = com.alibaba.fastjson2.JSON.parseObject(payloadJson);
                if (parsed != null && parsed.containsKey("finalContent")){
                    content = String.valueOf(parsed.get("finalContent"));
                }
            }
        } catch (Exception ignored) {
            // 非 JSON 载荷（错误文本）直接作为正文
            content = payloadJson == null ? "" : payloadJson;
        }
        try {
            webhooks.onRunFinished(new AgentWebhookService.RunEvent(run.getRunId(), run.getUserId(),
                    run.getAgentId(), run.getApiKeyId(), run.getSessionId(), status,
                    errorCode, errorMessage, content, 0L));
        } catch (Exception e) {
            log.warn("[WEBHOOK] run.finished outbox 写入异常（旁路）: run={} : {}", run.getRunId(), e.getMessage());
        }
    }

    private static RunPrincipal principalOf(Run run) {
        return new RunPrincipal(run.getPrincipalType(), run.getPrincipalId());
    }

    private static boolean ownsRunning(Run run, long token) {
        return run != null && RunStatus.RUNNING.name().equals(run.getStatus())
                && run.getFencingToken() != null && run.getFencingToken() == token;
    }

    public List<String> findQueued(int limit) {
        return runMapper.findQueued(limit);
    }

    public List<String> findExpiredRunning(LocalDateTime now, int limit) {
        return runMapper.findExpiredRunning(now, limit);
    }

    public long countActiveByPrincipal(String tenantId, String principalType, String principalId) {
        return runMapper.countActiveByPrincipal(tenantId, principalType, principalId);
    }

    public long countActiveByTenant(String tenantId) {
        return runMapper.countActiveByTenant(tenantId);
    }
}
