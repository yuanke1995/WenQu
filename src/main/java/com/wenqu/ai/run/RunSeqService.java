package com.wenqu.ai.run;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import lombok.RequiredArgsConstructor;

/** 每 Run 统一事件序号（结构事件与 token 共用）：Redis 单调递增，DB next_seq 作丢失后的下界。 */
@Service
@RequiredArgsConstructor
public class RunSeqService {

    private static final Duration TTL = Duration.ofDays(2);

    private final StringRedisTemplate redis;

    public long next(String runId, long floor) {
        String key = "run:seq:" + runId;
        try {
            Long cur = getLong(key);
            if (cur == null) {
                redis.opsForValue().setIfAbsent(key, String.valueOf(floor));
            }
            Long next = redis.opsForValue().increment(key);
            if (next == null) {
                return floor + 1L;
            }
            if (next <= floor) {
                redis.opsForValue().set(key, String.valueOf(floor));
                next = redis.opsForValue().increment(key);
            }
            redis.expire(key, TTL);
            return next == null ? floor + 1L : next;
        } catch (RuntimeException e) {
            return floor + 1L;
        }
    }

    private Long getLong(String key) {
        String v = redis.opsForValue().get(key);
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
