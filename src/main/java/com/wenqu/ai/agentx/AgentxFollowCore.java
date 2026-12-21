package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;

/**
 * 框架引擎跟随/目标核心：轮收尾器、跟随循环、续跑启动与目标轮驱动。
 * <p>从 {@code AgentscopeChatEngine} 构造器拆出，收敛单类耦合。
 */
@Component
public class AgentxFollowCore {

    /** 重试间隔与次数：旧目标轮被打断后通常在几秒内释放跟随位，30 秒仍抢不到就如实转暂停。 */
    private static final long GOAL_RETRY_DELAY_MS = 1_500L;
    private static final int GOAL_RETRY_MAX = 20;

    private final AgentxTurnSettler turnSettler;
    private final AgentxLoopRunner loopRunner;
    private final AgentxFollowRunner followRunner;
    private final AgentxResumeStarter resumeStarter;
    private final AgentxResumeHandler resumeHandler;
    private final AgentxGoalRunner goalRunner;
    private final AgentxTurnLauncher turnLauncher;

    public AgentxFollowCore(AgentxEngineDepsA depsA, AgentxEngineDepsB depsB, AgentxEngineDepsC depsC,
                            AgentxEngineCoreShared shared, AgentxEngineCoreModel modelCore,
                            AgentxWorkspaceSupport workspace, AgentxTurnDefaults defaults,
                            AgentxEngineState state, AgentxContinuationCore continuationCore) {
        this.turnSettler = new AgentxTurnSettler(modelCore.finisher(), depsA.sessions(),
                depsC.goalService(), depsC.turnNotify(), defaults::maxItersForTurn, shared.pendingAbandoner());
        this.loopRunner = new AgentxLoopRunner(depsA.sessions(), depsA.tools(), depsC.goalService(),
                modelCore.turnUsage(), shared.pendingAnnouncer(), modelCore.turnSupport(),
                modelCore.turnSnapshotBuilder(), shared.logDrain(), defaults::askBudgetMs, defaults::turnSeconds);
        this.followRunner = new AgentxFollowRunner(depsA.sessions(), depsA.tools(), depsC.goalService(),
                depsC.turnNotify(), modelCore.turnUsage(), shared.pendingAnnouncer(), shared.pendingAbandoner(),
                modelCore.turnSupport(), modelCore.turnSnapshotBuilder(), shared.logDrain(), modelCore.finisher(),
                turnSettler, defaults::askBudgetMs, defaults::turnSeconds, defaults::maxItersForTurn, loopRunner);
        this.resumeStarter = new AgentxResumeStarter(depsA.sessions(), depsA.tools(), depsC.goalService(),
                state.backgroundGoalTurns(), AgentxEnginePools.RESUME_POOL,
                (sess, c2, ch, pl, rt, hk, tid, hb, sc, um, cur, rec, sa, pm, cw, rc) ->
                        followRunner.followTurn(new AgentxTurnRun(sess, c2, ch, pl, rt, hk, tid, hb,
                                sc, um, cur, rec, sa, pm, cw, rc)));
        this.resumeHandler = new AgentxResumeHandler(depsA.sessions(),
                continuationCore.continuationOpener(), resumeStarter);
        this.goalRunner = new AgentxGoalRunner(depsA.sessions(), depsC.goalService(), depsC.chatRunBus(),
                workspace.promptCtx(), AgentxEnginePools.GOAL_RETRY, continuationCore.continuationOpener(),
                resumeStarter, state.backgroundGoalTurns(), AgentxEnginePools.GOAL_KICK);
        this.turnLauncher = new AgentxTurnLauncher(depsA.sessions(), depsC.goalService(),
                modelCore.turnSupport(),
                (sess, c2, ch, pl, rt, hk, tid, hb, sc, um, cur, rec, sa, pm, cw, rc) ->
                        followRunner.followTurn(new AgentxTurnRun(sess, c2, ch, pl, rt, hk, tid, hb,
                                sc, um, cur, rec, sa, pm, cw, rc)));
    }

    AgentxTurnSettler turnSettler() { return turnSettler; }

    AgentxLoopRunner loopRunner() { return loopRunner; }

    AgentxFollowRunner followRunner() { return followRunner; }

    AgentxResumeStarter resumeStarter() { return resumeStarter; }

    AgentxResumeHandler resumeHandler() { return resumeHandler; }

    AgentxGoalRunner goalRunner() { return goalRunner; }

    AgentxTurnLauncher turnLauncher() { return turnLauncher; }
}
