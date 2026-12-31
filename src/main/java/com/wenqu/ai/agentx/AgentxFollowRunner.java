package com.wenqu.ai.agentx;

import java.util.function.IntSupplier;
import com.wenqu.ai.service.goal.GoalService;
import com.wenqu.ai.service.chat.TurnNotifyService;
import io.agentscope.harness.agent.session.AgentSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 跟着一轮跑到收尾（从 AgentscopeChatEngine 抽出）：有待办就挂起等人答复，没待办就跟到最后一条任务，
 * 任务结算后再让出一拍复查；收尾时判失败/回填正文/落计划/结算目标/收口待办，最后交给
 * {@link AgentxTurnFinisher} 落库与下发 done。
 *
 * <p>独立成方法族是为了让「进程重启后接回一条待办」能复用同一段跟随逻辑——那一跑不是新问答。
 * 待办挂起时循环直接退出、归还线程；后续裁决由 RunCommand + Worker 冷恢复续跑。
 *
 * @author yuanke
 */
@Slf4j
@RequiredArgsConstructor
public class AgentxFollowRunner {

    /** 一轮跟随的结局：收尾完成 / 因人在回路待办挂起。 */
    public enum FollowOutcome {
        FINISHED,
        SUSPENDED
    }

    /** 跟随结果：挂起时带回待登记的续跑上下文，由调用方在释放跟随位之后登记（避免与答复唤醒竞态）。 */
    public record FollowResult(FollowOutcome outcome, SuspendedTurn suspended) {
        public static FollowResult finished() {
            return new FollowResult(FollowOutcome.FINISHED, null);
        }

        public static FollowResult suspended(SuspendedTurn turn) {
            return new FollowResult(FollowOutcome.SUSPENDED, turn);
        }
    }

    private final FrameworkSessions sessions;
    private final WenquAgentxTools tools;
    private final GoalService goalService;
    private final TurnNotifyService turnNotify;
    private final AgentxTurnUsage turnUsage;
    private final AgentxPendingAnnouncer pendingAnnouncer;
    private final AgentxPendingAbandoner pendingAbandoner;
    private final AgentxTurnSupport turnSupport;
    private final AgentxTurnSnapshot turnSnapshotBuilder;
    private final AgentxLogDrain logDrain;
    private final AgentxTurnFinisher finisher;
    private final AgentxTurnSettler turnSettler;
    private final IntSupplier maxIters;
    private final AgentxLoopRunner loopRunner;

    public FollowResult followTurn(AgentxTurnRun run) {
        AgentxFollowCtx c = new AgentxFollowCtx();
        c.session = run.session();
        c.cmd = run.cmd();
        c.channel = run.channel();
        c.pool = run.pool();
        c.hooks = run.hooks();
        c.turnId = run.turnId();
        c.historyBefore = run.historyBefore();
        c.contextWindow = run.contextWindow();
        c.current = run.current();
        c.recording = run.recording();
        c.startedAt = run.startedAt();
        c.prepMs = run.prepMs();
        c.recovered = run.recovered();
        c.route = run.route();
        c.userMessageId = run.userMessageId();
        loopRunner.run(c, run.route(), run.startCursor());
        return settleOrSuspend(c);
    }

    /** 挂起轮唤醒：复用挂起时保存的上下文继续跟随；再次遇到待办会再次挂起。 */
    public FollowResult resumeSuspended(SuspendedTurn turn, AgentSession.Task task) {
        AgentxFollowCtx c = turn.ctx;
        if (task != null) {
            c.current = task;
        }
        loopRunner.resume(c);
        return settleOrSuspend(c);
    }

    private FollowResult settleOrSuspend(AgentxFollowCtx c) {
        if (c.loop.suspended()) {
            SuspendedTurn turn = new SuspendedTurn(sessions.key(c.cmd), c, c.route, c.userMessageId, c.current);
            log.info("[agentx] 本轮挂起等人在回路: session={} turn={}",
                    c.cmd.getSessionId(), c.turnId);
            return FollowResult.suspended(turn);
        }
        turnSettler.settlePlan(c);
        turnSettler.settlePending(c);
        turnSettler.settle(c);
        turnSettler.close(c, c.route, c.userMessageId);
        return FollowResult.finished();
    }
}
