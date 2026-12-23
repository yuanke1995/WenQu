package com.wenqu.ai.agentx;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import com.wenqu.ai.agent.hitl.HitlDecisionService;
import io.agentscope.harness.agent.session.AgentSession;
import io.agentscope.harness.agent.session.SessionAnswer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架待办答复：确认卡/提问卡/计划卡、同工具批量放行、跨副本转投与重启接回。
 */
@Slf4j
@RequiredArgsConstructor
class FrameworkAnswerService {

    private final FrameworkSessionStore store;
    private final HitlDecisionService hitl;
    private final AgentxCluster cluster;
    private final SessionToolGrants sessionToolGrants;
    private final FrameworkPendingService pendingService;
    private final FrameworkSessionFeatures features;

    private volatile FrameworkSessions.ResumeHandler resumeHandler;

    /** 持有者侧执行方：答复在别的副本点下来时，由<b>持有实例的这个进程</b>照本地路径跑一遍 */
    void bindClusterAnswers() {
        cluster.bindAnswer("approval", req -> respondLocal(req.getString("requestId"),
                Boolean.TRUE.equals(req.getBoolean("approved")), req.getString("reason"),
                "session".equals(req.getString("scope"))));
        cluster.bindAnswer("ask", req -> respondAskLocal(req.getString("requestId"), req.getString("answer")));
        cluster.bindAnswer("plan", req -> respondPlanLocal(req.getString("requestId"),
                Boolean.TRUE.equals(req.getBoolean("approved")), req.getString("reason"),
                req.getString("outcome")));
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
        var row = hitl.findApproval(requestId);
        if (row == null) {
            return null;
        }
        AgentSession.Task task = h.resume(new FrameworkSessions.ResumeReq(row.getSessionId(), row.getUserId(),
                row.getTurnId(), requestId, kind, approved, reason, answer));
        if (task == null) {
            return null;
        }
        // 接回来之后这条待办又回到「进程内有主」的状态：归属、终态都在这一处落，三条通道不各写一遍
        store.pendingOwner.put(requestId, (row.getUserId() == null || row.getUserId().isBlank()
                ? "guest" : row.getUserId()) + "|" + row.getSessionId());
        hitl.resolveFrameworkPending(requestId, "ask".equals(kind) ? "ANSWERED"
                : (approved ? "APPROVED" : "REJECTED"), null, answer != null ? answer : reason);
        log.info("[agentx] 重启后接回待办 {}（{}）：已重新起一轮续跑 session={}",
                requestId, kind, row.getSessionId());
        return task;
    }

    /**
     * 答复之后确认「有人把这一轮跟到收尾」，没有就补起一个。
     */
    private void ensureFollowing(String requestId) {
        FrameworkSessions.ResumeHandler h = resumeHandler;
        if (h == null || requestId == null) {
            return;
        }
        var row = hitl.findApproval(requestId);
        if (row == null) {
            return;
        }
        // 该不该起、能不能起（同一条会话不许两个循环对着跟）由引擎那侧的原子占坑决定，这里只负责问一声
        h.follow(row.getSessionId(), row.getUserId(), row.getTurnId(), false, null);
    }

    /**
     * 答复一张确认卡：本副本持有实例就本地执行，别的副本持有就转投过去。
     *
     * @param scope {@code "session"} = 本次会话都允许（同一工具后续不再弹卡）；空/null = 只批这一步
     * @return false = 这个审批号不属于框架引擎的任何会话（交回人在回路的旧通道处理）
     */
    public boolean respond(String approvalId, boolean approved, String reason, String scope) {
        if (routeAnswerElsewhere(new AnswerRoute(approvalId, "approval", approved, reason, null, null, scope))) {
            return true;
        }
        return respondLocal(approvalId, approved, reason, "session".equals(scope));
    }

