package com.wenqu.ai.service.auth;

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
 * 首次初始化管理员（/auth/initialize）的互斥锁。
 * <p>
 * 该端点「先查无已设密码用户、再插入管理员」不是原子动作：并发请求会各自通过检查、各自创建超管
 * （首个知道公网地址的人也可能抢先初始化）。锁由调用方在事务方法<b>外层</b>持有，保证覆盖
 * {@code initializeAdmin} 的事务提交；Redis 租约做跨副本互斥，带持有者令牌避免误删他人的锁。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminInitLock {

    private static final String KEY = "wenqu:auth:init-admin-lock";
    private static final Duration TTL = Duration.ofSeconds(30);
    private static final int WAIT_ATTEMPTS = 60;
    private static final long WAIT_MS = 50L;

    /** 只有持有者能释放 */
    private static final DefaultRedisScript<Long> RELEASE_OWNED = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final RedisUtil redisUtil;

    /** 抢占初始化锁；返回持有者令牌。抢不到或 Redis 不可用抛业务异常（fail-closed） */
    public String acquire() {
        String token = UUID.randomUUID().toString();
        for (int i = 0; i < WAIT_ATTEMPTS; i++) {
            try {
                if (redisUtil.setStringIfAbsent(KEY, token, TTL)) {
                    return token;
                }
            } catch (Exception e) {
                log.error("[AUTH] 初始化锁服务不可用: {}", e.getMessage());
                throw new BizException(503, "初始化锁服务不可用，请稍后重试");
            }
            sleep();
        }
        throw new BizException(409, "系统正在初始化，请稍后重试");
    }

    /** 释放自己持有的锁；失败交给 TTL 自愈 */
    public void release(String token) {
        if (token == null) {
            return;
        }
        try {
            redisUtil.execute(RELEASE_OWNED, List.of(KEY), token);
        } catch (Exception e) {
            log.warn("[AUTH] 初始化锁释放失败（交给 TTL）: {}", e.getMessage());
        }
    }

    private static void sleep() {
        try {
            Thread.sleep(WAIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(503, "等待初始化锁被中断，请重试");
        }
    }
}
