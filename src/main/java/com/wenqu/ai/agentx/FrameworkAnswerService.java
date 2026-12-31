package com.wenqu.ai.agentx;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import com.wenqu.ai.agent.hitl.HitlCardStore;
import com.wenqu.ai.agent.hitl.HitlDelivery;
import io.agentscope.harness.agent.session.AgentSession;
import io.agentscope.harness.agent.session.SessionAnswer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架待办答复：确认卡/提问卡/计划卡、同工具批量放行、跨副本转投与重启接回。
 *
 * <p>本类的返回值是闭合的 {@link HitlDelivery}：DELIVERED=已送进框架并接续；BUSY=会话仍忙或
 * 跨副本持有者未确认（卡片仍有效可重试）；NOT_FOUND=框架里没有这张待办（交裁决服务收口孤儿行）。
 */
@Slf4j
@RequiredArgsConstructor
class FrameworkAnswerService {

    private final FrameworkSessionStore store;
    private final HitlCardStore cards;
    private final AgentxCluster cluster;
    private final SessionToolGrants sessionToolGrants;
    private final FrameworkPendingService pendingService;
    private final FrameworkSessionFeatures features;

    private volatile FrameworkSessions.ResumeHandler resumeHandler;

    /** 持有者侧执行方：答复在别的副本点下来时，由<b>持有实例的这个进程</b>照本地路径跑一遍 */
    void bindClusterAnswers() {
        cluster.bindAnswer("approval", req -> respondLocal(req.getString("requestId"),
                Boolean.TRUE.equals(req.getBoolean("approved")), req.getString("reason"),
                "session".equals(req.getString("scope"))) == HitlDelivery.DELIVERED);
        cluster.bindAnswer("ask", req -> respondAskLocal(req.getString("requestId"),
                req.getString("answer")) == HitlDelivery.DELIVERED);
        cluster.bindAnswer("plan", req -> respondPlanLocal(req.getString("requestId"),
                Boolean.TRUE.equals(req.getBoolean("approved")), req.getString("reason"),
                req.getString("outcome")) == HitlDelivery.DELIVERED);
    }

    void bindResume(FrameworkSessions.ResumeHandler handler) {
        this.resumeHandler = handler;
    }

    /**
     * 请引擎替一条没人跟的轮补上跟随者（启动/周期扫描用，见 {@code OrphanTurnRunner}）。
     */
    public void requestFollow(String sessionId, String userId, String turnId, boolean recover, String guestUid) {
        FrameworkSessions.ResumeHandler h = resumeHandler;
        if (h == null || turnId == null) {
            return;
        }
        h.follow(sessionId, userId, turnId, recover, guestUid);
    }

    AgentSession.Task resume(String requestId, String kind, boolean approved, String reason, String answer) {
        FrameworkSessions.ResumeHandler h = resumeHandler;
        if (h == null || requestId == null) {
            return null;
        }
        var row = cards.findApproval(requestId);
        if (row == null) {
            return null;
        }
        AgentSession.Task task = h.resume(new FrameworkSessions.ResumeReq(row.getSessionId(), row.getUserId(),
                row.getTurnId(), requestId, kind, approved, reason, answer, null));
        if (task == null) {
            return null;
        }
        // 接回来之后这条待办又回到「进程内有主」的状态：归属、终态都在这一处落，三条通道不各写一遍
        store.pendingOwner.put(requestId, (row.getUserId() == null || row.getUserId().isBlank()
                ? "guest" : row.getUserId()) + "|" + row.getSessionId());
        cards.transition(requestId, "PENDING", "ask".equals(kind) ? "ANSWERED"
                : (approved ? "APPROVED" : "REJECTED"), answer != null ? answer : reason);
        log.info("[agentx] 重启后接回待办 {}（{}）：已重新起一轮续跑 session={}",
                requestId, kind, row.getSessionId());
        return task;
    }

