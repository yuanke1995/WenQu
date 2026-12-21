package com.wenqu.ai.service;

import com.wenqu.ai.agent.goal.GoalErrorClass;
import com.wenqu.ai.agent.goal.GoalOutcome;
import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agent.goal.GoalSettings;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalRound;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 目标轮的调度起跑、会话轮锁与后台续跑失败收口（从 {@link GoalService} 抽出）。
 */
@Slf4j
final class GoalLaunchRuntime {

    private static final int MAX_SUMMARY_CHARS = 2000;
    private static final int MAX_BLOCKED_CHARS = 1000;

    private final GoalMapper goalMapper;
    private final GoalRoundMapper roundMapper;
    private final GoalSettings settings;
    private final GoalRoundLauncher launcher;
    private final GoalStateRuntime state;
    private final GoalQueryRuntime query;
    private final GoalRoundLifecycle lifecycle;

    /** 续跑驱动（引擎实现，构造期后绑）：控制流归调度器，这里只把一轮交给引擎。 */
    private volatile GoalService.GoalTurnDriver turnDriver;

    /**
     * 会话轮级互斥（引擎侧实现，构造期后绑）：目标轮与用户轮共用同一把锁。
     */
    private volatile GoalService.SessionGate sessionGate;

    /**
     * 本进程里「目标轮握着哪几个会话的轮锁」。
     */
    private final Set<String> gateHeld = ConcurrentHashMap.newKeySet();

    /** 起跑协作者需要回填的动作（驱动/锁/收尾/预算提示）。 */
    private final GoalRoundLauncher.Host launcherHost = new GoalRoundLauncher.Host() {
        @Override
        public GoalService.GoalTurnDriver driver() {
            return turnDriver;
        }

        @Override
        public void releaseLease(Goal goal) {
            state.releaseLease(goal);
        }

        @Override
        public boolean acquireSession(String sessionId) {
            return GoalLaunchRuntime.this.acquireSession(sessionId);
        }

        @Override
        public void releaseSession(String sessionId) {
            GoalLaunchRuntime.this.releaseSession(sessionId);
        }

        @Override
        public void markContinueFailed(Goal goal, String reason) {
            GoalLaunchRuntime.this.markContinueFailed(goal, reason);
        }

        @Override
        public void fail(Goal goal, String status, String reason, String detail, RunChannel channel) {
            lifecycle.fail(goal, status, reason, detail, channel);
        }

        @Override
        public void onRoundSettled(String sessionId, String userId, String turnId, long machineMs,
                                   int toolCalls, RunChannel channel, String answer,
                                   boolean healthy, boolean stopped, String failure) {
            lifecycle.onRoundSettled(sessionId, userId, turnId, machineMs, toolCalls, channel,
                    answer, healthy, stopped, failure);
        }

        @Override
        public String budgetNote(Goal goal) {
            return GoalLaunchRuntime.this.budgetNote(goal);
        }

        @Override
        public int leaseSeconds() {
            return GoalLaunchRuntime.this.leaseSeconds();
        }
    };

    GoalLaunchRuntime(GoalMapper goalMapper, GoalRoundMapper roundMapper, GoalSettings settings,
                      GoalRoundLauncher launcher, GoalStateRuntime state, GoalQueryRuntime query,
                      GoalRoundLifecycle lifecycle) {
        this.goalMapper = goalMapper;
        this.roundMapper = roundMapper;
        this.settings = settings;
        this.launcher = launcher;
        this.state = state;
        this.query = query;
        this.lifecycle = lifecycle;
    }

    /** 续跑驱动（引擎侧实现）。由装配处显式绑定——引擎是那里 new 的，不归 Spring 管。 */
    public void bindTurnDriver(GoalService.GoalTurnDriver driver) {
        this.turnDriver = driver;
    }

    /** 绑定会话轮级互斥（引擎侧 ChatRunRuntime 的同一把锁）。 */
    public void bindSessionGate(GoalService.SessionGate gate) {
        this.sessionGate = gate;
    }

    /** 已释放的会话轮锁：正常路径由跟随循环收尾释放，起轮阶段的早退分支也走这里。 */
    public void releaseSession(String sessionId) {
        GoalService.SessionGate gate = this.sessionGate;
        if (gate == null || sessionId == null || sessionId.isBlank()){ return; }
        if (!gateHeld.remove(sessionId)){ return; }
        try {
            gate.release(sessionId);
        } catch (RuntimeException e) {
            log.warn("[GOAL] 释放会话轮锁失败 session={}: {}", sessionId, e.toString());
        }
    }

    /** 抢会话轮锁；未绑定（单测/降级）时保持旧行为——不拦。 */
    private boolean acquireSession(String sessionId) {
        GoalService.SessionGate gate = this.sessionGate;
        if (gate == null || sessionId == null || sessionId.isBlank()){ return true; }
        try {
            boolean ok = gate.acquire(sessionId);
            if (ok){ gateHeld.add(sessionId); }
            return ok;
        } catch (RuntimeException e) {
            log.warn("[GOAL] 抢占会话轮锁失败 session={}: {}", sessionId, e.toString());
            return false;
        }
    }

    /** 引擎在跟随位重试支路上重抢会话锁（首次由起轮路径抢，等位期间已还给用户轮）。 */
    public boolean acquireSessionForTurn(String sessionId) {
        return acquireSession(sessionId);
    }

