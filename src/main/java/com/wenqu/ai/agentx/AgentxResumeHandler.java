package com.wenqu.ai.agentx;

import io.agentscope.harness.agent.session.AgentSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 重启接续与「答完没人跟」两条补跟入口（从 AgentscopeChatEngine 抽出，FrameworkSessions.ResumeHandler 的实现体）。
 *
 * <p>为什么能做：框架的会话状态本来就持久化在 stateStore 里，缺的只是「内存里那条常驻实例」。
 * 按表里的归属重建实例、respond 进去、跟着跑到收尾并落库，用户刷新就能看到那一轮的答案，
 * 而不是「已批准」之后什么都没发生。
 *
 * <p>分工：respond <b>同步</b>做（控制器要当场知道这次裁决有没有接上，接不上才如实报失效），
 * 续跑<b>异步</b>做（可能跑几分钟，不能占住那次 HTTP 请求）。
 *
 * @author yuanke
 */
@Slf4j
@RequiredArgsConstructor
public class AgentxResumeHandler {

    private final FrameworkSessions sessions;
    private final AgentxContinuationOpener continuationOpener;
    private final AgentxResumeStarter resumeStarter;

    /** RunWorker 的同步续跑：在调用线程里重建会话、投递裁决并跑到下一次挂起/收尾。 */
    public AgentxFollowRunner.FollowResult resumeSync(FrameworkSessions.ResumeReq req) {
        if (req.requestId() == null) {
            return null;
        }
        AgentxFollowing f = continuationOpener.open(new AgentxContinuationPrep.Request(
                req.sessionId(), req.userId(), req.turnId(), false, null, false, req.agentOverride()));
        if (f == null) {
            return null;
        }
        AgentSession.Task task;
        try {
            task = sessions.respondRaw(sessions.key(f.cmd()), req);
        } catch (Exception e) {
            log.warn("[agentx] 续跑 respond 失败 {} session={}: {}", req.requestId(),
                    req.sessionId(), e.toString());
            return null;
        }
        if (task == null) {
            return null;
        }
        awaitPendingCleared(f.session(), req.requestId());
        return resumeStarter.startSync(f, task);
    }

    /** 子 Run 收尾后同步续跑父轮：优先复用父轮仍存活的会话实例继续跟随原任务，缺失时冷重建。 */
    public AgentxFollowRunner.FollowResult followSync(String sessionId, String userId, String turnId,
                                                      String agentOverride, String childReport) {
        if (sessionId == null || sessionId.isBlank() || turnId == null || turnId.isBlank()) {
            return null;
        }
        AgentxContinuationPrep.Request liveReq = new AgentxContinuationPrep.Request(
                sessionId, userId, turnId, false, null, false, agentOverride);
        AgentxFollowing f = continuationOpener.attachHeld(liveReq);
        AgentSession.Task task;
        if (f == null) {
            f = continuationOpener.open(new AgentxContinuationPrep.Request(
                    sessionId, userId, turnId, true, null, false, agentOverride));
            if (f == null) {
                return null;
            }
            task = resumeTaskAfterColdChild(f, turnId, childReport);
        } else {
            task = com.wenqu.ai.agentx.turn.TurnSessionGateway.taskForTurn(f.session(), turnId);
        }
        return resumeStarter.startSync(f, task);
    }

    /** 进程重启后的父轮：上一跑的子工具调用已随进程丢失，恢复上下文后把子 Run 的实际回报作为新任务交回模型续答。 */
    private static AgentSession.Task resumeTaskAfterColdChild(AgentxFollowing f, String turnId, String childReport) {
        if (childReport != null && !childReport.isBlank()) {
            String clipped = childReport.length() > 8000 ? childReport.substring(0, 8000) + "…" : childReport;
            String prompt = "你之前委派的子助手已完成，以下是它的回报：\n\n" + clipped
                    + "\n\n请基于这份回报继续完成你原本的任务，不要重复派遣，最后给出最终回答。";
            try {
                AgentSession.Task fresh = f.session().submit(prompt);
                if (fresh != null) {
                    return fresh;
                }
            } catch (RuntimeException e) {
                log.warn("[agentx] 冷恢复注入子助手回报失败，回落原任务跟随 session={}: {}",
                        f.cmd().getSessionId(), e.toString());
            }
        }
        return com.wenqu.ai.agentx.turn.TurnSessionGateway.taskForTurn(f.session(), turnId);
    }

