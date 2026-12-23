package com.wenqu.ai.agent.chat;

import java.time.Duration;
import java.util.Collection;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;
import com.wenqu.ai.service.session.ReplicaCoordination;
import com.wenqu.ai.util.RedisUtil;
import lombok.extern.slf4j.Slf4j;

/**
 * 轮级互斥的存储实现：Redis 租约 + 启动清理遗留锁。
 *
 * <p>为什么 TTL 是 130 分钟：单轮上限 2 小时（7200s），锁必须活过最长一轮；
 * 进程崩溃/重启后不靠 TTL 等，启动时把上次进程遗留的锁清掉。
 *
 * <p><b>清理判据是「持有者副本还活着吗」，不是「是不是本副本」</b>：租约值是持有者的
 * {@code replicaId}，每次进程启动都会生成新的，所以单副本下「不是我」既可能是上一进程的残留、
 * 也可能是别的副本正在跑的轮。按前缀全删在多副本下会摘掉别人的轮锁（同一会话被两个副本同时跑），
 * 而只删本副本的又会让上一进程的残留白等 130 分钟 TTL。
 *
 * <p>可靠的判据是副本存活键：每个副本每 15 秒续租 {@code wenqu:replica:{id}}（30 秒 TTL），
 * 进程死掉后最多 30 秒消失。持有者租约还在 ⇒ 那台机器还活着，锁不能动；
 * 租约已消失 ⇒ 残留，清掉。两种部署形态共用同一条判据。
 */
@Slf4j
@Service
public class RedisTurnStateStore implements TurnStateStore {

    private static final String PREFIX = "wenqu:turn:in-flight:";
    private static final Duration TTL = Duration.ofMinutes(130);

    private final ReplicaCoordination coordination;
    private final RedisUtil redisUtil;

    public RedisTurnStateStore(ReplicaCoordination coordination,
                               RedisUtil redisUtil) {
        this.coordination = coordination;
        this.redisUtil = redisUtil;
    }

    @PostConstruct
    void clearStaleOnStartup() {
        try {
            Collection<String> keys = redisUtil.keys(PREFIX + "*");
            if (keys == null || keys.isEmpty()){ return; }
            int removed = 0;
            for (String key : keys) {
                String holder = redisUtil.getString(key);
                if (coordination.ownerAlive(holder)) {
                    continue;   // 持有者副本仍存活：这是正在跑的轮，不能动
                }
                // 值为空（刚过期）或持有者已消失（进程死过）：残留，清掉
                redisUtil.deleteObject(key);
                removed++;
            }
            log.warn("[TURN] 启动清理遗留轮锁 {} 个（{} 个持有者仍存活，保留）",
                    removed, keys.size() - removed);
        } catch (Exception e) {
            throw new IllegalStateException("启动清理遗留轮锁失败（Redis 不可用）", e);
        }
    }

    @Override
    public boolean tryAcquire(String sessionId) {
        String key = PREFIX + sessionId;
        if (coordination.acquireOrThrow(key, TTL)){ return true; }
        // 租约接管：锁的持有者是某个副本，持有者存活租约已消失即属失效锁，摘掉后重抢。
        // 启动清理与「旧进程刚死、租约未过期」之间有一个窗口，这里按同一判据在运行期接手。
        String holder = redisUtil.getString(key);
        if (coordination.ownerAlive(holder)){ return false; }
        redisUtil.deleteObject(key);
        return coordination.acquireOrThrow(key, TTL);
    }

    @Override
    public void release(String sessionId) {
        coordination.release(PREFIX + sessionId);
    }
}