    /**
     * 调度器抢到租约后真正起一轮（在 worker 线程里跑）。
     */
    public void runClaimed(Goal claimed, String owner) {
        Goal goal;
        try {
            goal = query.reload(claimed.getId());
        } catch (IllegalArgumentException e) {
            state.releaseLease(claimed.getId(), owner);
            return;
        }
        if (goal == null || !owner.equals(goal.getLeaseOwner())){ return; }
        if (!GoalService.ACTIVE.contains(goal.getStatus())) {
            state.releaseLease(goalId(goal), owner);
            return;
        }
        if (GoalService.WAITING_APPROVAL.equals(goal.getStatus())
                || GoalService.WAITING_EVENT.equals(goal.getStatus())) {
            // 等待态只能由人工/外部事件推动；调度器不反复抢它。把 next_run_at 清掉，
            // 避免每个节拍都抢一次再原样放回（空转 + 日志噪音）。
            goal.setNextRunAt(null);
            goalMapper.updateById(goal);
            state.releaseLease(goalId(goal), owner);
            return;
        }
        String budget = hardBudgetExceeded(goal);
        if (budget != null) {
            lifecycle.fail(goal, GoalService.FAILED, "budget", budget, null);
            state.releaseLease(goalId(goal), owner);
            return;
        }
        try {
            launchRound(goal);
        } catch (Exception e) {
            log.warn("[GOAL] 起轮失败: goal={} {}", goalId(goal), e.toString());
            markContinueFailed(goal, e.getMessage());
            state.releaseLease(goalId(goal), owner);
        }
    }

    /** 建轮次行 + 生成提示词 + 交给引擎。调用方需持有租约。 */
    private void launchRound(Goal goal) {
        synchronized (state.lockFor(goal.getId())) {
            Goal fresh;
            try {
                fresh = query.reload(goal.getId());
            } catch (IllegalArgumentException e) {
                state.releaseLease(goal);
                return;
            }
            if (!GoalService.ACTIVE.contains(fresh.getStatus())) {
                // 抢到租约之后、起轮之前被用户停止/删除：直接放掉，不再起一轮没人要的。
                state.releaseLease(fresh);
                return;
            }
            try {
                launcher.launchLocked(launcherHost, fresh);
            } catch (RuntimeException e) {
                // 起轮中途炸了（提示词/建行/提交）：会话锁还回去，否则这条会话在租约期内发不出新问题
                releaseSession(fresh.getSessionId());
                throw e;
            }
        }
    }

    /** 后台轮被用户打断/自行失败：目标转 PAUSED（不是终态——回来可续）。 */
    public void markContinueFailed(Goal goal, String reason) {
        if (goal == null){ return; }
        synchronized (state.lockFor(goal.getId())) {
            Goal fresh;
            try {
                fresh = query.reload(goal.getId());
            } catch (IllegalArgumentException e) {
                return;
            }
            if (GoalService.TERMINAL.contains(fresh.getStatus())){ return; }
            // 用户已经先一步停止/删除：不要用「后台轮没起来」把用户的动作覆盖掉。
            if (GoalService.PAUSED.equals(fresh.getStatus()) && !"turn-failed".equals(fresh.getEndReason())) {
                return;
            }
            GoalRound running = roundMapper.runningOf(fresh.getId());
            if (running != null) {
                running.setStatus(GoalRound.FAILED);
                running.setEndedAt(LocalDateTime.now());
                running.setErrorClass(GoalErrorClass.of(reason).name());
                running.setSummary(GoalTexts.clip(reason, MAX_SUMMARY_CHARS));
                roundMapper.updateById(running);
            }
            fresh.setStatus(GoalService.PAUSED);
            fresh.setPhase(GoalPhase.QUEUED);
            fresh.setEndReason("turn-failed");
            fresh.setBlockedReason(GoalTexts.clip(reason, MAX_BLOCKED_CHARS));
            fresh.setErrorClass(GoalErrorClass.of(reason).name());
            fresh.setNextRunAt(null);
            fresh.setOutcomeJson(GoalOutcome.of("FAILED", "turn-failed",
                    reason == null ? "目标轮未正常启动" : reason).toJson());
            goalMapper.updateById(fresh);
            state.releaseLease(fresh);
            state.emitState(fresh, null);
            log.warn("[GOAL] 后台续跑没起来: goal={} {}", fresh.getId(), reason);
        }
    }

    private String budgetNote(Goal goal) {
        double ratio = budgetRatio(goal);
        if (ratio >= settings.softBudgetRatio()) {
            return "预算已用 " + Math.round(ratio * 100) + "%。本轮优先交付可交付部分，"
                    + "在 goal_note 里写清 remaining/gaps；不要开启新的探索分支。";
        }
        return null;
    }

    private String hardBudgetExceeded(Goal goal) {
        if (GoalTexts.nz(goal.getTurnCounter()) >= GoalSettings.MAX_ROUNDS) {
            return "轮次预算已用完（" + GoalSettings.MAX_ROUNDS + " 轮）";
        }
        return null;
    }

    private double budgetRatio(Goal goal) {
        return Math.min(1.0, (double) GoalTexts.nz(goal.getTurnCounter()) / GoalSettings.MAX_ROUNDS);
    }

    private int leaseSeconds() {
        return settings.leaseSeconds();
    }

    private static String goalId(Goal goal) {
        return goal == null ? null : goal.getId();
    }
}
