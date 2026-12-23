package com.wenqu.ai.service.config;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.thread.ManagedPools;
import lombok.extern.slf4j.Slf4j;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPubSub;

/**
 * 配置变更的本地监听与 Redis 多实例广播/订阅。
 *
 * <p>从 {@link ConfigService} 拆出，保存路径只负责值变更，同步通道在这里收口。</p>
 */
@Slf4j
class ConfigRedisSync {

    private final RedisUtil redisUtil;
    private final RedisProperties redisProperties;

    /** 配置变更监听：只在值真的变了时通知 */
    private final List<Consumer<Set<String>>> changeListeners = new CopyOnWriteArrayList<>();

    ConfigRedisSync(RedisUtil redisUtil, RedisProperties redisProperties) {
        this.redisUtil = redisUtil;
        this.redisProperties = redisProperties;
    }

    /** 注册配置变更监听（只在值真的变化时回调；回调异常只告警，不影响保存）。 */
    void addListener(Consumer<Set<String>> listener) {
        if (listener != null){ changeListeners.add(listener); }
    }

    void notifyChanged(Set<String> changed) {
        if (changed == null || changed.isEmpty()){ return; }
        for (Consumer<Set<String>> listener : changeListeners) {
            try {
                listener.accept(changed);
            } catch (Exception e) {
                log.warn("[Config] 配置变更监听失败 {}: {}", changed, e.getMessage());
            }
        }
    }

    /** 本地保存后广播（其他实例订阅刷新；Redis 异常不影响保存结果） */
    void publish() {
        try {
            redisUtil.publish(ConfigService.CONFIG_CHANNEL, "changed");
        } catch (Exception e) {
            log.debug("[Config] 配置变更广播失败: {}", e.getMessage());
        }
    }

    /**
     * 多实例配置同步：daemon 线程订阅 Redis channel，任意实例保存配置后广播，
     * 本实例收到即全量重载缓存（保存即生效跨实例成立）。Redis 不可用时仅告警不影响启动。
     * 订阅线程是永久阻塞的事件监听（不适合进线程池）；周期兜底 reload
     * （订阅断线期间错过的变更由轮询补齐，每 5 分钟）已移至 schedule 包 ScheduleCenter。
     */
    void start(Runnable reloadAction) {
        ManagedPools.single("config-redis-sync", true).execute(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try (Jedis jedis = new Jedis(redisProperties.getHost(), redisProperties.getPort(), 5000)) {
                    if (redisProperties.getPassword() != null && !redisProperties.getPassword().isBlank()) {
                        jedis.auth(redisProperties.getPassword());
                    }
                    jedis.subscribe(new JedisPubSub() {
                        @Override
                        public void onMessage(String channel, String message) {
                            reloadAction.run();
                            log.info("[Config] 收到配置变更广播，已刷新缓存");
                        }
                    }, ConfigService.CONFIG_CHANNEL);
                } catch (Exception e) {
                    log.warn("[Config] Redis 配置同步订阅中断，5s 后重连: {}", e.getMessage());
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        });
    }
}
