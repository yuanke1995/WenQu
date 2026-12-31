package com.wenqu.ai.run;

import java.time.LocalDateTime;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.model.RunCommand;
import com.wenqu.ai.model.ToolApproval;
import com.wenqu.ai.quota.QuotaCounterService;
import lombok.RequiredArgsConstructor;

/** 人与运行交互的动作口：答复、停止与 lease 过期收敛（卡片 CAS + 命令 + Run 状态同事务）。 */
@Service
@RequiredArgsConstructor
public class RunInteractionService {

    private final RunMapper runMapper;
    private final RunEventStore eventStore;
    private final RunCommandStore commandStore;
    private final ToolApprovalMapper approvalMapper;
    private final QuotaCounterService quotaCounters;

    /** 答复：CAS 卡片终态 + 写 answer 命令 + Run 回 QUEUED（同事务）。 */
    @Transactional
    public AnswerOutcome answer(RunAnswerSpec spec) {
        if (spec.idempotencyKey() != null
                && commandStore.findByIdempotency(RunStateService.OWNER_RUN, spec.runId(), "answer",
                        spec.idempotencyKey()) != null) {
            return AnswerOutcome.IDEMPOTENT;
        }
        Run run = runMapper.lockByRunId(spec.runId());
        if (run == null) {
            return AnswerOutcome.NOT_FOUND;
        }
        if (RunStatus.isTerminal(run.getStatus())) {
            return AnswerOutcome.TERMINAL;
        }
        LocalDateTime now = LocalDateTime.now();
        if (approvalMapper.answerPending(cardForAnswer(spec), now) == 0) {
            return AnswerOutcome.CONFLICT;
        }
        RunCommand command = new RunCommand();
        command.setId(spec.commandId() == null || spec.commandId().isBlank()
                ? UUID.randomUUID().toString().replace("-", "") : spec.commandId());
        command.setOwnerType(RunStateService.OWNER_RUN);
        command.setOwnerId(spec.runId());
        command.setKind("answer");
        command.setPayloadJson(spec.payloadJson());
        command.setIdempotencyKey(spec.idempotencyKey());
        command.setStatus("PENDING");
        command.setCreatedBy(spec.createdBy());
        command.setCreatedAt(now);
        commandStore.insert(command);
        boolean requeued = false;
        if (RunStatus.WAITING_HUMAN.name().equals(run.getStatus())
                && runMapper.requeueWaitingHuman(spec.runId(), now) > 0) {
            RunPrincipal principal = principalOf(run);
            quotaCounters.releaseSuspended(run.getTenantId(), principal);
            quotaCounters.reacquireRun(run.getTenantId(), principal, run.getParentRunId());
            run.setStatus(RunStatus.QUEUED.name());
            run.setWaitingKind(null);
            run.setWaitingRef(null);
            requeued = true;
        }
        eventStore.appendLocked(run, "interaction.resolved",
                RunEventStore.kv("cardId", String.valueOf(spec.cardId()),
                        "status", String.valueOf(spec.cardStatus()), "requeued", String.valueOf(requeued)), now);
        return AnswerOutcome.ACCEPTED;
    }

    private static ToolApproval cardForAnswer(RunAnswerSpec spec) {
        ToolApproval card = new ToolApproval();
        card.setId(spec.cardId());
        card.setOwnerType(RunStateService.OWNER_RUN);
        card.setOwnerId(spec.runId());
        card.setStatus(spec.cardStatus());
        card.setAnswer(spec.answer());
        return card;
    }

    /** 停止：QUEUED/WAITING_HUMAN 立即 STOPPED；RUNNING 写 stop 请求由 worker 收口。 */
    @Transactional
    public StopOutcome stop(RunStopSpec spec) {
        Run run = runMapper.lockByRunId(spec.runId());
        if (run == null) {
            return StopOutcome.NOT_FOUND;
        }
        if (RunStatus.isTerminal(run.getStatus())) {
            return StopOutcome.TERMINAL;
        }
        LocalDateTime now = LocalDateTime.now();
        runMapper.requestStop(spec.runId(), now);
        if (RunStatus.RUNNING.name().equals(run.getStatus())) {
            run.setStopRequestedAt(now);
            eventStore.appendLocked(run, spec.eventType() == null ? "run.stop_requested" : spec.eventType(),
                    spec.payloadJson(), now);
            return StopOutcome.REQUESTED;
        }
        if (runMapper.markStoppedInactive(spec.runId(), now) == 0) {
            return StopOutcome.TERMINAL;
        }
        approvalMapper.markPendingByOwner(RunStateService.OWNER_RUN, spec.runId(), "STOPPED", now);
        commandStore.cancelPending(RunStateService.OWNER_RUN, spec.runId());
        releaseForInactiveStop(run);
        run.setStatus(RunStatus.STOPPED.name());
        eventStore.appendLocked(run, "run.stopped", spec.payloadJson(), now);
        return StopOutcome.STOPPED;
    }

