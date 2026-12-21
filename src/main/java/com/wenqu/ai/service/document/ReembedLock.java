package com.wenqu.ai.service.document;

import com.wenqu.ai.util.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 全量重嵌入的分布式锁（Redis setIfAbsent + TTL）：按库重嵌与全量重嵌互斥。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ReembedLock {

    /** 锁 TTL：任务每批刷新续期；实例崩溃后最多 TTL 秒自愈（不再永久降级） */
    private static final long REEMBED_LOCK_TTL_SECONDS = 120;

    private final RedisUtil redisUtil;

    /** 抢占全量重嵌入分布式锁（setIfAbsent + TTL）；false=其它实例正在执行 */
    boolean acquire() {
        try {
            return redisUtil.setCacheObjectIfAbsent(
                    DocumentService.REEMBED_LOCK_KEY, "1", Duration.ofSeconds(REEMBED_LOCK_TTL_SECONDS));
        } catch (Exception e) {
            log.warn("[Reembed] 分布式锁不可用（Redis 异常），按单实例语义继续: {}", e.getMessage());
            return true;
        }
    }

    /** 批处理循环中续期锁（防长任务执行中被 TTL 误释放，崩溃后自然过期自愈） */
    void refresh() {
        try {
            redisUtil.expire(DocumentService.REEMBED_LOCK_KEY, Duration.ofSeconds(REEMBED_LOCK_TTL_SECONDS));
        } catch (Exception ignored) {
            // 续期失败不阻断任务本体
        }
    }

    /** 释放分布式锁（仅持有者调用） */
    void release() {
        try {
            redisUtil.deleteObject(DocumentService.REEMBED_LOCK_KEY);
        } catch (Exception ignored) {
        }
    }
}
