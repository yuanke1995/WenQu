package com.wenqu.ai.run;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.engine.RunEvent;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.session.SessionEventService;
import com.wenqu.ai.service.session.SessionService;
import lombok.extern.slf4j.Slf4j;

/** SSE 事件投递与账本留痕：有活跃 Run 通道时写 Run 事件日志，否则直发通道。 */
@Slf4j
@Service
public class RunSseDispatcher {

    private final ConfigService configService;
    private final SessionEventService sessionEventService;
    private final SessionService sessionService;

    public RunSseDispatcher(ConfigService configService, SessionEventService sessionEventService,
                            SessionService sessionService) {
        this.configService = configService;
        this.sessionEventService = sessionEventService;
        this.sessionService = sessionService;
    }

    public void trackChannel(SseEmitter emitter) {
        RunSseSupport.track(emitter);
    }

    public void addDegradation(List<Map<String, String>> list, Set<String> codes, String code, String msg) {
        synchronized (codes) {
            if (!codes.add(code)) {
                return;
            }
            if (configService.getBoolean("chat.retrievalDebugEnabled")) {
                list.add(Map.of("code", code, "msg", msg, "level", "debug"));
            }
        }
    }

    public boolean sendSseEvent(SseEmitter emitter, String type, String content, String sessionId) {
        return sendSseEvent(new SseEvent(emitter, type, content, sessionId, null, null, true));
    }

    public boolean sendSseEvent(SseEmitter emitter, String type, String content, String sessionId,
                                boolean ledger) {
        return sendSseEvent(new SseEvent(emitter, type, content, sessionId, null, null, ledger));
    }

    public record SseEvent(SseEmitter emitter, String type, String content, String sessionId,
                           String ledgerUserId, String ledgerTurnId, boolean ledger) {
    }

    public boolean sendSseEvent(SseEvent event) {
        SseEmitter emitter = event.emitter();
        String type = event.type();
        String content = event.content();
        String sessionId = event.sessionId();
        RunExecutionRegistry.ActiveRun active = sessionId == null ? null : RunExecutionRegistry.get(sessionId);
        String turnId = event.ledgerTurnId() != null ? event.ledgerTurnId()
                : active == null ? null : active.runId();
        if (event.ledger()) {
            appendLedger(event, turnId, active);
        }
        if ("error".equals(type) && content != null && !content.isBlank()) {
            RunSseSupport.putError(emitter, sessionId, turnId, content);
        }
        if (active != null) {
            RunEventType known = RunEventType.bySseName(type);
            if (known != null) {
                return active.channel().emit(RunEvent.of(known, content));
            }
        }
        if (RunSseSupport.isDead(emitter)) {
            return false;
        }
        return RunSseSupport.sendDirect(emitter, type, content, sessionId);
    }

    private void appendLedger(SseEvent event, String turnId, RunExecutionRegistry.ActiveRun active) {
        RunSseSupport.Row row = RunSseSupport.resolveLedgerRow(event.type(), event.content());
        if (row == null) {
            return;
        }
        String uid = event.ledgerUserId() != null ? event.ledgerUserId()
                : active == null ? null : active.userId();
        sessionEventService.append(event.sessionId(), uid, turnId, row.type(), row.payload());
    }

    public void offerSnapshot(String sessionId, java.util.function.Supplier<Map<String, Object>> snapshotSource) {
        RunChannel channel = RunExecutionRegistry.channel(sessionId);
        if (channel != null) {
            channel.offerSnapshot(snapshotSource);
        }
    }

    public void completeEmitter(SseEmitter emitter) {
        persistTurnError(emitter);
        try {
            if (emitter != null) {
                emitter.complete();
            }
        } catch (Exception e) {
            log.debug("[RUN] 关闭 SSE 通道异常（可能已断开）: {}", e.getMessage());
        }
    }

    public void persistTurnError(SseEmitter emitter) {
        RunSseSupport.saveError(emitter, sessionService);
    }
}