    /**
     * 答复之后把这一轮接起来：挂起中的轮走进程内快路径（复用上下文/原通道），
     * 没有挂起上下文的（重启/被淘汰/跨副本）走冷路径补起一个跟随者。
     * <p>调用方在答复前已占用会话轮锁（{@link LockState#OWNED}），锁的所有权随接管方延续。
     */
    private void wakeOrFollow(String requestId, AgentSession.Task task, LockState lock) {
        FrameworkSessions.ResumeHandler h = resumeHandler;
        var row = cards.findApproval(requestId);
        if (row == null) {
            return;
        }
        String sessionId = row.getSessionId();
        String sessionKey = sessionKeyOf(row.getSessionId(), row.getUserId());
        if (store.followers.containsKey(sessionKey)) {
            // 本副本还有活着的跟随循环（刚答复的那一瞬间），它会继续跟到收尾并释放锁
            return;
        }
        if (h == null) {
            releaseIfOwned(lock, sessionId);
            return;
        }
        // 该不该起、能不能起（同一条会话不许两个循环对着跟）由引擎那侧的原子占坑决定，这里只负责问一声
        if (lock == LockState.OWNED) {
            h.followAfterAnswer(sessionId, row.getUserId(), row.getTurnId());
        } else {
            h.follow(sessionId, row.getUserId(), row.getTurnId(), false, null);
        }
    }

    /** 答复前的会话互斥检查：本副本已有活循环时沿用其轮锁，否则自己抢；抢不到如实 BUSY。 */
    private LockState acquireAnswerLock(String sessionId, String userId) {
        String sessionKey = sessionKeyOf(sessionId, userId);
        return store.followers.containsKey(sessionKey) ? LockState.ACTIVE : LockState.OWNED;
    }

    private void releaseIfOwned(LockState lock, String sessionId) {
        // 会话互斥已交给 c_ai_run 唯一约束与 Run 内核，旧答复路径不再持有独立轮锁
    }

    private enum LockState {
        OWNED,
        ACTIVE,
        BUSY
    }

    private static String sessionKeyOf(String sessionId, String userId) {
        return (userId == null || userId.isBlank() ? "guest" : userId) + "|" + sessionId;
    }

    /**
     * 答复一张确认卡：本副本持有实例就本地执行，别的副本持有就转投过去。
     *
     * @param scope {@code "session"} = 本次会话都允许（同一工具后续不再弹卡）；空/null = 只批这一步
     * @return 闭合投递结果（DELIVERED / BUSY / NOT_FOUND）
     */
    public HitlDelivery respond(String approvalId, boolean approved, String reason, String scope) {
        HitlDelivery routed = routeAnswerElsewhere(
                new AnswerRoute(approvalId, "approval", approved, reason, null, null, scope));
        if (routed != null) {
            return routed;
        }
        return respondLocal(approvalId, approved, reason, "session".equals(scope));
    }

    /**
     * 「本次会话都允许」之后，把同一根会话下同一把工具<b>已经挂着</b>的其它卡一并批准。
     *
     * @return 成功一并批准的审批号（前端据此把这些卡一起收掉）
     */
    public List<String> resolveSiblingsAfterSessionGrant(String approvalId) {
        var row = cards.findApproval(approvalId);
        if (row == null) {
            return List.of();
        }
        String root = sessionToolGrants.rootSessionIdForApproval(row);
        var others = cards.pendingSameToolUnderRoot(root, row.getToolName(), row.getUserId(), approvalId);
        if (others.isEmpty()) {
            return List.of();
        }
        List<String> resolved = new ArrayList<>();
        for (var other : others) {
            String id = other.getId();
            if (id == null || id.isBlank()) {
                continue;
            }
            try {
                if (respond(id, true, null, null) == HitlDelivery.DELIVERED) {
                    resolved.add(id);
                }
            } catch (RuntimeException e) {
                log.warn("[agentx] 会话放行后一并批准失败（保留原卡） id={} tool={}: {}",
                        id, row.getToolName(), e.toString());
            }
        }
        if (!resolved.isEmpty()) {
            log.info("[agentx] 会话放行后一并批准同工具待办: approval={} tool={} count={}",
                    approvalId, row.getToolName(), resolved.size());
        }
        return resolved;
    }

