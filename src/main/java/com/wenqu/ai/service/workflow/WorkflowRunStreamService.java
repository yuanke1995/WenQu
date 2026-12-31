package com.wenqu.ai.service.workflow;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.model.WorkflowRun;
import com.wenqu.ai.run.RunSseFrames;
import com.wenqu.ai.thread.ManagedPools;
import lombok.extern.slf4j.Slf4j;

/** 工作流运行进度流：进程内缓冲 + 多观众 SSE 扇出（只读进度，不参与执行生命周期）。 */
@Slf4j
@Service
public class WorkflowRunStreamService {

    private static final long KEEPALIVE_MS = 20_000;
    private static final int BUFFER_MAX_TRACES = 400;

    static String key(String runId) {
        return "wf:" + runId;
    }

    private static final class Buffer {
        private final Deque<Map<String, Object>> traces = new ArrayDeque<>();
        private final List<SseEmitter> subs = new ArrayList<>();
        private volatile String status = "queued";
        private volatile String message;
        private volatile Map<String, Object> done;
        private long seq;
        private boolean closed;

        synchronized void addTrace(Map<String, Object> trace) {
            traces.addLast(trace);
            while (traces.size() > BUFFER_MAX_TRACES){ traces.pollFirst(); }
        }

        synchronized List<Map<String, Object>> traces() {
            return new ArrayList<>(traces);
        }

        synchronized void addSub(SseEmitter emitter) {
            if (!closed){ subs.add(emitter); }
        }

        synchronized void removeSub(SseEmitter emitter) {
            subs.remove(emitter);
        }

        synchronized List<SseEmitter> subsCopy() {
            return new ArrayList<>(subs);
        }

        synchronized long nextSeq() {
            return ++seq;
        }

        synchronized void copyFrom(Buffer other) {
            if (other.message != null){ message = other.message; }
            if (other.status != null){ status = other.status; }
            if (other.done != null){ done = other.done; }
        }
    }

    private final Map<String, Buffer> buffers = new ConcurrentHashMap<>();
    private ScheduledExecutorService keepalive;

