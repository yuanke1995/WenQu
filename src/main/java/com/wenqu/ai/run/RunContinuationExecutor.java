package com.wenqu.ai.run;

import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.agentx.AgentxFollowService;
import com.wenqu.ai.agentx.FrameworkSessions;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.mapper.ToolApprovalMapper;
import com.wenqu.ai.model.RunCommand;
import com.wenqu.ai.service.chat.ChatIdentityLoader;
import com.wenqu.ai.service.session.SessionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 续跑执行器：消费 answer/stop 命令，从 stateStore 重建会话并同步跟随到下一次挂起/收尾。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunContinuationExecutor {

    private static final String OWNER_RUN = "run";

    private final RunStateService states;
    private final RunInteractionService interactions;
    private final RunEventStore eventStore;
    private final RunTokenStore tokenStore;
    private final RunMapper runMapper;
    private final ToolApprovalMapper approvals;
    private final AgentxFollowService followService;
    private final FrameworkSessions frameworkSessions;
    private final ChatIdentityLoader identityLoader;
    private final SessionService sessionService;

    public void run(String runId, RunLease lease, RunCommand command) {
        var run = runMapper.findByRunId(runId);
        if (run == null) {
            return;
        }
        String sessionId = run.getSessionId();
        String userId = run.getUserId();
        RunEventChannel channel = new RunEventChannel(runId, sessionId, eventStore, tokenStore);
        RunExecutionRegistry.ActiveRun active = RunExecutionRegistry.register(sessionId, userId, runId, channel);
        identityLoader.resetThreadState();
        identityLoader.bindTurn(userId, run.getAgentId(), null);
        boolean suspended = false;
        try {
            boolean childResume = RunChildWakeService.KIND_CHILD_RESUME.equals(command.getKind());
            var result = childResume
                    ? followService.followSync(sessionId, userId, runId, run.getAgentId(),
                            childReport(command))
                    : "answer".equals(command.getKind())
                    ? followService.resumeSync(answerReq(command, sessionId, userId, runId, run.getAgentId())) : null;
            if (result == null && !"answer".equals(command.getKind())
                    && !RunChildWakeService.KIND_CHILD_RESUME.equals(command.getKind())) {
                interactions.markStoppedRunning(runId, lease.fencingToken(), "{}");
                return;
            }
            if (result == null) {
                states.markFailed(new RunFailureSpec(runId, lease.fencingToken(), "resume_failed",
                        "待办续跑失败（会话状态无法重建或投递失败）", "run.error",
                        RunEventStore.kv("message", "待办续跑失败，请重新发起")));
                return;
            }
            if ("SUSPENDED".equals(result.outcome().name())) {
                suspended = true;
                channel.saveSnapshot();
                if (!markWaiting(runId, lease, sessionId, userId)) {
                    frameworkSessions.evictSession(userId, sessionId);
                }
                return;
            }
            settleFinished(runId, lease, active, channel, sessionId);
        } catch (Exception e) {
            log.error("[RUN] 续跑异常 run={} session={}: {}", runId, sessionId, e.toString(), e);
            states.markFailed(new RunFailureSpec(runId, lease.fencingToken(), "engine_error",
                    e.getMessage() == null ? "续跑异常" : e.getMessage(), "run.error",
                    RunEventStore.kv("message", "续跑异常，请重试")));
        } finally {
            if (!suspended) {
                identityLoader.clearTurnState();
            }
            RunExecutionRegistry.unregister(sessionId, active);
        }
    }

    private static FrameworkSessions.ResumeReq answerReq(RunCommand command, String sessionId,
                                                         String userId, String runId, String agentOverride) {
        JSONObject payload = parsePayload(command.getPayloadJson());
        return new FrameworkSessions.ResumeReq(
                sessionId, userId, runId, payload.getString("cardId"),
                payload.getString("kind") == null ? "approval" : payload.getString("kind"),
                payload.getBooleanValue("approved"), payload.getString("reason"),
                payload.getString("answer"), agentOverride);
    }

    /** 子 Run 终态时的最终回报（done 事件 finalContent；无则 error/空串），供父轮冷恢复续跑注入上下文。 */
    private String childReport(RunCommand command) {
        JSONObject payload = parsePayload(command.getPayloadJson());
        String childRunId = payload.getString("childRunId");
        if (childRunId == null || childRunId.isBlank()) {
            return "";
        }
        String report = "";
        for (var ev : eventStore.eventsAfter(childRunId, 0L)) {
            if (!"done".equals(ev.getEventType())) {
                continue;
            }
            JSONObject done = parsePayload(ev.getPayloadJson());
            Object content = done.get("finalContent");
            if (content != null) {
                report = String.valueOf(content);
            }
        }
        return report;
    }

    private static JSONObject parsePayload(String raw) {
        try {
            JSONObject o = raw == null ? null : JSON.parseObject(raw);
            return o == null ? new JSONObject() : o;
        } catch (Exception e) {
            return new JSONObject();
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
        var row = runMapper.findByRunId(runId);
        boolean stopped = active.stopRequested() || (row != null && row.getStopRequestedAt() != null);
        if (stopped) {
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
}