    /** 重启后接回一条待办并把它跑完；返回接续出来的任务（null = 接不动）。 */
    public AgentSession.Task resume(FrameworkSessions.ResumeReq req) {
        String sessionId = req.sessionId();
        String userId = req.userId();
        String turnId = req.turnId();
        String requestId = req.requestId();
        String kind = req.kind();
        boolean approved = req.approved();
        String reason = req.reason();
        String answer = req.answer();
        if (requestId == null){ return null; }
        AgentxFollowing f = continuationOpener.open(new AgentxContinuationPrep.Request(
                sessionId, userId, turnId, false, null, false, null));
        if (f == null){ return null; }
        AgentSession.Task task;
        try {
            task = sessions.respondRaw(sessions.key(f.cmd()), req);
        } catch (Exception e) {
            log.warn("[agentx] 重启后 respond 失败 {} session={}: {}", requestId, sessionId, e.toString());
            return null;
        }
        if (task == null){ return null; }
        awaitPendingCleared(f.session(), requestId);
        // 答复入口已替这一轮抢下会话轮锁，由续跑跟随收尾时归还
        resumeStarter.start(f, task, () -> {}, false);
        return task;
    }

    /** 答复刚投递时框架 pending 表可能尚未摘掉旧卡，等消退后再起跟随，避免误判再次挂起。 */
    private static void awaitPendingCleared(AgentSession session, String requestId) {
        if (session == null || requestId == null) {
            return;
        }
        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline) {
            try {
                if (!session.pending().containsKey(requestId)) {
                    return;
                }
                Thread.sleep(20L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                return;
            }
        }
        log.warn("[agentx] 冷接回后待办未在 3s 内从 pending 消退，继续跟随 requestId={}", requestId);
    }

    /** 补跟选项：是否恢复、游客身份、是否接管答复入口占用的会话轮锁。 */
    private record FollowOpts(boolean recover, String guestUid, boolean releaseTurnLock) {
    }

    /** 卡片已答复、但这一轮没有活着的跟随者：补起一个跟到收尾。 */
    public void follow(String sessionId, String userId, String turnId, boolean recover, String guestUid) {
        follow(sessionId, userId, turnId, new FollowOpts(recover, guestUid, false));
    }

    /** 答复入口已占用会话轮锁时的补跟：收尾时由延续方归还。 */
    public void followAfterAnswer(String sessionId, String userId, String turnId) {
        follow(sessionId, userId, turnId, new FollowOpts(false, null, true));
    }

    private void follow(String sessionId, String userId, String turnId, FollowOpts opts) {
        boolean recover = opts.recover();
        String guestUid = opts.guestUid();
        boolean releaseTurnLock = opts.releaseTurnLock();
        String sessionKey = (userId == null || userId.isBlank() ? "guest" : userId) + "|" + sessionId;
        if (sessions.hasFollower(sessionKey)) {
            // 必须说出来：扫描器报「已交给引擎接续」而这里因为租约还亮着（可能属于一个刚被硬杀、
            // 来不及释放的副本）直接不看，用户的屏幕上就还是那条没人回答的问题。
            log.info("[agentx] 这一轮已有跟随者（或上一副本的租约未到期），本轮不重复接 session={} turn={}",
                    sessionId, turnId);
            return;
        }
        AgentxFollowing f = continuationOpener.open(new AgentxContinuationPrep.Request(
                sessionId, userId, turnId, recover, guestUid, false, null));
        if (f == null) {
            // 接不动必须说：扫描器报「已交给引擎接续 N 条」而这里悄悄返回 null，
            // 用户看到的就是「扫到了、也交接了、什么都没发生」。
            log.warn("[agentx] 这一轮接不回来（模型解析不到或会话重建失败）session={} turn={} user={}",
                    sessionId, turnId, userId);
            return;
        }
        resumeStarter.start(f, com.wenqu.ai.agentx.turn.TurnSessionGateway.taskForTurn(f.session(), turnId), () -> {},
                false);
    }
}
