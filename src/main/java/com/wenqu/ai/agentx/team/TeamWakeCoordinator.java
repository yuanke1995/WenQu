package com.wenqu.ai.agentx.team;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.chat.TurnRegistry;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserIdentityService;
import com.wenqu.ai.thread.ManagedPools;
import lombok.extern.slf4j.Slf4j;

/**
 * 团队收件箱的唯一唤醒调度器（对标 DSH 轮收尾 {@code if (!inbox.hasPending) return false}
 * 与 ZCode「活轮 drain / 空闲唤醒互斥」）。
 *
 * <p>规则就一条：<b>队列里还有没被消费的项、且会话空闲，才起且只起一轮</b>。
 * <ul>
 *   <li>活轮在跑：什么都不做，消息留在 inbox 由 {@code InboxMiddleware} 下一步 drain；挂一次性
 *       轮收尾监听再检查余量。</li>
 *   <li>空闲且 inbox 非空：经共享轮锁（{@code tryTeamWake}）单飞起一轮；抢不到锁（别处/别副本在跑）
 *       如实放弃，队列不动。</li>
 *   <li>轮收尾：再 reconcile 一次——被本轮 drain 过的项已不在队列里，自然结束；只有晚于最后一次
 *       reasoning 才到的项会补一轮。</li>
 *   <li>连续两轮没消费任何项（装配失败/下游故障）暂停自动唤醒，等下一次投递或恢复动作再触发，
 *       避免死循环。</li>
 *   <li>挂起（SUSPENDED）/团队关闭不唤醒，消息原地保留，恢复后补起。</li>
 * </ul>
 */
@Slf4j
@Component
public class TeamWakeCoordinator {

    private static final int MAX_NO_PROGRESS = 2;

    private final TeamInboxLedger ledger;
    private final SessionService sessionService;
    private final ChatRunRuntime runtime;
    private final TeamWakeService wakeService;
    private final UserIdentityService userIdentityService;

    /** 成员轮专用有界池（核心 4、峰值 16、队列 256）；队列满直接丢弃并记 warn（消息仍在收件箱）。 */
    private final ThreadPoolExecutor executor;
    /** 同时在跑的唤醒数量上限：与池峰值一致，超出的直接放弃（消息不丢，只少一次自动唤醒）。 */
    private final Semaphore inFlight = new Semaphore(16);
    /** 已受理、尚未跑完的会话（占坑防并发重复起轮：共享轮锁登记前有窗口）。 */
    private final Set<String> waking = ConcurrentHashMap.newKeySet();
    /** 正在等轮收尾的会话（避免重复挂监听）。 */
    private final Set<String> watching = ConcurrentHashMap.newKeySet();
    /** 连续「起了轮却一项都没消费」的次数（防止故障时热循环）。 */
    private final Map<String, Integer> noProgress = new ConcurrentHashMap<>();

    public TeamWakeCoordinator(TeamInboxLedger ledger, SessionService sessionService, ChatRunRuntime runtime,
                               TeamWakeService wakeService, UserIdentityService userIdentityService) {
        this.ledger = ledger;
        this.sessionService = sessionService;
        this.runtime = runtime;
        this.wakeService = wakeService;
        this.userIdentityService = userIdentityService;
        AtomicInteger n = new AtomicInteger();
        this.executor = ManagedPools.register("team-wake",
                new ThreadPoolExecutor(4, 16, 60L, TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<>(256),
                        r -> {
                            Thread t = new Thread(r, "team-wake-" + n.incrementAndGet());
                            t.setDaemon(true);
                            return t;
                        },
                        (r, pool) -> log.warn("[TEAM-INBOX] 唤醒队列已满，放弃一次自动唤醒（消息仍在收件箱）")));
    }

    /** 框架唤醒桥回调（兼容旧 MessageBus.WakeupHandler 签名）。 */
    public void onWakeup(String uid, String sessionId, String agentId) {
        reconcile(uid, sessionId, "wakeup");
    }

    /** 新项已落库写 inbox：清掉连续无进展暂停并尝试调度。 */
    public void onDeliver(String uid, String sessionId) {
        if (sessionId != null) { noProgress.remove(sessionId); }
        reconcile(uid, sessionId, "deliver");
    }

    /** 成员/团队恢复（取消 STOPPED/SUSPENDED、重开团队开关）：清暂停并补起。 */
    public void onResumed(String uid, String sessionId) {
        if (sessionId != null) { noProgress.remove(sessionId); }
        reconcile(uid, sessionId, "resumed");
    }

