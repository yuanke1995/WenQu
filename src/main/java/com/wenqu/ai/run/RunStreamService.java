package com.wenqu.ai.run;

import java.time.LocalDateTime;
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
import com.wenqu.ai.thread.ManagedPools;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Run 只读订阅：按「DB 快照 + DB 结构事件 + Redis token 增量」推送 SSE，不执行、不改写 Run 状态。
 * <p>断线/重连/进程重启都不影响执行；订阅失败只摘连接。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RunStreamService {

    private static final long POLL_MS = 80L;

    private final RunMapper runMapper;
    private final RunEventStore eventStore;
    private final RunTokenStore tokenStore;
    private final ExecutorService streams = ManagedPools.cached("run-stream", true);

    private record Frame(String type, String content, long seq, Integer pos) {
    }

    private static final class Cursor {
        long eventSeq;
        long tokenId;
        long tokenFloorTs;
        boolean terminalSent;
    }

    /** 新建问答的首条流：从第一帧开始追，不先推快照（前端按实时帧走）。 */
    public void attachNew(String runId, String sessionId, SseEmitter emitter) {
        AtomicBoolean closed = new AtomicBoolean(false);
        bindClose(emitter, closed);
        streams.execute(() -> follow(runId, sessionId, emitter, false, closed));
    }

    /** 断线接流：先快照（若无可重建快照则 running:false），再追增量。 */
    public void attachResume(String runId, String sessionId, SseEmitter emitter) {
        AtomicBoolean closed = new AtomicBoolean(false);
        bindClose(emitter, closed);
        streams.execute(() -> follow(runId, sessionId, emitter, true, closed));
    }

    /** 只有连接没有运行：直接回 running:false 并关流。 */
    public void attachEmpty(String sessionId, SseEmitter emitter) {
        try {
            send(emitter, sessionId, new Frame("snapshot", JSON.toJSONString(Map.of("running", false)),
                    0L, null));
        } catch (Exception ignored) {
            // 连接已断
        }
        completeQuietly(emitter);
    }

    private static void bindClose(SseEmitter emitter, AtomicBoolean closed) {
        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(() -> closed.set(true));
        emitter.onError(t -> closed.set(true));
    }

    private void follow(String runId, String sessionId, SseEmitter emitter, boolean resume,
                        AtomicBoolean closed) {
        Cursor cursor = new Cursor();
        try {
            if (resume) {
                SnapshotState state = sendSnapshot(runId, sessionId, emitter);
                cursor.eventSeq = state.seq;
                if (state.terminal) {
                    return;
                }
            }
            while (!closed.get()) {
                List<Frame> batch = collect(runId, cursor);
                for (Frame f : batch) {
                    cursor.eventSeq = Math.max(cursor.eventSeq, f.seq());
                    if (isInternal(f.type())) {
                        continue;
                    }
                    send(emitter, sessionId, f);
                    if ("done".equals(f.type()) || "error".equals(f.type())) {
                        cursor.terminalSent = true;
                    }
                }
                Run run = runMapper.findByRunId(runId);
                if (cursor.terminalSent) {
                    break;
                }
                if (run != null && RunStatus.isTerminal(run.getStatus())
                        && collect(runId, cursor).isEmpty()) {
                    sendSyntheticTerminal(run, sessionId, emitter);
                    break;
                }
                if (batch.isEmpty()) {
                    Thread.sleep(POLL_MS);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.debug("[RUN] 订阅结束 run={} session={}: {}", runId, sessionId, e.toString());
        } finally {
            completeQuietly(emitter);
        }
    }

    /** 把 DB 结构事件与 Redis token 合并成按统一 seq 单调的一批帧（已跳过旧 token）。 */
    private List<Frame> collect(String runId, Cursor cursor) {
        java.util.List<Frame> out = new java.util.ArrayList<>();
        for (RunEvent ev : eventStore.eventsAfter(runId, cursor.eventSeq)) {
            long seq = ev.getSeq() == null ? cursor.eventSeq : ev.getSeq();
            if (seq <= cursor.eventSeq) {
                continue;
            }
            out.add(new Frame(ev.getEventType(), ev.getPayloadJson(), seq, null));
        }
        long maxTokenId = cursor.tokenId;
        for (Map<String, Object> t : tokenStore.list(runId)) {
            long id = asLong(t.get("id"));
            if (id <= cursor.tokenId || id <= 0) {
                continue;
            }
            maxTokenId = Math.max(maxTokenId, id);
            long seq = asLong(t.get("seq"));
            if (seq <= cursor.eventSeq) {
                continue;
            }
            String type = String.valueOf(t.get("type"));
            String content = String.valueOf(t.getOrDefault("content", ""));
            Integer pos = t.get("pos") instanceof Number n ? n.intValue() : null;
            out.add(new Frame(type, content, seq, pos));
        }
        cursor.tokenId = maxTokenId;
        out.sort(java.util.Comparator.comparingLong(Frame::seq));
        return out;
    }

    private record SnapshotState(long seq, LocalDateTime createdAt, boolean terminal) {
    }

    private SnapshotState sendSnapshot(String runId, String sessionId, SseEmitter emitter) throws Exception {
        Run run = runMapper.findByRunId(runId);
        boolean terminal = run != null && RunStatus.isTerminal(run.getStatus());
        var row = eventStore.latestSnapshot(runId);
        Map<String, Object> snap = new LinkedHashMap<>();
        if (row != null) {
            try {
                JSONObject parsed = JSON.parseObject(row.getSnapshotJson());
                if (parsed != null) {
                    snap.putAll(parsed);
                }
            } catch (Exception ignored) {
                // 快照损坏按空快照处理
            }
        }
        long seq = row == null || row.getSeq() == null ? 0L : row.getSeq();
        LocalDateTime createdAt = row == null ? null : row.getCreatedAt();
        snap.put("running", !terminal);
        snap.put("seq", seq);
        snap.put("turnId", runId);
        snap.put("sessionId", sessionId);
        send(emitter, sessionId, new Frame("snapshot", JSON.toJSONString(snap), seq, null));
        return new SnapshotState(seq, createdAt, terminal);
    }

    private void sendSyntheticTerminal(Run run, String sessionId, SseEmitter emitter) throws Exception {
        if (RunStatus.INTERRUPTED.name().equals(run.getStatus())
                || RunStatus.FAILED.name().equals(run.getStatus())) {
            String msg = run.getErrorMessage() == null || run.getErrorMessage().isBlank()
                    ? "回答这一轮时服务内部出现异常，请重试" : run.getErrorMessage();
            send(emitter, sessionId, new Frame("error", msg, 0L, null));
            return;
        }
        Map<String, Object> done = new LinkedHashMap<>();
        done.put("finalContent", "");
        done.put("sources", List.of());
        done.put("degradations", List.of());
        done.put("engine", "agentscope");
        send(emitter, sessionId, new Frame("done", JSON.toJSONString(done), 0L, null));
    }

    private static boolean isInternal(String type) {
        return type == null || type.startsWith("run.") || type.startsWith("interaction.");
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

    private static void send(SseEmitter emitter, String sessionId, Frame f) throws Exception {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", f.type());
        frame.put("content", f.content() == null ? "" : f.content());
        frame.put("sessionId", sessionId);
        frame.put("seq", f.seq());
        if (f.pos() != null) {
            frame.put("pos", f.pos());
        }
        emitter.send(SseEmitter.event().name(f.type()).data(JSON.toJSONString(frame)));
    }

    private static void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // 已断开
        }
    }
}
