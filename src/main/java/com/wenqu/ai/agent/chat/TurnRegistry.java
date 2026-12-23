package com.wenqu.ai.agent.chat;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 在跑轮次的两张登记表（单持有者）。
 * <p>表本身是 private 的：外面只能经下面这些方法进出，不会有类绕过方法名往「这一轮」的状态上伸手
 * ——避免跨类共享可变口袋。表随进程生死（重启即清空），不落库。
 * <p>两张表的键各不相同，因为它们的生命周期不同：
 * <ul>
 *   <li>{@link #handle(String) 会话→身份把手}：比一切都早（抢到轮级互斥就建），全程归因用——
 *       计划卡、子智能体编排、检索统计这些事件都早于任何流式结构，只靠它才挂得上同一个 turnId；</li>
 *   <li>{@link #deadline(SseEmitter) 通道→耗时台账}：与那条通道同生命周期，人在回路等待靠它扣除。</li>
 * </ul>
 * <p>会话的流状态由 AgentScope 自己的会话状态持有，问渠侧不另存一份，故这里只需这两张登记表。
 *
 * @author yuanke
 */
public final class TurnRegistry {

    private TurnRegistry() {
    }

    private static final ConcurrentMap<String, TurnHandle> HANDLES = new ConcurrentHashMap<>();
    private static final ConcurrentMap<SseEmitter, TurnDeadline> DEADLINES = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, Object> WAITERS = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, CopyOnWriteArrayList<Runnable>> TURN_CLEAR_LISTENERS =
            new ConcurrentHashMap<>();

    // ==================== 会话 → 本轮身份把手 ====================

    public static TurnHandle handle(String sessionId) {
        return sessionId == null ? null : HANDLES.get(sessionId);
    }

    public static void registerHandle(String sessionId, TurnHandle h) {
        HANDLES.put(sessionId, h);
    }

    public static void unregisterHandle(String sessionId, TurnHandle h) {
        if (HANDLES.remove(sessionId, h)) {
            notifyTurnCleared(sessionId);
        }
    }

    /** 无条件摘（流水线 finally 那一条路：把手归本轮所有，摘掉就是它结束了） */
    public static void removeHandle(String sessionId) {
        HANDLES.remove(sessionId);
        notifyTurnCleared(sessionId);
    }

    /** 订阅「该会话活轮结束」通知（用于补唤醒等需要等轮收尾再行动的路径）；返回取消句柄。 */
    public static Runnable onTurnCleared(String sessionId, Runnable cb) {
        if (sessionId == null || cb == null){ return () -> { }; }
        CopyOnWriteArrayList<Runnable> list = TURN_CLEAR_LISTENERS.computeIfAbsent(sessionId,
                k -> new CopyOnWriteArrayList<>());
        list.add(cb);
        return () -> {
            list.remove(cb);
            if (list.isEmpty()){ TURN_CLEAR_LISTENERS.remove(sessionId, list); }
        };
    }

    private static void notifyTurnCleared(String sessionId) {
        CopyOnWriteArrayList<Runnable> list = TURN_CLEAR_LISTENERS.remove(sessionId);
        if (list == null){ return; }
        for (Runnable cb : list) {
            try {
                cb.run();
            } catch (Exception ignored) {
                // 监听方异常不影响轮收尾
            }
        }
    }

    /**
     * 会话轮锁让位等待：反复尝试 tryAcquire，抢不到就在会话监视器上等释放方唤醒（不再定时自旋），
     * 超时如实返回 false。
     */
    public static boolean awaitAcquire(String sessionId, long timeoutMs, BooleanSupplier tryAcquire) {
        Object monitor = WAITERS.computeIfAbsent(sessionId, k -> new Object());
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        try {
            synchronized (monitor) {
                while (true) {
                    if (tryAcquire.getAsBoolean()){ return true; }
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0L){ return false; }
                    try {
                        monitor.wait(remain);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
        } finally {
            WAITERS.remove(sessionId, monitor);
        }
    }

    /** 一轮放开轮锁时唤醒同会话的让位等待方。 */
    public static void wakeWaiters(String sessionId) {
        Object w = WAITERS.get(sessionId);
        if (w != null) {
            synchronized (w) {
                w.notifyAll();
            }
        }
    }

    // ==================== 通道 → 整轮耗时台账 ====================

    public static TurnDeadline deadline(SseEmitter emitter) {
        return emitter == null ? null : DEADLINES.get(emitter);
    }

    public static void registerDeadline(SseEmitter emitter, TurnDeadline d) {
        DEADLINES.put(emitter, d);
    }

    /** 结束本轮台账：停看门狗并放掉 emitter 引用（终态/断连/收集型通道共用） */
    public static void stopDeadline(SseEmitter emitter) {
        TurnDeadline d = DEADLINES.remove(emitter);
        if (d != null && d.watchdog != null) {
            d.watchdog.cancel(false);
        }
    }

    /**
     * 人在回路等待开始/结束（提问卡与工具审批的阻塞窗口）：这段墙钟不计入整轮机器预算。
     * 未登记台账的通道（收集型）直接忽略。
     */
    public static void beginHumanWait(SseEmitter emitter) {
        TurnDeadline d = DEADLINES.get(emitter);
        if (d != null){ d.beginWait(); }
    }

    public static void endHumanWait(SseEmitter emitter) {
        TurnDeadline d = DEADLINES.get(emitter);
        if (d != null){ d.endWait(); }
    }
}
