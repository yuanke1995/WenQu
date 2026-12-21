package com.wenqu.ai.agentx;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * 框架引擎常驻线程池：续跑单线程池、目标续跑延迟重试池与目标轮异步发起池。
 * <p>从 {@code AgentscopeChatEngine} 拆出，收敛单类耦合。
 */
final class AgentxEnginePools {

    /** 重启后续跑的执行线程：单线程串行——同一条会话不该被两轮同时驱动。 */
    static final ExecutorService RESUME_POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "agentx-resume");
        t.setDaemon(true);
        return t;
    });

    /** 目标续跑抢不到跟随位时的延迟重试（上一轮还在收尾，不能把新目标的第一轮丢了）。 */
    static final ScheduledExecutorService GOAL_RETRY = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "agentx-goal-retry");
        t.setDaemon(true);
        return t;
    });

    /** 目标轮异步发起池：把续跑同步重活从调用方线程挪走，固定池宽 4。 */
    static final ExecutorService GOAL_KICK = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "agentx-goal-kick");
        t.setDaemon(true);
        return t;
    });

    private AgentxEnginePools() {
    }
}
