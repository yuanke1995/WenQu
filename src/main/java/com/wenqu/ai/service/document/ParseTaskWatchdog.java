package com.wenqu.ai.service.document;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

/**
 * 解析任务看门狗：记录运行句柄，定时巡检超过 taskTimeoutMs 仍在跑的任务并中断线程。
 */
@Slf4j
final class ParseTaskWatchdog {

    /** 看门狗巡检间隔 */
    private static final long WATCHDOG_INTERVAL_MS = 5_000;

    private final ParseQueueSettings settings;
    /** 任务运行句柄：taskId → 线程/起点，看门狗据此判定超时并中断 */
    private final Map<String, TaskHandle> handles = new ConcurrentHashMap<>();

    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "doc-parse-watchdog");
        t.setDaemon(true);
        return t;
    });

    ParseTaskWatchdog(ParseQueueSettings settings) {
        this.settings = settings;
    }

    /** 登记运行中的任务句柄 */
    void register(String taskId, long startedAt) {
        handles.put(taskId, new TaskHandle(Thread.currentThread(), startedAt));
    }

    /** 任务结束（成功/失败）移除句柄 */
    void unregister(String taskId) {
        handles.remove(taskId);
    }

    /** 定时巡检：超过 parse.taskTimeoutMs 仍在跑的任务，中断线程（租约超时后会由 reapTimeouts 兜底回收） */
    void start() {
        watchdog.scheduleWithFixedDelay(() -> {
            try {
                long limit = settings.taskTimeoutMillis();
                for (Map.Entry<String, TaskHandle> en : handles.entrySet()) {
                    TaskHandle h = en.getValue();
                    if (System.currentTimeMillis() - h.startedAt > limit) {
                        log.warn("[PARSE-QUEUE] 任务超时（>{}ms）中断: task={} doc={}",
                                limit, en.getKey(), h.thread.getName());
                        h.thread.interrupt();
                    }
                }
            } catch (Exception e) {
                log.warn("[PARSE-QUEUE] 看门狗巡检异常: {}", e.getMessage());
            }
        }, WATCHDOG_INTERVAL_MS, WATCHDOG_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    /** 在同一个单线程调度器上排一次性任务（入队即时触发扫描等短延迟动作用）。 */
    void scheduleOnce(Runnable task, long delayMs) {
        watchdog.schedule(task, delayMs, TimeUnit.MILLISECONDS);
    }

    void shutdown() {
        watchdog.shutdownNow();
    }

    private static final class TaskHandle {
        final Thread thread;
        final long startedAt;

        TaskHandle(Thread thread, long startedAt) {
            this.thread = thread;
            this.startedAt = startedAt;
        }
    }
}
