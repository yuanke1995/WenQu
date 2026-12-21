package com.wenqu.ai.service.user;

import com.wenqu.ai.config.UserContextInterceptor;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import com.wenqu.ai.service.session.ReplicaCoordination;

/**
 * 用户角色缓存与跨副本失效（从 {@link UserRoleService} 抽出）。
 *
 * <p>缓存：60s 进程内 TTL（与 {@code UserContextInterceptor} 用户档案缓存同口径），角色变更最迟
 * 60s 生效；本类所有写操作即时失效对应 uid。多副本写操作经 {@code ReplicaCoordination} 广播
 * 让其它副本当场失效对应 uid，广播失败不阻断写操作（TTL 兜底）。
 */
@Slf4j
final class UserRoleCacheInvalidator {

    private static final long TTL_MS = 60_000;

    /** 角色 TTL 缓存：uid → (roles, expireAt) */
    private record Cached(List<String> roles, long expireAt) {
    }

    private final ConcurrentHashMap<String, Cached> cache = new ConcurrentHashMap<>();
    private final ReplicaCoordination replicaCoordination;

    UserRoleCacheInvalidator(ReplicaCoordination replicaCoordination) {
        this.replicaCoordination = replicaCoordination;
    }

    /** 启动即订阅：别的副本改了某人的角色，本副本当场逐出该 uid（订阅失败只告警，退化为仅 TTL） */
    void listen() {
        try {
            replicaCoordination.listen(UserRoleService.CHANNEL_USER_ROLE_INVALIDATE, (payload, from) -> {
                String uid = payload == null ? null : payload.getString("uid");
                if (uid == null || uid.isBlank()){ return; }
                cache.remove(uid);
                log.debug("[USER-ROLE] 收到副本 {} 的角色失效广播 uid={}，本地缓存已逐出", from, uid);
            });
        } catch (Exception e) {
            log.warn("[USER-ROLE] 订阅跨副本角色失效广播失败（退化为仅 TTL 兜底）: {}", e.getMessage());
        }
    }

    /** 命中缓存直接返回；未命中/过期则经 loader 加载并回填。 */
    List<String> resolve(String uid, Supplier<List<String>> loader) {
        Cached c = cache.get(uid);
        if (c != null && c.expireAt() > System.currentTimeMillis()){ return c.roles(); }
        List<String> roles = loader.get();
        cache.put(uid, new Cached(roles, System.currentTimeMillis() + TTL_MS));
        return roles;
    }

    /** 本地逐出（不带广播）。 */
    void invalidate(String uid) {
        if (uid != null){ cache.remove(uid); }
    }

    /**
     * 角色写路径的统一收口：本地逐出 + 用户档案缓存顺手逐出 + 广播其它副本当场失效。
     * 广播失败只 debug（对方最迟 60s 由 TTL 兜底）。
     */
    void invalidateAndBroadcast(String uid) {
        invalidate(uid);
        if (uid == null || uid.isBlank()){ return; }
        try {
            UserContextInterceptor.evict(uid);
        } catch (Exception ignored) {
            // 档案缓存逐出失败不影响角色缓存正确性
        }
        try {
            replicaCoordination.broadcast(UserRoleService.CHANNEL_USER_ROLE_INVALIDATE, Map.of("uid", uid));
        } catch (Exception e) {
            log.debug("[USER-ROLE] 跨副本失效广播失败 uid={}（对方最迟 60s 由 TTL 兜底）: {}", uid, e.getMessage());
        }
    }

    /** 全量失效（角色表结构变化等少见场景） */
    void invalidateAll() {
        cache.clear();
    }
}
