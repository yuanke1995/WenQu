package com.wenqu.ai.run;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.service.session.SessionService;
import lombok.extern.slf4j.Slf4j;

/** SSE 通道可用性、账本整形与错误暂存（统一 SSE 支撑）。 */
@Slf4j
public final class RunSseSupport {

    private RunSseSupport() {
    }

    private static final Set<String> LEDGER_SSE_TYPES = RunEventType.sseLedgerNames();
    private static final String TOOL_STATUS_SSE_TYPE = RunEventType.TOOL_STATUS.sseName();
    private static final ConcurrentHashMap<SseEmitter, AtomicBoolean> ACTIVE_SSE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<SseEmitter, TurnError> TURN_ERRORS = new ConcurrentHashMap<>();

    public record Row(String type, String payload) {
    }

    public record TurnError(String sessionId, String turnId, String text) {
    }

    public static void track(SseEmitter emitter) {
        if (emitter != null) {
            ACTIVE_SSE.put(emitter, new AtomicBoolean());
        }
    }

    public static boolean isDead(SseEmitter emitter) {
        AtomicBoolean dead = emitter == null ? null : ACTIVE_SSE.get(emitter);
        return dead != null && dead.get();
    }

    public static void markDead(SseEmitter emitter) {
        AtomicBoolean flag = emitter == null ? null : ACTIVE_SSE.get(emitter);
        if (flag != null) {
            flag.set(true);
        }
    }

    public static void remove(SseEmitter emitter) {
        if (emitter != null) {
            ACTIVE_SSE.remove(emitter);
        }
    }

    public static void putError(SseEmitter emitter, String sessionId, String turnId, String text) {
        if (emitter != null) {
            TURN_ERRORS.put(emitter, new TurnError(sessionId, turnId, text));
        }
    }

    public static boolean saveError(SseEmitter emitter, SessionService sessionService) {
        TurnError err = emitter == null ? null : TURN_ERRORS.remove(emitter);
        if (err == null || err.sessionId() == null) {
            return false;
        }
        sessionService.saveTurnFailure(err.sessionId(), err.turnId(), err.text());
        return true;
    }

    public static Row resolveLedgerRow(String type, String content) {
        boolean toolLedger = TOOL_STATUS_SSE_TYPE.equals(type);
        if (!LEDGER_SSE_TYPES.contains(type) && !toolLedger) {
            return null;
        }
        String ledgerType = toolLedger ? "tool" : type;
        String ledgerPayload = toolLedger ? toolLedgerPayload(content) : content;
        return ledgerPayload == null ? null : new Row(ledgerType, ledgerPayload);
    }

    private static String toolLedgerPayload(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        try {
            JSONObject o = JSON.parseObject(content);
            String status = o.getString("status");
            if (status == null || "start".equals(status)
                    || Boolean.TRUE.equals(o.getBoolean("preparing"))) {
                return null;
            }
            JSONObject out = new JSONObject();
            for (String k : new String[]{"name", "label", "hint", "status", "elapsedMs",
                    "stepId", "startedAtMs", "waitedMs"}) {
                Object v = o.get(k);
                if (v != null) {
                    out.put(k, v);
                }
            }
            String args = o.getString("args");
            if (args != null && !args.isBlank() && args.length() <= 200) {
                out.put("args", args);
            }
            String result = o.getString("result");
            if (result != null && !result.isBlank()) {
                out.put("result", clip(result, 240));
            }
            return out.toJSONString();
        } catch (Exception e) {
            log.debug("[LEDGER] tool_status 载荷解析失败，跳过: {}", e.getMessage());
            return null;
        }
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    public static String frameBody(String type, String content, String sessionId, Long seq) {
        JSONObject o = new JSONObject();
        o.put("type", type);
        o.put("content", content == null ? "" : content);
        o.put("sessionId", sessionId == null ? "" : sessionId);
        if (seq != null) {
            o.put("seq", seq);
        }
        return o.toJSONString();
    }

    public static boolean sendDirect(SseEmitter emitter, String type, String content, String sessionId) {
        if (emitter == null) {
            return false;
        }
        try {
            emitter.send(SseEmitter.event().name(type).data(frameBody(type, content, sessionId, null)));
            return true;
        } catch (IOException e) {
            markDead(emitter);
            log.warn("[FAIL-LOUD] SSE 客户端断开 (type={}, session={}): {}", type, sessionId, e.getMessage());
            return false;
        } catch (IllegalStateException e) {
            markDead(emitter);
            log.debug("[SSE] 通道已关闭，事件丢弃 (type={}, session={}): {}", type, sessionId, e.getMessage());
            return false;
        }
    }

    public static boolean sendFrame(SseEmitter emitter, String type, String content, String sessionId, Object seq) {
        if (emitter == null) {
            return false;
        }
        try {
            Long seqNum = seq instanceof Number n ? n.longValue() : null;
            emitter.send(SseEmitter.event().name(type).data(frameBody(type, content, sessionId, seqNum)));
            return true;
        } catch (Exception e) {
            log.debug("[RUN] 接流首帧发送失败（观众可能又走了）: session={} {}", sessionId, e.getMessage());
            return false;
        }
    }

    public static String toJson(Object value) {
        return JSON.toJSONString(value);
    }

    public static Map<String, Object> mapOf(String key, Object value) {
        return Map.of(key, value);
    }
}
