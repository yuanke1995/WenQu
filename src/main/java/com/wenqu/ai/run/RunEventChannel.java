package com.wenqu.ai.run;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.engine.RunEvent;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import lombok.extern.slf4j.Slf4j;

/**
 * Run 的事件出口：结构事件写 DB（可回放/可重建快照），token 增量写 Redis 短期流；
 * 不持有任何真实客户端连接（emitter() 只给引擎工具面一个收集型占位）。
 */
@Slf4j
public class RunEventChannel implements RunChannel {

    private static final long TOOL_OUTPUT_KEEP = 4000L;
    private static final long SNAPSHOT_MIN_INTERVAL_MS = 800L;
    private static final int SUBAGENT_FRAME_MAX = 400;

    private final String runId;
    private final String sessionId;
    private final RunEventStore eventStore;
    private final RunTokenStore tokenStore;
    private final SseEmitter placeholder = new CollectingSseEmitter();

    private final Map<String, String> mirror = new ConcurrentHashMap<>();
    private final Map<String, StringBuilder> toolOutputs = new LinkedHashMap<>();
    private final Map<String, Boolean> toolOutputTruncated = new LinkedHashMap<>();
    private final Map<String, String> preparing = new LinkedHashMap<>();
    private final List<String> subagentSteps = new ArrayList<>();

    private volatile Supplier<Map<String, Object>> snapshotSource;
    private volatile String lastWarn;
    private volatile String lastError;
    private volatile boolean closed;
    private volatile long latestSeq;
    private long seqFloor;
    private volatile long lastSnapshotAt;
    private final StringBuffer tokenBuf = new StringBuffer();
    private final StringBuffer processBuf = new StringBuffer();

    public RunEventChannel(String runId, String sessionId, RunEventStore eventStore,
                           RunTokenStore tokenStore) {
        this.runId = runId;
        this.sessionId = sessionId;
        this.eventStore = eventStore;
        this.tokenStore = tokenStore;
        this.seqFloor = eventStore.currentNextSeq(runId);
    }

    @Override
    public SseEmitter emitter() {
        return placeholder;
    }

    @Override
    public String sessionId() {
        return sessionId;
    }

    @Override
    public boolean emit(RunEvent event) {
        if (closed || event == null || event.type() == null) {
            return false;
        }
        RunEventType type = event.type();
        String content = event.content() == null ? "" : event.content();
        try {
            observe(type, content);
            long seq = eventStore.allocateSeq(runId, seqFloor);
            seqFloor = Math.max(seqFloor, seq);
            latestSeq = Math.max(latestSeq, seq);
            if (isTransient(type)) {
                tokenStore.append(runId, new RunTokenStore.TokenEntry(seq, type.sseName(), content,
                        posOf(type, content), LocalDateTime.now()));
                maybeSnapshot();
                return true;
            }
            eventStore.appendAtSeq(runId, seq, type.sseName(), content);
        } catch (RuntimeException e) {
            log.warn("[RUN] 事件落库失败 run={} type={}: {}", runId, type.sseName(), e.toString());
        }
        saveSnapshot();
        return true;
    }

    private static boolean isTransient(RunEventType type) {
        return switch (type) {
            case TOKEN, PROCESS, THINKING, DEEP_PLAN_DELTA, TOOL_OUTPUT, SUBAGENT_STEP -> true;
            default -> false;
        };
    }

    private Integer posOf(RunEventType type, String content) {
        if (type == RunEventType.TOKEN) {
            tokenBuf.append(content);
            return tokenBuf.length();
        }
        if (type == RunEventType.PROCESS) {
            processBuf.append(content);
            return processBuf.length();
        }
        return null;
    }

    private void observe(RunEventType type, String content) {
        if (type == RunEventType.WARN) {
            lastWarn = content;
        }
        if (type == RunEventType.ERROR) {
            lastError = content;
        }
        if (type.mirror()) {
            mirror.put(type.sseName(), content);
        }
        switch (type) {
            case TOOL_OUTPUT -> observeToolOutput(content);
            case TOOL_STATUS -> observeToolStatus(content);
            case SUBAGENT_STEP -> observeSubagent(content);
            default -> {
            }
        }
    }

