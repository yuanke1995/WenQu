package com.wenqu.ai.agentx;

import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Map;

/**
 * 会话实例生命周期：淘汰、关闭、配置失效标记、强制压缩与整用户/整会话清理。
 */
@Slf4j
class FrameworkSessionLifecycle {

    /** 常驻实例上限：超出的按最久未用关闭。框架实例带工作区与传输层，不能有上限地攒。 */
    private static final int MAX_HELD = 200;

    private final FrameworkSessionStore store;
    private final AgentxCluster cluster;
    private final TransientSessionState transientState;
    private final FrameworkCompaction compaction;

    FrameworkSessionLifecycle(FrameworkSessionStore store, AgentxCluster cluster,
                              TransientSessionState transientState) {
        this.store = store;
        this.cluster = cluster;
        this.transientState = transientState;
        this.compaction = new FrameworkCompaction(store::heldOrNull, this::requestCompact);
    }

    /**
     * 手动 /compact 在框架引擎下的落点：这一条会话下一次建实例时强制压缩。
     */
    Map<String, Object> compactNow(String userId, String sessionId, String instruction) {
        return compaction.compactNow(userId, sessionId, instruction);
    }

    /** 登记一次强制压缩并丢掉常驻实例（下一轮会带新配置重建；会话状态在 stateStore 里，不丢历史）。 */
    public void requestCompact(String userId, String sessionId, String instruction) {
        String key = (userId == null || userId.isBlank() ? "guest" : userId) + "|" + sessionId;
        transientState.putCompactRequest(key, instruction);
        FrameworkSessions.Held h = store.held.remove(key);
        if (h != null) {
            store.order.remove(key);
            cluster.releaseHeld(key);
            closeQuietly(key, h);
        }
        // 实例与槽位一起丢：下一轮会按新配置重建，槽位由 turnSlot(cmd) 现建
        store.turnSlots.remove(key);
    }

    /**
     * 取走并清掉这次强制压缩（一次请求只对应一次生效）。
     */
    public String takeCompactRequest(String sessionKey) {
        return transientState.takeCompactRequest(sessionKey);
    }

    /**
     * 标「下一次开轮重建」：配合 {@code takeCompactRequest} 的强制压缩用。
     */
    public void markRebuildAfterCompact(String sessionKey) {
        transientState.markRebuildAfterCompact(sessionKey);
    }

    public void markConfigStale(String uid) {
        if (uid == null || uid.isBlank()) {
            return;
        }
        String prefix = uid + "|";
        for (String key : store.held.keySet()) {
            if (key.startsWith(prefix)) {
                store.staleConfigKeys.add(key);
            }
        }
    }

    /**
     * 标「全部活跃会话下一轮重建」——用于**平台级**且只能在 build 期定的配置变化。
     */
    public void markAllConfigStale() {
        store.staleConfigKeys.addAll(store.held.keySet());
    }

    /**
     * 关掉某个用户的全部常驻实例（清空长期记忆/删除账号时用）。
     *
     * @return 关掉的实例数
     */
    public int evictUser(String uid) {
        if (uid == null || uid.isBlank()) {
            return 0;
        }
        String prefix = uid + "|";
        int closed = 0;
        for (String key : new ArrayList<>(store.held.keySet())) {
            if (!key.startsWith(prefix)) {
                continue;
            }
            FrameworkSessions.Held h = store.held.remove(key);
            cluster.releaseHeld(key);
            store.order.remove(key);
            store.stepBudgets.remove(key);
            store.repeatGuards.remove(key);
            store.chatModels.remove(key);
            store.frameworkToolGates.remove(key);
            store.turnSlots.remove(key);
            store.followers.remove(key);
            transientState.clear(key);
            store.staleConfigKeys.remove(key);
            if (h != null) {
                closeQuietly(key, h);
                closed++;
            }
        }
        return closed;
    }

    /**
     * 丢掉某会话的常驻实例，让下一轮按最新配置重建（会话状态在 stateStore，历史不丢）。
     */
    public void evictSession(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        String key = (userId == null || userId.isBlank() ? "guest" : userId) + "|" + sessionId;
        FrameworkSessions.Held h = store.held.remove(key);
        if (h != null) {
            store.order.remove(key);
            cluster.releaseHeld(key);
            closeQuietly(key, h);
        }
        store.turnSlots.remove(key);
    }

    void touch(String key) {
        store.order.remove(key);
        store.order.addLast(key);
    }

    void evictOverflow() {
        while (store.order.size() > MAX_HELD) {
            String oldest = store.order.pollFirst();
            FrameworkSessions.Held h = oldest == null ? null : store.held.remove(oldest);
            if (h != null) {
                cluster.releaseHeld(oldest);
                closeQuietly(oldest, h);
            }
        }
        // 槽位不跟着实例立刻删：工具闭包捕获的是它，删了之后这条会话下一轮会拿到一个新槽位，
        // 已建好的工具却还指着旧的那个（又变回「工具写上一轮」）。只在高水位时清理<b>没有实例、
        // 也没有在跑</b>的槽位，避免长跑进程里按会话无限增长。
        if (store.turnSlots.size() > MAX_HELD * 4) {
            store.turnSlots.entrySet().removeIf(e ->
                    !store.held.containsKey(e.getKey()) && !e.getValue().active());
        }
    }

    void closeQuietly(String key, FrameworkSessions.Held h) {
        store.sandboxAttached.remove(key);
        try {
            h.session().close();
        } catch (Exception e) {
            log.warn("[agentx] 关闭会话失败 {}: {}", key, e.toString());
        }
        try {
            h.agent().close();
        } catch (Exception e) {
            log.warn("[agentx] 关闭框架实例失败 {}: {}", key, e.toString());
        }
    }
}
