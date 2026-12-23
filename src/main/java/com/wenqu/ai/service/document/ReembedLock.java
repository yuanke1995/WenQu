package com.wenqu.ai.service.document;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import com.wenqu.ai.util.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 全量重嵌入的分布式锁（Redis SET NX PX + 持有者令牌）：按库重嵌与全量重嵌互斥。
 * <p>续期与释放都先用 Lua 比对持有者令牌，锁过期被别的实例接手后本实例不会误删/误续别人的锁。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ReembedLock {

    /** 锁 TTL：任务每批刷新续期；实例崩溃后最多 TTL 秒自愈（不再永久降级） */
    private static final long REEMBED_LOCK_TTL_SECONDS = 120;

    /** 只有持有者能续期 */
    private static final DefaultRedisScript<Long> RENEW = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2])"
                    + " else return 0 end",
            Long.class);
    /** 只有持有者能释放（避免误删别人的锁） */
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final RedisUtil redisUtil;

    /**
     * 抢占全量重嵌入分布式锁（SET NX + TTL）。
     *
     * @return 成功时返回持有者令牌；null=其它实例正在执行，或 Redis 不可用（按未抢到处理）
     */
    String acquire() {
        String token = UUID.randomUUID().toString();
        try {
            if (redisUtil.setStringIfAbsent(DocumentService.REEMBED_LOCK_KEY, token,
                    Duration.ofSeconds(REEMBED_LOCK_TTL_SECONDS))) {
                return token;
            }
            return null;
        } catch (Exception e) {
            log.warn("[Reembed] 分布式锁不可用（Redis 异常），按未抢到处理: {}", e.getMessage());
            return null;
        }
    }

    /** 批处理循环中续期锁（只续自己的那一份；锁已被接管则返回 false） */
    boolean refresh(String token) {
        if (token == null) {
            return false;
        }
        try {
            Long ok = redisUtil.execute(RENEW, List.of(DocumentService.REEMBED_LOCK_KEY),
                    token, String.valueOf(Duration.ofSeconds(REEMBED_LOCK_TTL_SECONDS).toMillis()));
            return ok != null && ok == 1L;
        } catch (Exception e) {
            // 续期失败不阻断任务本体
            log.debug("[Reembed] 锁续期失败: {}", e.getMessage());
            return false;
        }
    }

    /** 释放分布式锁（只释放自己持有的那一份） */
    void release(String token) {
        if (token == null) {
            return;
        }
        try {
            redisUtil.execute(RELEASE, List.of(DocumentService.REEMBED_LOCK_KEY), token);
        } catch (Exception e) {
            log.debug("[Reembed] 锁释放失败（交给 TTL）: {}", e.getMessage());
        }
    }
}
