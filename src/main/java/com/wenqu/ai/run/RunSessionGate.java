package com.wenqu.ai.run;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import jakarta.annotation.PostConstruct;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import com.wenqu.ai.service.session.ReplicaCoordination;
import com.wenqu.ai.util.RedisUtil;
import lombok.extern.slf4j.Slf4j;

/** 会话级短锁：只用于目标续跑/上下文压缩等需要与用户轮互斥的窄场景；Run 本身由 c_ai_run 唯一约束保证互斥。 */
@Slf4j
@Service
public class RunSessionGate {

    private static final String PREFIX = "wenqu:turn:in-flight:";
    private static final Duration TTL = Duration.ofMinutes(130);

    private static final DefaultRedisScript<Long> TAKEOVER = new DefaultRedisScript<>(
            "local v = redis.call('get', KEYS[1]) "
                    + "if v == false or v == ARGV[1] then "
                    + "  redis.call('set', KEYS[1], ARGV[2], 'PX', ARGV[3]) "
                    + "  return 1 "
                    + "end "
                    + "return 0",
            Long.class);

    private final ReplicaCoordination coordination;
    private final RedisUtil redisUtil;

    public RunSessionGate(ReplicaCoordination coordination, RedisUtil redisUtil) {
        this.coordination = coordination;
        this.redisUtil = redisUtil;
    }

    @PostConstruct
    void clearStaleOnStartup() {
        try {
            Collection<String> keys = redisUtil.scan(PREFIX + "*");
            if (keys == null || keys.isEmpty()) {
                return;
            }
            int removed = 0;
            for (String key : keys) {
                String holder = redisUtil.getString(key);
                if (coordination.ownerAlive(holder)) {
                    continue;
                }
                redisUtil.deleteObject(key);
                removed++;
            }
            if (removed > 0) {
                log.info("[TURN] 启动清理遗留轮锁 {} 个", removed);
            }
        } catch (Exception e) {
            throw new IllegalStateException("启动清理遗留轮锁失败（Redis 不可用）", e);
        }
    }

    public boolean tryAcquire(String sessionId) {
        String key = PREFIX + sessionId;
        if (coordination.acquireOrThrow(key, TTL)) {
            return true;
        }
        String holder = redisUtil.getString(key);
        if (coordination.ownerAlive(holder)) {
            return false;
        }
        Long ok = redisUtil.execute(TAKEOVER, List.of(key),
                holder == null ? "" : holder, coordination.replicaId(), String.valueOf(TTL.toMillis()));
        return ok != null && ok == 1L;
    }

    public void release(String sessionId) {
        coordination.release(PREFIX + sessionId);
    }

    /** 会话门当前是否被占用（含目标轮/压缩等非 Run 操作）。 */
    public boolean isHeld(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        try {
            String holder = redisUtil.getString(PREFIX + sessionId);
            return holder != null && !holder.isBlank();
        } catch (Exception e) {
            return false;
        }
    }
}