    @PostConstruct
    void startKeepalive() {
        keepalive = ManagedPools.singleScheduled("wf-stream-keepalive", true);
        keepalive.scheduleWithFixedDelay(this::tickKeepalive, KEEPALIVE_MS, KEEPALIVE_MS, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stopKeepalive() {
        if (keepalive != null){ keepalive.shutdownNow(); }
        for (String k : new ArrayList<>(buffers.keySet())) {
            finish(k);
        }
        buffers.clear();
    }

    private void tickKeepalive() {
        for (String k : new ArrayList<>(buffers.keySet())) {
            publish(k, "ping", "{}");
        }
    }

    public static boolean isTerminal(String status) {
        return WorkflowRunStatus.SUCCESS.equals(status) || WorkflowRunStatus.FAILED.equals(status)
                || WorkflowRunStatus.TIMEOUT.equals(status) || WorkflowRunStatus.CANCELLED.equals(status);
    }

    public void beginRun(String runId, String ownerUid) {
        if (runId == null || runId.isBlank()){ return; }
        buffers.computeIfAbsent(key(runId), x -> new Buffer());
    }

    public SseEmitter subscribe(String runId, String status, List<Map<String, Object>> traces) {
        SseEmitter em = new SseEmitter(0L);
        String k = key(runId);
        Buffer b = buffers.get(k);
        if (b == null) {
            replayFromRunRow(em, k, status, traces);
            return em;
        }
        synchronized (b) {
            if (b.closed) {
                replayFromRunRow(em, k, b.status == null ? status : b.status,
                        b.traces().isEmpty() ? traces : b.traces());
                return em;
            }
            Map<String, Object> snap = snapshot(k, b);
            b.addSub(em);
            em.onCompletion(() -> b.removeSub(em));
            em.onTimeout(() -> b.removeSub(em));
            em.onError(t -> b.removeSub(em));
            try {
                em.send(SseEmitter.event().name("snapshot")
                        .data(RunSseFrames.rawFrame("snapshot", JSON.toJSONString(snap), k,
                                snap.get("seq") instanceof Number n ? n.longValue() : 0L)));
            } catch (Exception e) {
                b.removeSub(em);
                try {
                    em.complete();
                } catch (Exception ignored) {
                    // 已断开
                }
            }
        }
        return em;
    }

    private Map<String, Object> snapshot(String k, Buffer b) {
        Map<String, Object> snap = new LinkedHashMap<>();
        synchronized (b) {
            snap.put(WorkflowRunStatus.RUNNING, !b.closed);
            snap.put("status", b.status);
            if (b.message != null){ snap.put("message", b.message); }
            snap.put("traces", b.traces());
            if (b.done != null){ snap.put("done", b.done); }
            snap.put("seq", b.seq);
        }
        return snap;
    }

    private void replayFromRunRow(SseEmitter em, String k, String status, List<Map<String, Object>> traces) {
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put(WorkflowRunStatus.RUNNING, false);
        snap.put("status", status);
        snap.put("traces", traces == null ? List.of() : traces);
        try {
            em.send(SseEmitter.event().name("snapshot")
                    .data(RunSseFrames.rawFrame("snapshot", JSON.toJSONString(snap), k, 0)));
            em.send(SseEmitter.event().name("done")
                    .data(RunSseFrames.rawFrame("done", JSON.toJSONString(snap), k, 0)));
            em.complete();
        } catch (Exception e) {
            try {
                em.complete();
            } catch (Exception ignored) {
                // 已关闭
            }
        }
    }

    public void publishTrace(String runId, Map<String, Object> trace) {
        Buffer b = buffers.get(key(runId));
        if (b != null){ b.addTrace(trace); }
        publish(key(runId), "trace", JSON.toJSONString(trace));
    }

    public void publishNodeStart(String runId, Map<String, Object> m) {
        publish(key(runId), "node_start", JSON.toJSONString(m));
    }

    public void publishStatus(String runId, String status, String message) {
        Buffer b = buffers.get(key(runId));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", status);
        if (message != null){ m.put("message", message); }
        if (b != null) {
            b.status = status;
            b.message = message;
        }
        publish(key(runId), "status", JSON.toJSONString(m));
    }

    public void publishDone(String runId, WorkflowRun run) {
        String k = key(runId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", run.getStatus());
        m.put("runId", run.getId());
        m.put("outputs", run.getOutputs());
        m.put("error", run.getError());
        m.put("durationMs", run.getDurationMs());
        m.put("nodeTraces", run.getNodeTraces());
        Buffer b = buffers.get(k);
        if (b != null) {
            b.status = run.getStatus();
            b.done = m;
        }
        publish(k, "done", JSON.toJSONString(m));
        finish(k);
        buffers.remove(k);
    }

    private void publish(String k, String type, String content) {
        Buffer b = buffers.get(k);
        if (b == null){ return; }
        List<SseEmitter> subs;
        long seq;
        synchronized (b) {
            if (b.closed || b.subs.isEmpty()){ return; }
            seq = b.nextSeq();
            subs = b.subsCopy();
        }
        String frame = RunSseFrames.frame(type, content == null ? "" : content, k, seq, null);
        for (SseEmitter em : subs) {
            try {
                em.send(SseEmitter.event().name(type).data(frame));
            } catch (Exception e) {
                b.removeSub(em);
                try {
                    em.complete();
                } catch (Exception ignored) {
                    // 已断开
                }
            }
        }
    }

    private void finish(String k) {
        Buffer b = buffers.get(k);
        if (b == null){ return; }
        List<SseEmitter> subs;
        synchronized (b) {
            if (b.closed){ return; }
            b.closed = true;
            subs = b.subsCopy();
            b.subs.clear();
        }
        for (SseEmitter em : subs) {
            try {
                em.complete();
            } catch (Exception ignored) {
                // 已断开
            }
        }
    }
}