    /** worker 收口 RUNNING 的停止请求（有 fencing token）。 */
    @Transactional
    public boolean markStoppedRunning(String runId, long token, String payloadJson) {
        Run run = runMapper.lockByRunId(runId);
        if (run == null || !RunStatus.RUNNING.name().equals(run.getStatus())
                || run.getFencingToken() == null || run.getFencingToken() != token) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        if (runMapper.markStoppedRunning(runId, token, now) == 0) {
            return false;
        }
        approvalMapper.markPendingByOwner(RunStateService.OWNER_RUN, runId, "STOPPED", now);
        commandStore.cancelPending(RunStateService.OWNER_RUN, runId);
        run.setStatus(RunStatus.STOPPED.name());
        quotaCounters.releaseRun(run.getTenantId(), principalOf(run), run.getParentRunId());
        eventStore.appendLocked(run, "run.stopped", payloadJson, now);
        return true;
    }

    /**
     * 调度器收敛 lease 过期：有 stop 请求落 STOPPED，否则落 INTERRUPTED（不自动重投）。
     *
     * @return true=确实收敛了一次
     */
    @Transactional
    public boolean interruptExpired(String runId) {
        Run run = runMapper.lockByRunId(runId);
        LocalDateTime now = LocalDateTime.now();
        if (run == null || !RunStatus.RUNNING.name().equals(run.getStatus())
                || run.getLeaseUntil() == null || !run.getLeaseUntil().isBefore(now)) {
            return false;
        }
        return convergeExpired(run, now);
    }

    private static RunPrincipal principalOf(Run run) {
        return new RunPrincipal(run.getPrincipalType(), run.getPrincipalId());
    }

    /** 停止 QUEUED/WAITING_HUMAN：按停前状态释放对应计数（挂起释放 suspended，排队释放 concurrency）。 */
    private void releaseForInactiveStop(Run run) {
        RunPrincipal principal = principalOf(run);
        if (RunStatus.WAITING_HUMAN.name().equals(run.getStatus())) {
            quotaCounters.releaseSuspended(run.getTenantId(), principal);
        } else {
            quotaCounters.releaseRun(run.getTenantId(), principal, run.getParentRunId());
        }
    }

    private boolean convergeExpired(Run run, LocalDateTime now) {
        String runId = run.getRunId();
        if (run.getStopRequestedAt() != null) {
            if (runMapper.markStoppedRequested(runId, now) == 0) {
                return false;
            }
            approvalMapper.markPendingByOwner(RunStateService.OWNER_RUN, runId, "STOPPED", now);
            commandStore.cancelPending(RunStateService.OWNER_RUN, runId);
            run.setStatus(RunStatus.STOPPED.name());
            quotaCounters.releaseRun(run.getTenantId(), principalOf(run), run.getParentRunId());
            eventStore.appendLocked(run, "run.stopped", null, now);
            return true;
        }
        if (runMapper.markInterruptedExpired(runId, now, RunStateService.ERROR_INTERRUPTED,
                "运行已中断（worker 失联或进程退出），请重新发起") == 0) {
            return false;
        }
        approvalMapper.markPendingByOwner(RunStateService.OWNER_RUN, runId, "INTERRUPTED", now);
        commandStore.cancelPending(RunStateService.OWNER_RUN, runId);
        run.setStatus(RunStatus.INTERRUPTED.name());
        quotaCounters.releaseRun(run.getTenantId(), principalOf(run), run.getParentRunId());
        eventStore.appendLocked(run, "run.error", RunEventStore.kv(
                "code", RunStateService.ERROR_INTERRUPTED, "status", RunStatus.INTERRUPTED.name()), now);
        return true;
    }
}
