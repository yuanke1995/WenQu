package com.wenqu.ai.service.model;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.thread.ManagedPools;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPubSub;

/**
 * 模型注册中心的启动加载、事务后刷新与 Redis 多实例广播失效。
 *
 * <p>从 {@link ModelRegistryService} 拆出，缓存本体在 {@link ModelRegistryStore}。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ModelRegistrySync {

    private final ModelRegistryStore store;
    private final RedisUtil redisUtil;
    private final RedisProperties redisProperties;

    @PostConstruct
    public void init() {
        store.reload();
        startRedisSync();
        log.info("[Provider] 供应商注册中心加载完成: {} 个供应商, {} 个模型",
                store.providers().size(), store.models().size());
    }

    /**
     * 启动完成后的兜底重载：@PostConstruct 早于所有 ApplicationRunner，而 SchemaMigrator 要到
     * runner 阶段才补列/删列——首启带新列的版本时，上面那次 selectList 会撞 Unknown column 把快照
     * 留成空的。ApplicationReadyEvent 在所有 runner 之后触发，此时列已补齐，重读一遍即自愈。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void reloadAfterStartup() {
        store.reload();
        log.info("[Provider] 启动完成后重载注册中心: {} 个供应商, {} 个模型",
                store.providers().size(), store.models().size());
    }

    /** 外部服务直接写回供应商行后的刷新入口：重载缓存 + 广播其他实例。 */
    void refreshProviderCache() {
        reloadAndBroadcast();
    }

    /** 本地变更后：重载缓存 + 广播其他实例（Redis 异常不影响保存结果） */
    void changed() {
        // 事务未提交就刷新/广播 = 把旧数据当新数据装进缓存：本实例订阅自己那条广播后另开连接重读，
        // 读不到未提交的插入，快照会被打回保存前的样子。事务里改挂到提交之后。
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            reloadAndBroadcast();
                        }
                    });
            return;
        }
        reloadAndBroadcast();
    }

    private void reloadAndBroadcast() {
        store.reload();
        try {
            redisUtil.publish(ModelRegistryService.PROVIDER_CHANNEL, "changed");
        } catch (Exception e) {
            log.debug("[Provider] 变更广播失败: {}", e.getMessage());
        }
    }

    /** 多实例同步：daemon 线程订阅变更广播（模式同 ConfigService），Redis 不可用仅告警 */
    private void startRedisSync() {
        ManagedPools.single("provider-redis-sync", true).execute(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try (Jedis jedis = new Jedis(redisProperties.getHost(), redisProperties.getPort(), 5000)) {
                    if (redisProperties.getPassword() != null && !redisProperties.getPassword().isBlank()) {
                        jedis.auth(redisProperties.getPassword());
                    }
                    jedis.subscribe(new JedisPubSub() {
                        @Override
                        public void onMessage(String channel, String message) {
                            store.reload();
                        }
                    }, ModelRegistryService.PROVIDER_CHANNEL);
                } catch (Exception e) {
                    log.warn("[Provider] Redis 同步订阅中断，5s 后重连: {}", e.getMessage());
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