    /**
     * 「本次会话都允许」之后，把同一根会话下同一把工具<b>已经挂着</b>的其它卡一并批准。
     *
     * @return 成功一并批准的审批号（前端据此把这些卡一起收掉）
     */
    public List<String> resolveSiblingsAfterSessionGrant(String approvalId) {
        var row = hitl.findApproval(approvalId);
        if (row == null) {
            return List.of();
        }
        String root = sessionToolGrants.rootSessionIdForApproval(row);
        var others = hitl.pendingSameToolUnderRoot(root, row.getToolName(), row.getUserId(), approvalId);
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
                if (respond(id, true, null, null)) {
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
     */
    private boolean routeAnswerElsewhere(AnswerRoute route) {
        String requestId = route.requestId();
        String kind = route.kind();
        String sessionKey = pendingService.ownerOf(requestId);
        if (sessionKey == null || store.held.containsKey(sessionKey)) {
            return false;
        }
        if (!cluster.heldElsewhere(sessionKey)) {
            return false;
        }
        boolean ok = cluster.forwardAnswer(new AgentxCluster.ForwardAnswer(sessionKey, kind, requestId,
                route.approved(), route.reason(), route.answer(), route.outcome(), route.scope()));
        if (ok) {
            store.pendingOwner.remove(requestId);
            log.info("[agentx] 答复已转投持有副本: kind={} id={} host={}",
                    kind, requestId, cluster.heldBy(sessionKey));
        }
        return ok;
    }

    /**
     * 登记「本次会话都允许」：按审批行上的工具名落到<b>根会话</b>的作用域。
     */
    private void allowToolForSession(String approvalId, String sessionKey) {
        var row = hitl.findApproval(approvalId);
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

    private boolean respondLocal(String approvalId, boolean approved, String reason, boolean forSession) {
        // 归属不先摘：会话正忙导致这次没投递出去时，用户再点一次还要靠它找回这条会话
        String sessionKey = store.pendingOwner.get(approvalId);
        var h = sessionKey == null ? null : store.held.get(sessionKey);
        if (h == null) {
            boolean ok = resume(approvalId, "approval", approved, reason, null) != null;
            if (ok && forSession && approved) {
                allowToolForSession(approvalId, sessionKey);
            }
            return ok;
        }
        // 框架自己找回待办所属的原任务与工具调用并安排接续执行，这里不拼工具 ID、也不再调 resume
        AgentSession.Task resumed;
        try {
            resumed = respondWhenIdle(h.session(), () -> h.session().respond(approvalId,
                    approved ? SessionAnswer.approve() : SessionAnswer.reject(reason)));
        } catch (IllegalStateException busy) {
            log.warn("[agentx] 裁决未投递：会话仍在执行上一步，卡片保留可重试 id={} session={}: {}",
                    approvalId, sessionKey, busy.getMessage());
            return false;
        }
        store.pendingOwner.remove(approvalId);
        hitl.resolveFrameworkPending(approvalId, approved ? "APPROVED" : "REJECTED", null, reason);
        // 只在裁决真的投递进去之后登记会话级放行：投递失败时卡片仍挂着，用户还可能改点拒绝
        if (forSession && approved) {
            allowToolForSession(approvalId, sessionKey);
        }
        log.info("[agentx] 待办已答复 requestId={} approved={} → 接续任务={}",
                approvalId, approved, resumed == null ? "无" : resumed.commandId());
        ensureFollowing(approvalId);
        return resumed != null;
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
     * @return false = 该 askId 不属于框架会话（交回人在回路的旧通道）
     */
    public boolean respondAsk(String askId, String answerText) {
        if (routeAnswerElsewhere(new AnswerRoute(askId, "ask", true, null, answerText, null, null))) {
            return true;
        }
        return respondAskLocal(askId, answerText);
    }

    private boolean respondAskLocal(String askId, String answerText) {
        String sessionKey = store.pendingOwner.get(askId);
        var h = sessionKey == null ? null : store.held.get(sessionKey);
        if (h == null) {
            return resume(askId, "ask", true, null, answerText) != null;
        }
        AgentSession.Task resumed;
        try {
            resumed = respondWhenIdle(h.session(),
                    () -> h.session().respond(askId, SessionAnswer.text(answerText)));
        } catch (IllegalStateException busy) {
            log.warn("[agentx] 提问答复未投递：会话仍在执行上一步，卡片保留可重试 askId={} session={}: {}",
                    askId, sessionKey, busy.getMessage());
            return false;
        }
        store.pendingOwner.remove(askId);
        hitl.resolveFrameworkPending(askId, "ANSWERED", null, answerText);
        log.info("[agentx] 提问已答复 askId={} → 接续任务={}", askId, resumed.commandId());
        ensureFollowing(askId);
        return true;
    }

    /** 计划卡的裁决：批准走 approve，其余按拒绝并把用户意见作为理由送回模型。 */
    public boolean respondPlanApproval(String planApprovalId, boolean approved, String reason) {
        return respondPlanApproval(planApprovalId, approved, reason, approved ? "approve" : "reject");
    }

    /**
     * @param outcome 界面终态：approve / revise（退回重出）/ supersede（继续对话、本版作废）/ reject（取消本轮）
     */
    public boolean respondPlanApproval(String planApprovalId, boolean approved, String reason, String outcome) {
        if (routeAnswerElsewhere(new AnswerRoute(planApprovalId, "plan", approved, reason, null, outcome, null))) {
            return true;
        }
        return respondPlanLocal(planApprovalId, approved, reason, outcome);
    }

    private boolean respondPlanLocal(String planApprovalId, boolean approved, String reason, String outcome) {
        String sessionKey = pendingService.ownerOf(planApprovalId);
        var live = sessionKey == null ? null : store.held.get(sessionKey);
        String why = reason == null || reason.isBlank() ? "用户未批准这版计划" : reason;
        if (live == null) {
            // 重启后接回：续跑起来才算裁决送达；界面终态按这条会话的归属键留下
            if (sessionKey == null || resume(planApprovalId, "plan", approved, why, null) == null) {
                return false;
            }
            store.pendingOwner.remove(planApprovalId);
            features.recordPlanOutcome(sessionKey, outcome, why);
            return true;
        }
        var h = live;
        try {
            respondWhenIdle(h.session(), () -> h.session().respond(planApprovalId, approved
                    ? SessionAnswer.approve()
                    : SessionAnswer.reject(why)));
        } catch (IllegalStateException busy) {
            log.warn("[agentx] 计划裁决未投递：会话仍在执行上一步，卡片保留可重试 id={} session={}: {}",
                    planApprovalId, sessionKey, busy.getMessage());
            return false;
        }
        store.pendingOwner.remove(planApprovalId);
        hitl.resolveFrameworkPending(planApprovalId, approved ? "APPROVED"
                : "supersede".equals(outcome) ? "SUPERSEDED" : "REJECTED", null, why);
        features.recordPlanOutcome(sessionKey, outcome, why);
        log.info("[agentx] 计划卡已裁决 id={} approved={} outcome={}", planApprovalId, approved, outcome);
        ensureFollowing(planApprovalId);
        return true;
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
