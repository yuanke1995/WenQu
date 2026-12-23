package com.wenqu.ai.service.ops;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import com.wenqu.ai.thread.ManagedPools;

/**
 * 定时任务运行态：执行中标记集合与失败重试延迟队列。
 */
@Component
class ScheduledJobRuntimeState {

    /** 正在执行的任务 id（防同一任务上轮未跑完又被触发；单实例内有效） */
    private final Set<String> runningJobs = ConcurrentHashMap.newKeySet();

    /** 失败重试的延迟队列：重试期间任务仍占着 runningJobs，避免被下一拍或手动触发插队 */
    private final ScheduledExecutorService retryScheduler = ManagedPools.singleScheduled("scheduled-job-retry", true);

    Set<String> runningJobs() {
        return runningJobs;
    }

    void scheduleRetry(Runnable task, long delaySeconds) {
        retryScheduler.schedule(task, delaySeconds, TimeUnit.SECONDS);
    }

    void shutdownRetries() {
        retryScheduler.shutdownNow();
    }
}