    /**
     * 实例在别的副本上：把这次裁决转投给持有者执行。
     *
     * @return null = 不在别的副本（本副本走本地路径）；DELIVERED = 持有者已确认执行；BUSY = 持有者未回话
     */
    private HitlDelivery routeAnswerElsewhere(AnswerRoute route) {
        String requestId = route.requestId();
        String kind = route.kind();
        String sessionKey = pendingService.ownerOf(requestId);
        if (sessionKey == null || store.held.containsKey(sessionKey)) {
            return null;
        }
        if (!cluster.heldElsewhere(sessionKey)) {
            return null;
        }
        boolean ok = cluster.forwardAnswer(new AgentxCluster.ForwardAnswer(sessionKey, kind, requestId,
                route.approved(), route.reason(), route.answer(), route.outcome(), route.scope()));
        if (ok) {
            store.pendingOwner.remove(requestId);
            log.info("[agentx] 答复已转投持有副本: kind={} id={} host={}",
                    kind, requestId, cluster.heldBy(sessionKey));
            return HitlDelivery.DELIVERED;
        }
        // 持有者未回话：不能当「不属于框架」处理（否则会误走重建或写终态），如实让调用方稍后重试
        return HitlDelivery.BUSY;
    }

    /**
     * 登记「本次会话都允许」：按审批行上的工具名落到<b>根会话</b>的作用域。
     */
    private void allowToolForSession(String approvalId, String sessionKey) {
        var row = cards.findApproval(approvalId);
        if (row == null) {
            return;
        }
        String tool = row.getToolName();
        if (tool == null || tool.isBlank()) {
            return;
        }
        String scope = sessionToolGrants.scopeKeyForApproval(row);
        if (scope == null) {
            // 审批行缺会话归属时保留旧行为：至少让当前执行会话下一次不再问
            log.warn("[FAIL-LOUD] 本会话放行找不到根会话作用域 approval={} session={}", approvalId, sessionKey);
            return;
        }
        sessionToolGrants.grant(scope, tool);
        log.info("[agentx] 本次会话都允许: scope={} tool={} approval={}", scope, tool, approvalId);
    }

    /** 一次答复的归属与锁快照（拆小方法后按值传递）。 */
    private record AnswerCtx(String approvalId, String sessionKey, String sessionId, LockState lock,
                             boolean approved, String reason, boolean forSession) {
    }

    private HitlDelivery respondLocal(String approvalId, boolean approved, String reason, boolean forSession) {
        var row = cards.findApproval(approvalId);
        if (row == null) {
            return HitlDelivery.NOT_FOUND;
        }
        var lock = acquireAnswerLock(row.getSessionId(), row.getUserId());
        if (lock == LockState.BUSY) {
            return HitlDelivery.BUSY;
        }
        String sessionKey = store.pendingOwner.get(approvalId);
        if (sessionKey == null) {
            sessionKey = sessionKeyOf(row.getSessionId(), row.getUserId());
        }
        AnswerCtx ctx = new AnswerCtx(approvalId, sessionKey, row.getSessionId(), lock,
                approved, reason, forSession);
        var h = store.held.get(sessionKey);
        return h == null ? respondCold(ctx) : respondLive(ctx, h.session());
    }

    private HitlDelivery respondCold(AnswerCtx ctx) {
        HitlDelivery cold = resumeApproval(ctx.approvalId(), ctx.sessionKey(), ctx.approved(),
                ctx.reason(), ctx.forSession());
        if (cold != HitlDelivery.DELIVERED) {
            releaseIfOwned(ctx.lock(), ctx.sessionId());
        }
        return cold;
    }

