package com.wenqu.ai.service.openrun;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wenqu.ai.mapper.OpenRunMapper;
import com.wenqu.ai.model.OpenRun;
import com.wenqu.ai.openapi.RequestIdFilter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 对外开放运行的读侧：中断收敛（{@code run_interrupted}）与 SSE 事件流回放/轮询。
 *
 * <p>从 {@link OpenRunService} 拆出，保持帧序与过期语义不变。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenRunEventStream {

    /**
     * 「已中断」判定阈值：超过这个时长还看不到回放缓冲，就不再认为它还在跑。
     * <p>取 30 分钟是有依据的上界：一轮的工作时长受 {@code chat.sseTimeoutMs} 截断（默认 5 分钟），
     * 等待人操作不计入其中，而审批等待上限 10 分钟——两者相加仍在半小时内。所以「半小时还没缓冲」
     * 只剩一种解释：跑它的进程已经没了（重启 / 副本切换 / 被杀）。</p>
     */
    private static final Duration ABANDONED_AFTER = Duration.ofMinutes(30);

    /** 中断码：v1 自产（不是从 native 文案猜的），见 docs/errors */
    private static final String RUN_INTERRUPTED = "run_interrupted";

    /** 无新帧时的等待切片：仅作跨副本/状态变化兜底，正常由 RunEventReplay.append 立即唤醒 */
    private static final long WAIT_SLICE_MS = 5_000L;

    private final OpenRunMapper mapper;
    private final RunEventReplay replay;

    /**
     * 卡在 {@code running} 又长时间没有任何事件缓冲的 run，收敛成 {@code run_interrupted}。
     * <p><b>为什么必须有一条读路径上的收敛</b>：投影层只在「进程还活着」时才写终态，
     * 服务重启/副本切换会让 c_ai_open_run 永远停在 running，集成方按文档轮询就永远等不到终态。
     * 放在读路径而不是定时任务里：不新增调度挂点（ScheduleCenter 正在别处重构），也天然只对
     * 「真的有人在看的那条 run」生效；判据是「年龄超阈值 + 回放缓冲不可用」，不靠猜。</p>
     */
    OpenRun reapIfAbandoned(OpenRun row) {
        if (row == null || !"running".equals(row.getStatus())){ return row; }
        LocalDateTime at = row.getCreateTime();
        if (at == null || at.isAfter(LocalDateTime.now().minus(ABANDONED_AFTER))){ return row; }
        // 还有缓冲 = 这一刻仍在写事件，不动它
        if (replay.available(row.getRunId())){ return row; }
        mapper.update(null, new LambdaUpdateWrapper<OpenRun>()
                .eq(OpenRun::getRunId, row.getRunId())
                .eq(OpenRun::getStatus, "running")
                .set(OpenRun::getStatus, "failed")
                .set(OpenRun::getErrorCode, RUN_INTERRUPTED)
                .set(OpenRun::getErrorMessage, "运行已中断（服务重启或副本切换）：长时间无事件且回放缓冲已过期")
                .set(OpenRun::getFinishTime, LocalDateTime.now()));
        log.warn("[OPEN-RUN] 中断收敛 run={} 建于 {}：状态置 run_interrupted", row.getRunId(), at);
        return mapper.selectById(row.getRunId());
    }

    /**
     * SSE 事件流：先按 Last-Event-ID 回放，再轮询回放缓冲推增量，直到终态。
     * <p>缓冲过期时如实回 {@code snapshot + run.error(resume_expired)}，由 SDK 降级重拉
     * GET /runs/{id}；不把过期伪装成一条新流从头开始。</p>
     */
    public void pump(String runId, long lastEventId, SseEmitter emitter) {
        long cursor = lastEventId;
        long deadline = System.currentTimeMillis() + RunEventReplay.RETENTION.toMillis();
        try {
            while (System.currentTimeMillis() < deadline) {
                long seenTick = replay.tickOf(runId);
                List<Map<String, Object>> frames = replay.since(runId, cursor);
                if (frames == null) {
                    sendResumeExpired(runId, cursor, emitter);
                    break;
                }
                boolean terminal = false;
                for (Map<String, Object> f : frames) {
                    long id = f.get("id") instanceof Number n ? n.longValue() : cursor;
                    emitter.send(SseEmitter.event()
                            .id(String.valueOf(id))
                            .name(String.valueOf(f.get("event")))
                            .data(String.valueOf(f.get("data"))));
                    cursor = id;
                    String ev = String.valueOf(f.get("event"));
                    if ("run.done".equals(ev) || "run.error".equals(ev)){ terminal = true; }
                }
                if (terminal){ break; }
                OpenRun row = mapper.selectById(runId);
                if (row != null && !"running".equals(row.getStatus()) && frames.isEmpty()){ break; }
                if (!frames.isEmpty()){ continue; }
                replay.awaitChange(runId, seenTick, WAIT_SLICE_MS);
            }
        } catch (Exception e) {
            // 客户端断开是 SSE 常态；其余异常留痕，不静默
            log.debug("[OPEN-RUN] 事件流结束 run={} cursor={}: {}", runId, cursor, e.getMessage());
        } finally {
            replay.forget(runId);
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // complete 在已断开的连接上会抛，收尾阶段无需再报
            }
        }
    }

    private void sendResumeExpired(String runId, long cursor, SseEmitter emitter) throws Exception {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("runId", runId);
        err.put("status", "failed");
        err.put("code", OpenRunErrorCode.RESUME_EXPIRED);
        err.put("message", "事件回放缓冲已过期，请重拉 GET /runs/{id}");
        err.put("request_id", RequestIdFilter.current() == null ? "" : RequestIdFilter.current());
        emitter.send(SseEmitter.event()
                .id(String.valueOf(Math.max(cursor, replay.latestId(runId))))
                .name("run.error").data(JSON.toJSONString(err)));
    }

    /** 回放首帧 + 启动后台推送；用 commonPool 而非问答池，长连接不占业务线程 */
    public void attach(String runId, long lastEventId, SseEmitter emitter) {
        List<Map<String, Object>> frames = replay.since(runId, lastEventId);
        long cursor = lastEventId;
        if (frames == null) {
            frames = List.of();
        } else {
            cursor = replayFrames(runId, frames, cursor, emitter);
        }
        OpenRun row = reapIfAbandoned(mapper.selectById(runId));
        if (row != null && !"running".equals(row.getStatus()) && frames.isEmpty()) {
            try {
                emitter.complete();
            } catch (Exception ignored) {
            }
            return;
        }
        final long at = cursor;
        CompletableFuture.runAsync(() -> pump(runId, at, emitter));
    }

    private static long replayFrames(String runId, List<Map<String, Object>> frames, long cursor, SseEmitter emitter) {
        long next = cursor;
        for (Map<String, Object> f : frames) {
            try {
                long id = f.get("id") instanceof Number n ? n.longValue() : next;
                emitter.send(SseEmitter.event().id(String.valueOf(id))
                        .name(String.valueOf(f.get("event"))).data(String.valueOf(f.get("data"))));
                next = id;
            } catch (Exception e) {
                log.warn("[OPEN-RUN] 回放首帧失败 run={}: {}", runId, e.getMessage());
            }
        }
        return next;
    }
}