    private void observeToolOutput(String content) {
        try {
            JSONObject o = JSON.parseObject(content);
            if (o == null) {
                return;
            }
            String name = o.getString("name");
            String delta = o.getString("delta");
            if (name == null || delta == null) {
                return;
            }
            StringBuilder buf = toolOutputs.computeIfAbsent(name, k -> new StringBuilder());
            buf.append(delta);
            if (buf.length() > TOOL_OUTPUT_KEEP) {
                buf.delete(0, buf.length() - (int) TOOL_OUTPUT_KEEP);
                toolOutputTruncated.put(name, true);
            }
        } catch (Exception ignored) {
            // 脏帧不进快照
        }
    }

    private void observeToolStatus(String content) {
        try {
            JSONObject o = JSON.parseObject(content);
            if (o == null) {
                return;
            }
            String name = o.getString("name");
            if (name == null || name.isBlank()) {
                return;
            }
            boolean preparingFrame = Boolean.TRUE.equals(o.get("preparing"));
            if (preparingFrame) {
                preparing.put(name, content);
            } else {
                preparing.remove(name);
                String status = o.getString("status");
                if ("start".equals(status) || "done".equals(status) || "error".equals(status)) {
                    toolOutputs.remove(name);
                    toolOutputTruncated.remove(name);
                    if ("run_code".equals(name) && "done".equals(status)) {
                        mirror.remove(RunEventType.RUNCODE_PROGRESS.sseName());
                    }
                }
            }
        } catch (Exception ignored) {
            // 脏帧不进快照
        }
    }

    private void observeSubagent(String content) {
        if (content == null || content.length() > 64_000) {
            return;
        }
        if (subagentSteps.size() >= SUBAGENT_FRAME_MAX) {
            subagentSteps.remove(0);
        }
        subagentSteps.add(content);
    }

    private void maybeSnapshot() {
        if (System.currentTimeMillis() - lastSnapshotAt >= SNAPSHOT_MIN_INTERVAL_MS) {
            saveSnapshot();
        }
    }

    /** 把当前快照写入 DB 检查点（结构事件后/周期/挂起/终态）。 */
    public synchronized void saveSnapshot() {
        try {
            Map<String, Object> snap = buildSnapshot();
            eventStore.saveSnapshot(runId, latestSeq, JSON.toJSONString(snap));
            lastSnapshotAt = System.currentTimeMillis();
        } catch (RuntimeException e) {
            log.warn("[RUN] 快照写入失败 run={}: {}", runId, e.toString());
        }
    }

    private Map<String, Object> buildSnapshot() {
        Map<String, Object> snap = new LinkedHashMap<>();
        Supplier<Map<String, Object>> src = snapshotSource;
        if (src != null) {
            try {
                Map<String, Object> built = src.get();
                if (built != null) {
                    snap.putAll(built);
                }
            } catch (Exception e) {
                log.debug("[RUN] 快照供给构建失败 run={}: {}", runId, e.toString());
            }
        }
        snap.put("running", true);
        snap.putIfAbsent("phase", "pre");
        snap.put("turnId", runId);
        snap.put("seq", latestSeq);
        snap.put("events", new LinkedHashMap<>(mirror));
        Map<String, Object> outputs = new LinkedHashMap<>();
        for (Map.Entry<String, StringBuilder> e : toolOutputs.entrySet()) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("text", e.getValue().toString());
            one.put("truncated", Boolean.TRUE.equals(toolOutputTruncated.get(e.getKey())));
            outputs.put(e.getKey(), one);
        }
        snap.put("toolOutputs", outputs);
        snap.put("preparing", new ArrayList<>(preparing.values()));
        snap.put("subagentSteps", new ArrayList<>(subagentSteps));
        return snap;
    }

    @Override
    public String lastWarn() {
        return lastWarn;
    }

    @Override
    public void offerSnapshot(Supplier<Map<String, Object>> source) {
        this.snapshotSource = source;
    }

    @Override
    public void complete() {
        if (!closed) {
            saveSnapshot();
            closed = true;
        }
    }

    public String lastError() {
        return lastError;
    }

    public long latestSeq() {
        return latestSeq;
    }

    public void markClosed() {
        closed = true;
    }
}
