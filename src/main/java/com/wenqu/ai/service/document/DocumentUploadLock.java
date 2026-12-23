package com.wenqu.ai.service.document;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.util.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 同名文档上传锁（Redis 令牌 + 有限等待）：避免并发上传同一文件名时双方都判定"无可复用"而产生重复文档。
 * 跨实例互斥由 Redis 租约承担；租约带持有者令牌，释放时比对，避免误删别人的锁。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocumentUploadLock {

    private static final String PREFIX = "wenqu:doc:upload-lock:";
    private static final Duration TTL = Duration.ofSeconds(120);
    private static final int WAIT_ATTEMPTS = 100;
    private static final long WAIT_MS = 100L;

    /** 只有持有者能释放 */
    private static final DefaultRedisScript<Long> RELEASE_OWNED = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final RedisUtil redisUtil;

    /** 一次成功抢占的租约。 */
    public record Lease(String key, String token) {
    }

    /** 抢占同名上传锁（Redis SET NX + 有限等待）；抢不到抛 429/503 类业务异常。 */
    public Lease acquire(String fileName) {
        String lockKey = PREFIX + fileName;
        String token = UUID.randomUUID().toString();
        for (int i = 0; i < WAIT_ATTEMPTS; i++) {
            try {
                if (redisUtil.setStringIfAbsent(lockKey, token, TTL)) {
                    return new Lease(lockKey, token);
                }
            } catch (Exception e) {
                log.error("[UPLOAD] 同名上传锁不可用: file={} {}", fileName, e.getMessage());
                throw new BizException(503, "文档上传锁服务不可用，请稍后重试");
            }
            try {
                Thread.sleep(WAIT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BizException(503, "等待同名文档上传锁被中断，请重试");
            }
        }
        throw new BizException("同名文档正在上传中，请稍后重试");
    }

    public void release(Lease lease) {
        if (lease == null) {
            return;
        }
        try {
            redisUtil.execute(RELEASE_OWNED, List.of(lease.key()), lease.token());
        } catch (Exception e) {
            log.warn("[UPLOAD] 同名上传锁释放失败（交给 TTL）: {}", e.getMessage());
        }
    }
}
