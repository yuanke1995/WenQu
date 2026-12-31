package com.wenqu.ai.run;

import java.time.ZoneId;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.chat.ChatRunStatusVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** Run 门面：创建/接流/停止/状态探测；执行与流订阅分别委托 RunWorker / RunStreamService。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunChatService {

    private final RunStateService states;
    private final RunInteractionService interactions;
    private final RunQuotaService quota;
    private final RunMapper runMapper;
    private final RunWorker worker;
    private final RunStreamService stream;
    private final RunScheduler scheduler;
    private final RunSessionGate sessionGate;

    /** 新建一轮问答：落 Run 后挂首条只读流（供站内 SSE）。 */
    public void start(ChatCommand cmd, SseEmitter emitter) {
        String runId = startRun(cmd, null);
        stream.attachNew(runId, cmd.getSessionId(), emitter);
    }

    /** 创建 Run 并提交 worker（不带客户端流；OpenRun/后台入口用）。返回 runId。 */
    public String startRun(ChatCommand cmd, String idempotencyKey) {
        String sessionId = cmd.getSessionId();
        String userId = cmd.getUserId();
        String tenantId = TenantContext.current();
        if (tenantId == null || tenantId.isBlank()) {
            tenantId = "default";
        }
        if (sessionGate.isHeld(sessionId)) {
            throw new BizException(409, "这个会话上一轮还在回答中，等回答结束或先停止本轮");
        }
        RunPrincipal principal = principalOf(cmd);
        if (!quota.allow(tenantId, principal)) {
            throw new BizException(429, "当前并发运行数已达上限，请稍后再试");
        }
        String runId = UUID.randomUUID().toString().replace("-", "");
        ChatCommand effective = cmd.toBuilder().turnId(runId).build();
        Run run = new Run();
        run.setTenantId(tenantId);
        run.setRunId(runId);
        run.setPrincipalType(principal.type());
        run.setPrincipalId(principal.id());
        run.setUserId(userId);
        run.setApiKeyId(cmd.getApiKeyId());
        run.setSessionId(sessionId);
        run.setAgentId(cmd.getAgentId());
        run.setSource(cmd.getSource() == null || cmd.getSource().isBlank() ? "chat" : cmd.getSource());
        if (cmd.getParentSessionId() != null && !cmd.getParentSessionId().isBlank()
                && cmd.getParentTurnId() != null && !cmd.getParentTurnId().isBlank()) {
            run.setParentRunId(cmd.getParentTurnId());
        }
        run.setIdempotencyKey(idempotencyKey);
        states.create(run, "run.created", "{}");
        if (!worker.submitInitial(runId, effective)) {
            states.failQueued(runId, "pipeline_busy",
                    "系统繁忙（当前排队 0 个请求），请稍后重试");
        }
        return runId;
    }

    private static RunPrincipal principalOf(ChatCommand cmd) {
        if (cmd.isApiKey() && cmd.getApiKeyId() != null && !cmd.getApiKeyId().isBlank()) {
            return RunPrincipal.apiKey(cmd.getApiKeyId());
        }
        String uid = cmd.getUserId();
        if (uid == null || uid.isBlank()) {
            return RunPrincipal.system("system");
        }
        return RunPrincipal.user(uid);
    }

    /** 停止该会话当前活跃（或最近一轮）Run；仅本人可停。 */
    public boolean stop(String sessionId, String userId) {
        Run run = runMapper.findActiveBySession(sessionId);
        if (run == null) {
            return false;
        }
        if (userId == null || !userId.equals(run.getUserId())) {
            return false;
        }
        StopOutcome outcome = interactions.stop(new RunStopSpec(run.getRunId(), null, "{}"));
        if (outcome == StopOutcome.STOPPED) {
            return true;
        }
        if (outcome == StopOutcome.REQUESTED) {
            RunExecutionRegistry.requestStop(sessionId);
            scheduler.wake(run.getRunId());
            return true;
        }
        return false;
    }

    /** 探测该会话是否有本人仍在跑（含等待人工）的 Run。 */
    public ChatRunStatusVo runStatus(String sessionId, String userId) {
        Run run = runMapper.findActiveBySession(sessionId);
        if (run == null || (userId != null && run.getUserId() != null && !userId.equals(run.getUserId()))) {
            return new ChatRunStatusVo(false, null, null, null, null);
        }
        Long beganAt = run.getCreateTime() == null ? null
                : run.getCreateTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        return new ChatRunStatusVo(true, run.getRunId(), beganAt, null, null);
    }

    /** 断线接流：挂到该会话活跃 Run 的只读订阅；没有则回 running:false 并关流。 */
    public void resume(String sessionId, String userId, SseEmitter emitter) {
        Run run = runMapper.findActiveBySession(sessionId);
        if (run == null || (userId != null && run.getUserId() != null && !userId.equals(run.getUserId()))) {
            stream.attachEmpty(sessionId, emitter);
            return;
        }
        stream.attachResume(run.getRunId(), sessionId, emitter);
    }
}
