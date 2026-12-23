package com.wenqu.ai.service.task;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.thread.ManagedPools;
import lombok.extern.slf4j.Slf4j;

/**
 * 异步任务状态推送中心：前端不再按固定间隔猜任务是否完成，而是订阅通道等推送。
 * <p>按通道隔离（runId / kbId / uid），订阅者只收到自己订阅通道的事件；心跳注释行防止中间层
 * 空闲断流。单实例内存派发，任务与订阅都在本副本内完成（多副本时事件落回发起任务的本副本）。
 */
@Slf4j
@Service
public class TaskEventHub {

    private static final long HEARTBEAT_MS = 15_000L;

    private final Map<String, CopyOnWriteArrayList<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeat = ManagedPools.singleScheduled("task-event-heartbeat", true);

    @PostConstruct
    void start() {
        heartbeat.scheduleWithFixedDelay(this::pulse, HEARTBEAT_MS, HEARTBEAT_MS, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void shutdown() {
        heartbeat.shutdownNow();
        subscribers.values().forEach(List::clear);
        subscribers.clear();
    }

    /** 订阅通道；连上立即回一条 ready 帧，供前端做一次初始对账（覆盖订阅前已结束的竞态）。 */
    public SseEmitter subscribe(String channel) {
        SseEmitter emitter = new SseEmitter(0L);
        CopyOnWriteArrayList<SseEmitter> list = subscribers.computeIfAbsent(channel,
                k -> new CopyOnWriteArrayList<>());
        list.add(emitter);
        Runnable remove = () -> {
            list.remove(emitter);
            if (list.isEmpty()) {
                subscribers.remove(channel, list);
            }
        };
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(e -> remove.run());
        send(emitter, frame("ready", channel, Map.of()));
        return emitter;
    }

    /** 答案级评测状态事件（通道名收敛在 Hub 内，减少业务类类型耦合）。 */
    public void publishEvalAnswer(String runId, boolean running, int done, int total) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("running", running);
        payload.put("progress", Map.of("done", done, "total", total));
        publish(TaskChannels.EVAL_ANSWER, "eval_answer", payload);
    }

    /** 检索评估运行进度/终态事件。 */
    public void publishEvalRun(String runId, boolean running, Integer done) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("running", running);
        if (done != null) {
            payload.put("done", done);
        }
        publish(TaskChannels.evalRun(runId), "eval_run", payload);
    }

    /** 发布任务事件（payload 只带状态与定位键，不带敏感业务数据；前端收到后按需拉详情）。 */
    public void publish(String channel, String type, Map<String, Object> payload) {
        CopyOnWriteArrayList<SseEmitter> list = subscribers.get(channel);
        if (list == null || list.isEmpty()) {
            return;
        }
        String json = frame(type, channel, payload == null ? Map.of() : payload);
        for (SseEmitter emitter : list) {
            send(emitter, json);
        }
    }

    private void pulse() {
        try {
            for (Map.Entry<String, CopyOnWriteArrayList<SseEmitter>> entry : subscribers.entrySet()) {
                for (SseEmitter emitter : entry.getValue()) {
                    try {
                        emitter.send(SseEmitter.event().comment("ping"));
                    } catch (Exception e) {
                        entry.getValue().remove(emitter);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[TASK] 心跳异常（忽略继续）: {}", e.getMessage());
        }
    }

    private void send(SseEmitter emitter, String json) {
        try {
            emitter.send(SseEmitter.event().data(json));
        } catch (Exception e) {
            emitter.completeWithError(e);
        }
    }

    private static String frame(String type, String channel, Map<String, Object> payload) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", type);
        frame.put("channel", channel);
        frame.put("payload", payload);
        frame.put("ts", System.currentTimeMillis());
        return JSON.toJSONString(frame);
    }
}
