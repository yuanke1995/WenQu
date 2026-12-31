package com.wenqu.ai.service.openrun;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.mapper.RunMapper;
import com.wenqu.ai.model.Run;
import com.wenqu.ai.model.RunEvent;
import com.wenqu.ai.run.RunEventStore;
import com.wenqu.ai.run.RunStatus;
import com.wenqu.ai.run.RunTokenStore;
import com.wenqu.ai.thread.ManagedPools;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** OpenRun v1 事件流：读 Run 统一序号（DB 结构事件 + Redis token），投影成冻结的 v1 事件。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenRunEventStream {

    private static final long POLL_MS = 80L;

    private final RunMapper runMapper;
    private final RunEventStore eventStore;
    private final RunTokenStore tokenStore;
    private final ExecutorService streams = ManagedPools.cached("openrun-stream", true);

    private record Source(long seq, String type, String content, boolean token) {
    }

    public void attach(String runId, long lastEventId, SseEmitter emitter) {
        AtomicBoolean closed = new AtomicBoolean(false);
        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(() -> closed.set(true));
        emitter.onError(t -> closed.set(true));
        streams.execute(() -> pump(runId, lastEventId, emitter, closed));
    }

    private void pump(String runId, long lastEventId, SseEmitter emitter, AtomicBoolean closed) {
        long cursor = lastEventId;
        boolean terminalSent = false;
        try {
            while (!closed.get()) {
                List<Source> frames = collect(runId, cursor);
                for (Source f : frames) {
                    cursor = Math.max(cursor, f.seq());
                    String v1 = v1Name(f.type());
                    if (v1 == null) {
                        continue;
                    }
                    Map<String, Object> payload = payload(runId, v1, f, runMapper.findByRunId(runId));
                    emitter.send(SseEmitter.event().id(String.valueOf(f.seq())).name(v1)
                            .data(JSON.toJSONString(payload)));
                    if ("run.done".equals(v1) || "run.error".equals(v1)) {
                        terminalSent = true;
                    }
                }
                Run run = runMapper.findByRunId(runId);
                if (terminalSent) {
                    break;
                }
                if (run != null && RunStatus.isTerminal(run.getStatus())
                        && collect(runId, cursor).isEmpty()) {
                    sendSyntheticTerminal(runId, run, emitter);
                    break;
                }
                if (frames.isEmpty()) {
                    Thread.sleep(POLL_MS);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.debug("[OPEN-RUN] 事件流结束 run={} cursor={}: {}", runId, cursor, e.toString());
        } finally {
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // 已断开
            }
        }
    }

    private List<Source> collect(String runId, long cursor) {
        List<Source> frames = new ArrayList<>();
        for (RunEvent ev : eventStore.eventsAfter(runId, cursor)) {
            long seq = ev.getSeq() == null ? cursor : ev.getSeq();
            if (seq <= cursor) {
                continue;
            }
            frames.add(new Source(seq, ev.getEventType(), ev.getPayloadJson(), false));
        }
        for (Map<String, Object> t : tokenStore.list(runId)) {
            long seq = asLong(t.get("seq"));
            if (seq <= cursor) {
                continue;
            }
            frames.add(new Source(seq, String.valueOf(t.get("type")),
                    String.valueOf(t.getOrDefault("content", "")), true));
        }
        frames.sort(Comparator.comparingLong(Source::seq));
        return frames;
    }

    private void sendSyntheticTerminal(String runId, Run run, SseEmitter emitter) throws Exception {
        if (RunStatus.INTERRUPTED.name().equals(run.getStatus())
                || RunStatus.FAILED.name().equals(run.getStatus())) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("runId", runId);
            p.put("status", "failed");
            p.put("code", run.getErrorCode() == null ? "run_interrupted" : run.getErrorCode());
            p.put("message", run.getErrorMessage() == null ? "运行已中断" : run.getErrorMessage());
            emitter.send(SseEmitter.event().name("run.error").data(JSON.toJSONString(p)));
            return;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("runId", runId);
        p.put("status", RunStatus.STOPPED.name().equals(run.getStatus()) ? "stopped" : "succeeded");
        p.put("finalContent", null);
        emitter.send(SseEmitter.event().name("run.done").data(JSON.toJSONString(p)));
    }

    private static String v1Name(String nativeType) {
        if (nativeType == null) {
            return null;
        }
        return switch (nativeType) {
            case "run.created" -> "run.started";
            case "token" -> "token";
            case "tool_status" -> "tool.status";
            case "plan" -> "plan.updated";
            case "approval_required", "ask_user", "deep_plan_approval" -> "approval.required";
            case "artifact" -> "artifact.created";
            case "done" -> "run.done";
            case "error" -> "run.error";
            default -> null;
        };
    }

    private static Map<String, Object> payload(String runId, String v1, Source f, Run run) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("runId", runId);
        String content = f.content() == null ? "" : f.content();
        switch (v1) {
            case "run.started" -> {
                JSONObject c = asObject(content);
                p.put("sessionId", c == null ? "" : c.getString("sessionId"));
                p.put("agentId", c == null ? "" : c.getString("agentId"));
                p.put("status", "running");
            }
            case "token" -> p.put("delta", content);
            case "tool.status" -> p.put("native", contentOf(content, "name", "status", "elapsedMs", "stepId"));
            case "plan.updated" -> p.put("plan", parseOrRaw(content));
            case "approval.required" -> {
                JSONObject c = asObject(content);
                p.put("kind", switch (f.type()) {
                    case "ask_user" -> "ask_user";
                    case "deep_plan_approval" -> "plan_approval";
                    default -> "tool_approval";
                });
                p.put("approvalId", firstNonBlank(c, "approvalId", "planApprovalId", "askId"));
                p.put("payload", parseOrRaw(content));
            }
            case "artifact.created" -> p.put("artifact", contentOf(content,
                    "id", "filename", "ext", "size", "preview", "description"));
            case "run.done" -> {
                JSONObject c = asObject(content);
                boolean stopped = run != null && RunStatus.STOPPED.name().equals(run.getStatus());
                p.put("status", stopped ? "stopped" : "succeeded");
                p.put("finalContent", c == null ? content : c.getString("finalContent"));
                if (c != null) {
                    p.put("usage", c.get("tokens"));
                    p.put("sources", c.get("sources"));
                    p.put("artifacts", c.get("artifacts"));
                }
            }
            case "run.error" -> {
                p.put("status", "failed");
                p.put("code", OpenRunErrorCode.classify(content));
                p.put("message", content);
            }
            default -> p.put("content", content);
        }
        return p;
    }

    private static JSONObject asObject(String content) {
        try {
            return JSON.parseObject(content);
        } catch (Exception e) {
            return null;
        }
    }

    private static Object parseOrRaw(String content) {
        JSONObject o = asObject(content);
        return o != null ? o : content;
    }

    private static Map<String, Object> contentOf(String content, String... fields) {
        JSONObject o = asObject(content);
        Map<String, Object> out = new LinkedHashMap<>();
        if (o == null) {
            out.put("raw", content);
            return out;
        }
        for (String f : fields) {
            if (o.get(f) != null) {
                out.put(f, o.get(f));
            }
        }
        return out;
    }

    private static String firstNonBlank(JSONObject o, String... keys) {
        if (o == null) {
            return "";
        }
        for (String k : keys) {
            String v = o.getString(k);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    private static long asLong(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return v == null ? 0L : Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