    private HitlDelivery respondLive(AnswerCtx ctx, AgentSession session) {
        Attempt attempt = deliverApproval(session, ctx.approvalId(), ctx.approved(),
                ctx.reason(), ctx.sessionKey());
        if (attempt.outcome() != HitlDelivery.DELIVERED) {
            releaseIfOwned(ctx.lock(), ctx.sessionId());
            return attempt.outcome();
        }
        store.pendingOwner.remove(ctx.approvalId());
        cards.transition(ctx.approvalId(), "PENDING", ctx.approved() ? "APPROVED" : "REJECTED", ctx.reason());
        if (ctx.forSession() && ctx.approved()) {
            allowToolForSession(ctx.approvalId(), ctx.sessionKey());
        }
        log.info("[agentx] 待办已答复 requestId={} approved={} → 接续任务={}",
                ctx.approvalId(), ctx.approved(), attempt.task() == null ? "无" : attempt.task().commandId());
        wakeOrFollow(ctx.approvalId(), attempt.task(), ctx.lock());
        return attempt.task() != null ? HitlDelivery.DELIVERED : HitlDelivery.NOT_FOUND;
    }

    private HitlDelivery resumeApproval(String approvalId, String sessionKey, boolean approved,
                                        String reason, boolean forSession) {
        boolean ok = resume(approvalId, "approval", approved, reason, null) != null;
        if (ok && forSession && approved) {
            allowToolForSession(approvalId, sessionKey);
        }
        return ok ? HitlDelivery.DELIVERED : HitlDelivery.NOT_FOUND;
    }

    /** 一次框架投递的尝试结果：DELIVERED 时带接续任务；BUSY / NOT_FOUND 时 task 为 null。 */
    private record Attempt(HitlDelivery outcome, AgentSession.Task task) {
    }

    private Attempt deliverApproval(AgentSession session, String approvalId, boolean approved,
                                    String reason, String sessionKey) {
        try {
            AgentSession.Task task = respondWhenIdle(session, () -> session.respond(approvalId,
                    approved ? SessionAnswer.approve() : SessionAnswer.reject(reason)));
            return new Attempt(HitlDelivery.DELIVERED, task);
        } catch (IllegalStateException busy) {
            log.warn("[agentx] 裁决未投递：会话仍在执行上一步，卡片保留可重试 id={} session={}: {}",
                    approvalId, sessionKey, busy.getMessage());
            return new Attempt(HitlDelivery.BUSY, null);
        } catch (IllegalArgumentException gone) {
            log.info("[agentx] 确认卡已不在框架待办里 id={} session={}: {}",
                    approvalId, sessionKey, gone.getMessage());
            return new Attempt(HitlDelivery.NOT_FOUND, null);
        }
    }

    /**
     * 等会话空闲再投递一次裁决：忙闲直接读 SDK 的会话租约头（与 SDK requireIdle 同一判据），
     * 不再从异常文案反推；超时仍忙如实抛错让卡片保留可重试。
     */
    private static AgentSession.Task respondWhenIdle(AgentSession session, Supplier<AgentSession.Task> call) {
        long deadline = System.currentTimeMillis() + 8_000L;
        long waitMs = 100L;
        while (true) {
            if (isIdle(session)) {
                try {
                    return call.get();
                } catch (IllegalStateException busy) {
                    // 抢在会话状态落定前调用会撞同一忙拒绝：仍忙就继续等，已空闲说明是其它拒绝，直接抛
                    if (!isIdle(session) && System.currentTimeMillis() < deadline) {
                        waitBriefly(waitMs, busy);
                        waitMs = Math.min(400L, waitMs * 2);
                        continue;
                    }
                    throw busy;
                }
            }
            if (System.currentTimeMillis() >= deadline) {
                throw new IllegalStateException("会话仍在执行上一步，请稍后重试");
            }
            waitBriefly(waitMs, null);
            waitMs = Math.min(400L, waitMs * 2);
        }
    }

    /** 会话是否空闲：租约头无持有者或持有者租约已到期（与 SDK 内部 requireIdle 同一判据）。 */
    static boolean isIdle(AgentSession session) {
        try {
            var head = session.log().head();
            return head == null || head.owner() == null
                    || head.leaseUntil() <= System.currentTimeMillis();
        } catch (Exception e) {
            return false;
        }
    }

