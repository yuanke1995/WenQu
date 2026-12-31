package com.wenqu.ai.run;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.vo.chat.ChatRunStatusVo;
import lombok.extern.slf4j.Slf4j;

/**
 * 运行期实时控制门面：会话门、停止、状态、接流与 SSE/插话委托。
 * 业务真相在 c_ai_run/事件表；这里只做进程内协作与对 Run 内核的薄委托。
 */
@Slf4j
@Service
public class RunLiveControl {

    private final SessionEventService sessionEventService;
    private final RunMapper runMapper;
    private final RunInteractionService interactions;
    private final RunStreamService streamService;
    private final RunSessionGate sessionGate;
    private final RunSteerControl steerControl;
    private final RunSseDispatcher sseDispatcher;

    public RunLiveControl(SessionEventService sessionEventService, RunMapper runMapper,
                          RunInteractionService interactions, RunStreamService streamService,
                          RunSessionGate sessionGate, RunSteerControl steerControl,
                          RunSseDispatcher sseDispatcher) {
        this.sessionEventService = sessionEventService;
        this.runMapper = runMapper;
        this.interactions = interactions;
        this.streamService = streamService;
        this.sessionGate = sessionGate;
        this.steerControl = steerControl;
        this.sseDispatcher = sseDispatcher;
    }

    public boolean tryBeginTurn(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        try {
            if (runMapper.findActiveBySession(sessionId) != null) {
                return false;
            }
            return sessionGate.tryAcquire(sessionId);
        } catch (Exception e) {
            log.error("[TURN] 抢占会话门失败 session={}", sessionId, e);
            throw new BizException(503, "会话状态存储不可用，请稍后重试");
        }
    }

    public void endTurnMutex(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        try {
            sessionGate.release(sessionId);
        } catch (Exception e) {
            log.error("[TURN] 释放会话门失败 session={}", sessionId, e);
        }
    }

    public boolean waitBeginTurn(String sessionId, long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        while (System.currentTimeMillis() < deadline) {
            if (tryBeginTurn(sessionId)) {
                return true;
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    public boolean takeBareAbort(String sessionId, String turnId) {
        return false;
    }

    public boolean takeStopMark(String sessionId, String turnId) {
        return false;
    }

    public boolean stopTurn(String sessionId, String userId) {
        Run run = sessionId == null ? null : runMapper.findActiveBySession(sessionId);
        if (run == null || (userId != null && !userId.equals(run.getUserId()))) {
            return false;
        }
        StopOutcome outcome = interactions.stop(new RunStopSpec(run.getRunId(), "run.stop_requested", "{}"));
        if (outcome == StopOutcome.TERMINAL || outcome == StopOutcome.NOT_FOUND) {
            return false;
        }
        if (outcome == StopOutcome.REQUESTED) {
            RunExecutionRegistry.requestStop(sessionId);
        }
        sessionEventService.append(sessionId, userId, run.getRunId(), "stop", "用户停止本轮");
        return true;
    }

    public String turnIdOf(String sessionId) {
        if (sessionId == null) {
            return null;
        }
        RunExecutionRegistry.ActiveRun active = RunExecutionRegistry.get(sessionId);
        if (active != null) {
            return active.runId();
        }
        Run run = runMapper.findActiveBySession(sessionId);
        return run == null ? null : run.getRunId();
    }

    public String steerTurn(String sessionId, String userId, String text, List<String> images,
                            List<com.wenqu.ai.dto.ChatRequest.Attachment> attachments) {
        return steerControl.steerTurn(sessionId, userId, text, images, attachments);
    }

    public RunSteerControl.SteerOutcome steerTurnDetailed(String sessionId, String userId, String text,
                                                          List<String> images,
                                                          List<com.wenqu.ai.dto.ChatRequest.Attachment> attachments) {
        return steerControl.steerTurnDetailed(sessionId, userId, text, images, attachments);
    }

    public String activeTurnOwner(String sessionId) {
        return steerControl.activeTurnOwner(sessionId);
    }

    public void bindSteer(RunSteerControl.SteerDelivery delivery) {
        steerControl.bindSteer(delivery);
    }

    public static boolean clientDisconnected(SseEmitter emitter) {
        return RunSseSupport.isDead(emitter);
    }

    public static void forgetSseChannel(SseEmitter emitter) {
        RunSseSupport.remove(emitter);
    }

    public boolean sendSseEvent(SseEmitter emitter, String type, String content, String sessionId) {
        return sseDispatcher.sendSseEvent(emitter, type, content, sessionId);
    }

    public boolean sendSseEvent(SseEmitter emitter, String type, String content, String sessionId,
                                boolean ledger) {
        return sseDispatcher.sendSseEvent(emitter, type, content, sessionId, ledger);
    }

    public boolean sendSseEvent(RunSseDispatcher.SseEvent event) {
        return sseDispatcher.sendSseEvent(event);
    }

    public void addDegradation(List<Map<String, String>> list, Set<String> codes, String code, String msg) {
        sseDispatcher.addDegradation(list, codes, code, msg);
    }

    public void trackChannel(SseEmitter emitter) {
        sseDispatcher.trackChannel(emitter);
    }

    public void offerSnapshot(String sessionId, Supplier<Map<String, Object>> snapshotSource) {
        sseDispatcher.offerSnapshot(sessionId, snapshotSource);
    }

    public void completeEmitter(SseEmitter emitter) {
        sseDispatcher.completeEmitter(emitter);
    }

    public void persistTurnError(SseEmitter emitter) {
        sseDispatcher.persistTurnError(emitter);
    }

    public ChatRunStatusVo runStatus(String sessionId, String userId) {
        Run run = sessionId == null ? null : runMapper.findActiveBySession(sessionId);
        if (run == null || (userId != null && run.getUserId() != null && !userId.equals(run.getUserId()))
                || run.getStopRequestedAt() != null) {
            return new ChatRunStatusVo(false, null, null, null, null);
        }
        Long beganAt = run.getCreateTime() == null ? null
                : run.getCreateTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        return new ChatRunStatusVo(true, run.getRunId(), beganAt, null, null);
    }

    public void resumeTurn(String sessionId, String userId, SseEmitter emitter) {
        Run run = sessionId == null ? null : runMapper.findActiveBySession(sessionId);
        if (run == null || (userId != null && run.getUserId() != null && !userId.equals(run.getUserId()))) {
            streamService.attachEmpty(sessionId, emitter);
            return;
        }
        streamService.attachResume(run.getRunId(), sessionId, emitter);
    }
}
