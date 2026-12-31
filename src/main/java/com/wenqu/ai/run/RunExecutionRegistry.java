package com.wenqu.ai.run;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.engine.RunEventType;

/**
 * 进程内活跃 Run 执行上下文（不是业务真相源，业务状态在 c_ai_run）。
 * <p>只服务于「正在跑的这一轮」：停止信号、当前事件通道、父子待办信号与轮清理监听。
 * 进程重启/缓存淘汰即清空；正确性由数据库 Run/Command/Interaction 保证。
 */
public final class RunExecutionRegistry {

    /** 一次活跃执行的内存句柄。 */
    public static final class ActiveRun {
        private final String runId;
        private final String sessionId;
        private final String userId;
        private final RunChannel channel;
        private final AtomicBoolean stopRequested = new AtomicBoolean(false);

        ActiveRun(String runId, String sessionId, String userId, RunChannel channel) {
            this.runId = runId;
            this.sessionId = sessionId;
            this.userId = userId;
            this.channel = channel;
        }

        public String runId() {
            return runId;
        }

        public String userId() {
            return userId;
        }

        public RunChannel channel() {
            return channel;
        }

        public void requestStop() {
            stopRequested.set(true);
        }

        public boolean stopRequested() {
            return stopRequested.get();
        }
    }

    private static final Map<String, ActiveRun> BY_SESSION = new ConcurrentHashMap<>();
    private static final Map<String, String> CHILD_PENDING = new ConcurrentHashMap<>();
    private static final Map<String, CopyOnWriteArrayList<Runnable>> CLEAR_LISTENERS = new ConcurrentHashMap<>();

    private RunExecutionRegistry() {
    }

    public static ActiveRun register(String sessionId, String userId, String runId, RunChannel channel) {
        ActiveRun active = new ActiveRun(runId, sessionId, userId, channel);
        BY_SESSION.put(sessionId, active);
        return active;
    }

    public static void unregister(String sessionId, ActiveRun active) {
        if (sessionId == null || active == null) {
            return;
        }
        if (BY_SESSION.remove(sessionId, active)) {
            notifyCleared(sessionId);
        }
    }

    public static ActiveRun get(String sessionId) {
        return sessionId == null ? null : BY_SESSION.get(sessionId);
    }

    public static RunChannel channel(String sessionId) {
        ActiveRun a = get(sessionId);
        return a == null ? null : a.channel();
    }

    /** 引擎检查点用：该会话当前活跃执行是否已收到停止/失去 lease 信号。 */
    public static boolean stopRequested(String sessionId) {
        ActiveRun a = get(sessionId);
        return a != null && a.stopRequested();
    }

    public static void requestStop(String sessionId) {
        ActiveRun a = get(sessionId);
        if (a != null) {
            a.requestStop();
        }
    }

    public static void markChildPending(String childSessionId, String parentSessionId) {
        if (childSessionId != null && !childSessionId.isBlank()
                && parentSessionId != null && !parentSessionId.isBlank()) {
            CHILD_PENDING.put(childSessionId, parentSessionId);
        }
    }

    public static boolean hasChildPending(String parentSessionId) {
        return parentSessionId != null && !parentSessionId.isBlank()
                && CHILD_PENDING.containsValue(parentSessionId);
    }

    public static void childFinished(String childSessionId) {
        if (childSessionId != null) {
            CHILD_PENDING.remove(childSessionId);
        }
    }

    /** 子分支收尾（父会话唤醒由 Run 命令面后续接入）：至少清掉子挂起信号。 */
    public static void childFinished(String childSessionId, String parentSessionId, String userId) {
        childFinished(childSessionId);
    }

    /** 该 key 是否仍有活跃执行或子分支待办信号（子轮等待判据）。 */
    public static boolean has(String sessionKey) {
        if (sessionKey == null) {
            return false;
        }
        int split = sessionKey.indexOf('|');
        String sid = split >= 0 ? sessionKey.substring(split + 1) : sessionKey;
        return BY_SESSION.containsKey(sid) || CHILD_PENDING.containsKey(sid);
    }

    public static Runnable onCleared(String sessionId, Runnable cb) {
        if (sessionId == null || cb == null) {
            return () -> { };
        }
        CopyOnWriteArrayList<Runnable> list = CLEAR_LISTENERS.computeIfAbsent(sessionId,
                k -> new CopyOnWriteArrayList<>());
        list.add(cb);
        return () -> {
            list.remove(cb);
            if (list.isEmpty()) {
                CLEAR_LISTENERS.remove(sessionId, list);
            }
        };
    }

    private static void notifyCleared(String sessionId) {
        CopyOnWriteArrayList<Runnable> list = CLEAR_LISTENERS.remove(sessionId);
        if (list == null) {
            return;
        }
        for (Runnable cb : list) {
            try {
                cb.run();
            } catch (Exception ignored) {
                // 监听方异常不影响执行收尾
            }
        }
    }

    /** 测试/停机清理。 */
    public static void clear() {
        BY_SESSION.clear();
        CHILD_PENDING.clear();
        CLEAR_LISTENERS.clear();
    }

    /** 把工具/旁路事件写入当前活跃 Run 的事件通道；没有活跃执行返回 false。 */
    public static boolean emitToActive(String sessionId, String eventType, String payload) {
        ActiveRun active = get(sessionId);
        if (active == null) {
            return false;
        }
        RunEventType type = RunEventType.bySseName(eventType);
        if (type == null) {
            return false;
        }
        active.channel.emit(type, payload);
        return true;
    }

    /** 当前活跃执行数（指标/测试）。 */
    public static int activeCount() {
        return BY_SESSION.size();
    }

    /** 当前活跃会话集合（测试只读）。 */
    public static Set<String> activeSessions() {
        return Set.copyOf(BY_SESSION.keySet());
    }
}
