package com.wenqu.ai.agentx;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import com.wenqu.ai.thread.ManagedPools;

/**
 * 框架引擎常驻线程池：续跑单线程池、目标续跑延迟重试池与目标轮异步发起池。
 * <p>从 {@code AgentscopeChatEngine} 拆出，收敛单类耦合。
 */
final class AgentxEnginePools {

    /** 重启后续跑的执行线程：单线程串行——同一条会话不该被两轮同时驱动。 */
    static final ExecutorService RESUME_POOL = ManagedPools.single("agentx-resume", true);

    /** 目标续跑抢不到跟随位时的延迟重试（上一轮还在收尾，不能把新目标的第一轮丢了）。 */
    static final ScheduledExecutorService GOAL_RETRY = ManagedPools.scheduled("agentx-goal-retry", 2, true);

    /** 目标轮异步发起池：把续跑同步重活从调用方线程挪走，固定池宽 4。 */
    static final ExecutorService GOAL_KICK = ManagedPools.fixed("agentx-goal-kick", 4, true);

    private AgentxEnginePools() {
    }
}