    /**
     * 唯一调度判定：会话空闲 + 收件箱非空 → 起且只起一轮；其余情况不动队列。
     */
    public void reconcile(String uid, String sessionId, String reason) {
        if (sessionId == null || sessionId.isBlank()){ return; }
        Session s = lookup(uid, sessionId);
        if (s == null){ return; }
        String effectiveUid = (uid == null || uid.isBlank()) && s.getUserId() != null ? s.getUserId() : uid;
        if (!wakeable(s, reason)){ return; }
        if (runtime.turnIdOf(sessionId) != null) {
            watchTurnEnd(effectiveUid, sessionId);
            return;
        }
        if (!ledger.hasPending(sessionId)){ return; }
        if (noProgress.getOrDefault(sessionId, 0) >= MAX_NO_PROGRESS) {
            log.debug("[TEAM-INBOX] 连续无进展已暂停自动唤醒 session={}", sessionId);
            return;
        }
        if (!waking.add(sessionId)){ return; }
        int appliedBefore = safeApplied(sessionId);
        submit(effectiveUid, sessionId, appliedBefore);
    }

    private void submit(String uid, String sessionId, int appliedBefore) {
        try {
            executor.execute(() -> runWake(uid, sessionId, appliedBefore));
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            waking.remove(sessionId);
            log.warn("[TEAM-INBOX] 唤醒被拒绝 session={}: {}", sessionId, rejected.toString());
        }
    }

    private void runWake(String uid, String sessionId, int appliedBefore) {
        boolean accepted = false;
        try {
            if (!inFlight.tryAcquire()) {
                log.warn("[TEAM-INBOX] 同时唤醒的成员已达上限，放弃一次自动唤醒（消息仍在收件箱）session={}", sessionId);
                return;
            }
            try {
                accepted = wakeService.execute(uid, sessionId);
            } finally {
                inFlight.release();
            }
        } catch (Exception e) {
            log.warn("[TEAM-INBOX] 唤醒异常 session={}: {}", sessionId, e.toString());
        } finally {
            waking.remove(sessionId);
            if (accepted) { afterTurn(uid, sessionId, appliedBefore); }
        }
    }

    /** 轮收尾看余量：队列已空就结束；有剩余且本轮消费过 → 补一轮；连续未消费 → 记错误并暂停。 */
    private void afterTurn(String uid, String sessionId, int appliedBefore) {
        try {
            if (!ledger.hasPending(sessionId)) {
                noProgress.remove(sessionId);
                return;
            }
            boolean progressed = ledger.countApplied(sessionId) > appliedBefore;
            if (progressed) {
                noProgress.remove(sessionId);
                reconcile(uid, sessionId, "turn-finished");
                return;
            }
            int streak = noProgress.merge(sessionId, 1, Integer::sum);
            ledger.noteWakeError(sessionId, "上一轮未消费收件箱项（连续 " + streak + " 次）");
            if (streak < MAX_NO_PROGRESS) {
                reconcile(uid, sessionId, "turn-finished");
            } else {
                log.warn("[TEAM-INBOX] 连续 {} 轮未消费收件箱项，暂停自动唤醒 session={}", streak, sessionId);
            }
        } catch (Exception e) {
            log.warn("[TEAM-INBOX] 轮收尾复查失败 session={}: {}", sessionId, e.toString());
        }
    }

    /** 活轮在跑：挂一次性轮收尾监听（轮结束再 reconcile）；已挂过则不重复挂。 */
    private void watchTurnEnd(String uid, String sessionId) {
        if (!watching.add(sessionId)){ return; }
        Runnable[] unsub = new Runnable[1];
        unsub[0] = TurnRegistry.onTurnCleared(sessionId, () -> {
            watching.remove(sessionId);
            reconcile(uid, sessionId, "turn-cleared");
        });
        // 竞态兜底：注册监听的一瞬间上一轮刚好收尾，通知可能已错过
        if (runtime.turnIdOf(sessionId) == null) {
            Runnable u = unsub[0];
            if (u != null) {
                u.run();
            }
            if (watching.remove(sessionId)) {
                reconcile(uid, sessionId, "turn-cleared");
            }
        }
    }

    private Session lookup(String uid, String sessionId) {
        try {
            if (uid != null && !uid.isBlank()) {
                return userIdentityService.asUser(uid, () -> sessionService.sessionById(sessionId));
            }
            return sessionService.sessionById(sessionId);
        } catch (Exception e) {
            log.warn("[TEAM-INBOX] 读取会话失败 session={}: {}", sessionId, e.toString());
            return null;
        }
    }

    private boolean wakeable(Session s, String reason) {
        if (SessionService.KIND_TEAM.equals(s.getKind())) {
            String state = s.getMemberState();
            if ("SUSPENDED".equals(state)){ return false; }
            String root = s.getRootSessionId();
            if (root == null || root.isBlank() || !sessionService.isTeamEnabled(root)){ return false; }
            if ("STOPPED".equals(state)) {
                // 显式叫停后只允许「新投递 / 框架事件 / 恢复」重新唤醒；收尾补轮不再自动叫起
                return "deliver".equals(reason) || "wakeup".equals(reason) || "resumed".equals(reason);
            }
            return true;
        }
        return sessionService.isTeamEnabled(s.getId());
    }

    private int safeApplied(String sessionId) {
        try {
            return ledger.countApplied(sessionId);
        } catch (Exception e) {
            return 0;
        }
    }
}