    private static void waitBriefly(long ms, RuntimeException toThrow) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            if (toThrow != null){ throw toThrow; }
            throw new IllegalStateException("等待会话空闲被中断", ie);
        }
    }

    /**
     * 答复一个提问卡（问题类待办）。与确认卡同一条通道：框架自己找回是哪一次工具调用在等人。
     *
     * @return 闭合投递结果（DELIVERED / BUSY / NOT_FOUND）
     */
    public HitlDelivery respondAsk(String askId, String answerText) {
        HitlDelivery routed = routeAnswerElsewhere(
                new AnswerRoute(askId, "ask", true, null, answerText, null, null));
        if (routed != null) {
            return routed;
        }
        return respondAskLocal(askId, answerText);
    }

    private HitlDelivery respondAskLocal(String askId, String answerText) {
        var row = cards.findApproval(askId);
        if (row == null) {
            return HitlDelivery.NOT_FOUND;
        }
        var lock = acquireAnswerLock(row.getSessionId(), row.getUserId());
        if (lock == LockState.BUSY) {
            return HitlDelivery.BUSY;
        }
        String sessionId = row.getSessionId();
        String sessionKey = store.pendingOwner.get(askId);
        if (sessionKey == null) {
            sessionKey = sessionKeyOf(row.getSessionId(), row.getUserId());
        }
        var h = store.held.get(sessionKey);
        if (h == null) {
            boolean ok = resume(askId, "ask", true, null, answerText) != null;
            if (!ok) {
                releaseIfOwned(lock, sessionId);
            }
            return ok ? HitlDelivery.DELIVERED : HitlDelivery.NOT_FOUND;
        }
        Attempt attempt = deliverAsk(h.session(), askId, answerText, sessionKey);
        if (attempt.outcome() != HitlDelivery.DELIVERED) {
            releaseIfOwned(lock, sessionId);
            return attempt.outcome();
        }
        store.pendingOwner.remove(askId);
        cards.transition(askId, "PENDING", "ANSWERED", answerText);
        log.info("[agentx] 提问已答复 askId={} → 接续任务={}",
                askId, attempt.task() == null ? "无" : attempt.task().commandId());
        wakeOrFollow(askId, attempt.task(), lock);
        return HitlDelivery.DELIVERED;
    }

    private Attempt deliverAsk(AgentSession session, String askId, String answerText, String sessionKey) {
        try {
            AgentSession.Task task = respondWhenIdle(session,
                    () -> session.respond(askId, SessionAnswer.text(answerText)));
            return new Attempt(HitlDelivery.DELIVERED, task);
        } catch (IllegalStateException busy) {
            log.warn("[agentx] 提问答复未投递：会话仍在执行上一步，卡片保留可重试 askId={} session={}: {}",
                    askId, sessionKey, busy.getMessage());
            return new Attempt(HitlDelivery.BUSY, null);
        } catch (IllegalArgumentException gone) {
            log.info("[agentx] 提问卡已不在框架待办里 askId={} session={}: {}",
                    askId, sessionKey, gone.getMessage());
            return new Attempt(HitlDelivery.NOT_FOUND, null);
        }
    }

    /** 计划卡的裁决：批准走 approve，其余按拒绝并把用户意见作为理由送回模型。 */
    public HitlDelivery respondPlanApproval(String planApprovalId, boolean approved, String reason) {
        return respondPlanApproval(planApprovalId, approved, reason, approved ? "approve" : "reject");
    }

    /**
     * @param outcome 界面终态：approve / revise（退回重出）/ supersede（继续对话、本版作废）/ reject（取消本轮）
     */
    public HitlDelivery respondPlanApproval(String planApprovalId, boolean approved, String reason, String outcome) {
        HitlDelivery routed = routeAnswerElsewhere(
                new AnswerRoute(planApprovalId, "plan", approved, reason, null, outcome, null));
        if (routed != null) {
            return routed;
        }
        return respondPlanLocal(planApprovalId, approved, reason, outcome);
    }

    private HitlDelivery respondPlanLocal(String planApprovalId, boolean approved, String reason, String outcome) {
        var row = cards.findApproval(planApprovalId);
        if (row == null) {
            return HitlDelivery.NOT_FOUND;
        }
        var lock = acquireAnswerLock(row.getSessionId(), row.getUserId());
        if (lock == LockState.BUSY) {
            return HitlDelivery.BUSY;
        }
        String sessionId = row.getSessionId();
        String sessionKey = pendingService.ownerOf(planApprovalId);
        if (sessionKey == null) {
            sessionKey = sessionKeyOf(row.getSessionId(), row.getUserId());
        }
        var live = store.held.get(sessionKey);
        String why = reason == null || reason.isBlank() ? "用户未批准这版计划" : reason;
        if (live == null) {
            // 重启后接回：续跑起来才算裁决送达；界面终态按这条会话的归属键留下
            if (resume(planApprovalId, "plan", approved, why, null) == null) {
                releaseIfOwned(lock, sessionId);
                return HitlDelivery.NOT_FOUND;
            }
            store.pendingOwner.remove(planApprovalId);
            features.recordPlanOutcome(sessionKey, outcome, why);
            return HitlDelivery.DELIVERED;
        }
        Attempt attempt = deliverPlan(live.session(), planApprovalId, approved, why, sessionKey);
        if (attempt.outcome() != HitlDelivery.DELIVERED) {
            releaseIfOwned(lock, sessionId);
            return attempt.outcome();
        }
        store.pendingOwner.remove(planApprovalId);
        cards.transition(planApprovalId, "PENDING", approved ? "APPROVED"
                : "supersede".equals(outcome) ? "SUPERSEDED" : "REJECTED", why);
        features.recordPlanOutcome(sessionKey, outcome, why);
        log.info("[agentx] 计划卡已裁决 id={} approved={} outcome={}", planApprovalId, approved, outcome);
        wakeOrFollow(planApprovalId, attempt.task(), lock);
        return HitlDelivery.DELIVERED;
    }

    private Attempt deliverPlan(AgentSession session, String planApprovalId, boolean approved,
                                String why, String sessionKey) {
        try {
            AgentSession.Task task = respondWhenIdle(session, () -> session.respond(planApprovalId, approved
                    ? SessionAnswer.approve() : SessionAnswer.reject(why)));
            return new Attempt(HitlDelivery.DELIVERED, task);
        } catch (IllegalStateException busy) {
            log.warn("[agentx] 计划裁决未投递：会话仍在执行上一步，卡片保留可重试 id={} session={}: {}",
                    planApprovalId, sessionKey, busy.getMessage());
            return new Attempt(HitlDelivery.BUSY, null);
        } catch (IllegalArgumentException gone) {
            log.info("[agentx] 计划卡已不在框架待办里 id={} session={}: {}",
                    planApprovalId, sessionKey, gone.getMessage());
            return new Attempt(HitlDelivery.NOT_FOUND, null);
        }
    }

    /**
     * 按会话键直接答复一条待办——<b>不</b>走「归属查不到就重启接回」那一层。
     */
    public AgentSession.Task respondRaw(String sessionKey, FrameworkSessions.ResumeReq req) {
        var h = sessionKey == null ? null : store.held.get(sessionKey);
        if (h == null || req.requestId() == null) {
            return null;
        }
        SessionAnswer a = switch (req.kind() == null ? "approval" : req.kind()) {
            case "ask" -> SessionAnswer.text(req.answer() == null ? "" : req.answer());
            default -> req.approved() ? SessionAnswer.approve()
                    : SessionAnswer.reject(req.reason() == null || req.reason().isBlank()
                            ? "用户未批准" : req.reason());
        };
        return h.session().respond(req.requestId(), a);
    }

    /** 裁决转投包：本机没有该待办的实例时，整包转给持有副本。 */
    private record AnswerRoute(String requestId, String kind, boolean approved, String reason,
                               String answer, String outcome, String scope) {
    }
}
