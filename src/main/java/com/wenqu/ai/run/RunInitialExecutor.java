package com.wenqu.ai.run;

import org.springframework.stereotype.Service;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.subagent.SubAgentBranchRuntime;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.engine.ChatEngineFactory;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.service.chat.ChatIdentityLoader;
import com.wenqu.ai.service.chat.ChatTurnModeGate;
import com.wenqu.ai.service.session.SessionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 首轮 Run 执行器：在 lease 保护下调用框架引擎，并按结局推进 Run 状态（不持有流连接）。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunInitialExecutor {

    private static final String OWNER_RUN = "run";

    private final RunStateService states;
    private final RunInteractionService interactions;
    private final RunEventStore eventStore;
    private final RunTokenStore tokenStore;
    private final RunMapper runMapper;
    private final ToolApprovalMapper approvals;
    private final ChatEngineFactory engines;
    private final ChatIdentityLoader identityLoader;
    private final ChatTurnModeGate modeGate;
    private final SessionService sessionService;
    private final FrameworkSessions frameworkSessions;
    private final SubAgentBranchRuntime branchRuntime;

    public void run(String runId, RunLease lease, ChatCommand input) {
        String sessionId = input.getSessionId();
        String userId = input.getUserId();
        RunEventChannel channel = new RunEventChannel(runId, sessionId, eventStore, tokenStore);
        RunExecutionRegistry.ActiveRun active = RunExecutionRegistry.register(sessionId, userId, runId, channel);
        identityLoader.resetThreadState();
        identityLoader.bindTurn(userId, input.getAgentId(), input.getAgentConfigOverride());
        boolean suspended = false;
        try {
            ChatCommand effective = modeGate.apply(input, channel.emitter(), sessionId);
            effective = effective.toBuilder().turnId(runId).build();
            var outcome = engines.select(effective).chat(effective, channel);
            if ("SUSPENDED".equals(outcome.name())) {
                suspended = true;
                channel.saveSnapshot();
                if (!markWaiting(runId, lease, sessionId, userId)) {
                    frameworkSessions.evictSession(userId, sessionId);
                }
                return;
            }
            settleFinished(runId, lease, active, channel, sessionId);
            cleanupBranches(input, sessionId);
        } catch (Exception e) {
            log.error("[RUN] 首轮执行异常 run={} session={}: {}", runId, sessionId, e.toString(), e);
            states.markFailed(new RunFailureSpec(runId, lease.fencingToken(), "engine_error",
                    e.getMessage() == null ? "执行异常" : e.getMessage(), "error",
                    RunEventStore.kv("message", "执行异常，请重试")));
        } finally {
            if (!suspended) {
                identityLoader.clearTurnState();
            }
            RunExecutionRegistry.unregister(sessionId, active);
        }
    }

    /** 标记挂起；返回 true=等待子 Run（保留父会话实例，子轮收尾后由命令唤醒续跑）。 */
    private boolean markWaiting(String runId, RunLease lease, String sessionId, String userId) {
        var pending = approvals.firstPendingByOwner(OWNER_RUN, runId);
        if (pending != null) {
            states.markWaitingHuman(runId, lease.fencingToken(),
                    new RunPendingSpec("interaction", pending.getId(), "run.waiting", "{}"));
            return false;
        }
        states.markWaitingHuman(runId, lease.fencingToken(),
                new RunPendingSpec("child", sessionId, "run.waiting", "{}"));
        return true;
    }

    private void settleFinished(String runId, RunLease lease, RunExecutionRegistry.ActiveRun active,
                                RunEventChannel channel, String sessionId) {
        boolean stopRequested = active.stopRequested();
        var row = runMapper.findByRunId(runId);
        if (row != null && row.getStopRequestedAt() != null) {
            stopRequested = true;
        }
        if (stopRequested) {
            interactions.markStoppedRunning(runId, lease.fencingToken(), "{}");
            sessionService.markTurnStopped(sessionId, "stopped");
            return;
        }
        if (channel.lastError() != null) {
            states.markFailed(new RunFailureSpec(runId, lease.fencingToken(), "run_failed",
                    channel.lastError(), "run.error", RunEventStore.kv("message", channel.lastError())));
            return;
        }
        states.markSucceeded(runId, lease.fencingToken(), "run.done", "{}");
    }

    private void cleanupBranches(ChatCommand cmd, String sessionId) {
        if (cmd.getParentSessionId() == null || cmd.getParentSessionId().isBlank()) {
            try {
                branchRuntime.cancelAll(sessionId);
            } catch (Exception e) {
                log.warn("[RUN] 收分支失败 session={}: {}", sessionId, e.toString());
            }
        }
        try {
            branchRuntime.cleanupChildSessions(sessionId);
        } catch (Exception e) {
            log.warn("[RUN] 回收临时子会话失败 session={}: {}", sessionId, e.toString());
        }
    }
}
