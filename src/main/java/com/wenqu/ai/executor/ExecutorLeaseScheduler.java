package com.wenqu.ai.executor;

import com.wenqu.ai.util.RedisUtil;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 执行器副本的生命周期定时任务：副本租约续期、结果回投泵、投递租约扫描。
 */
@Slf4j
final class ExecutorLeaseScheduler {

    private static final long REPLICA_TTL_MS = 20_000;
    private static final String REPLICA_KEY = "wenqu:executor:replica:";

    private final RedisUtil redisUtil;
    private final String replicaId;
    private volatile ScheduledExecutorService scheduler;

    ExecutorLeaseScheduler(RedisUtil redisUtil, String replicaId) {
        this.redisUtil = redisUtil;
        this.replicaId = replicaId;
    }

    void start(Runnable resultPump, Runnable deliveryReaper) {
        refreshReplicaLease();
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(3, r -> {
            Thread t = new Thread(r, "executor-redis-" + r.hashCode());
            t.setDaemon(true);
            return t;
        });
        pool.scheduleWithFixedDelay(this::refreshReplicaLease, 5, 5, TimeUnit.SECONDS);
        pool.scheduleWithFixedDelay(resultPump, 200, 200, TimeUnit.MILLISECONDS);
        pool.scheduleWithFixedDelay(deliveryReaper, 2, 2, TimeUnit.SECONDS);
        this.scheduler = pool;
    }

    void stop() {
        try {
            redisUtil.deleteObject(REPLICA_KEY + replicaId);
        } catch (Exception e) {
            log.warn("[EXECUTOR] 注销副本租约失败（交给 TTL）: {}", e.getMessage());
        }
        if (scheduler != null){ scheduler.shutdownNow(); }
    }

    private void refreshReplicaLease() {
        try {
            redisUtil.setString(REPLICA_KEY + replicaId, "1", Duration.ofMillis(REPLICA_TTL_MS));
        } catch (Exception e) {
            log.warn("[EXECUTOR] 副本租约续期失败: {}", e.getMessage());
        }
    }
}
