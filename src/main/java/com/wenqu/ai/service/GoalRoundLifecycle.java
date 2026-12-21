package com.wenqu.ai.service;

import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 目标轮收尾、用户轮插话与自动接上（从 {@link GoalService} 抽出）。
 */
@Slf4j
final class GoalRoundLifecycle {

    private final GoalMapper goalMapper;
    private final GoalRoundMapper roundMapper;
    private final GoalRoundSettler settler;
    private final GoalTerminalWriter terminalWriter;
    private final GoalAbortGuard abortGuard;
    private final GoalStateRuntime state;
    private final GoalQueryRuntime query;

    /** 收尾协作者需要回填给本类的动作（发帧/放租约/读目标/同一把锁）。 */
    private final GoalRoundSettler.Host settlerHost = new GoalRoundSettler.Host() {
        @Override
        public Goal get(String goalId) {
            return query.get(goalId);
        }

        @Override
        public void emitState(Goal goal, RunChannel channel) {
            state.emitState(goal, channel);
        }

        @Override
        public void releaseLease(Goal goal) {
            state.releaseLease(goal);
        }

        @Override
        public GoalTerminalWriter.SideEffects fx() {
            return state.terminalFx();
        }

        @Override
        public void onUserTurnEnd(String sessionId, String userId, String endedTurnId) {
            GoalRoundLifecycle.this.onUserTurnEnd(sessionId, userId, endedTurnId);
        }

        @Override
        public ReentrantLock lockFor(String id) {
            return state.lockFor(id);
        }
    };

    GoalRoundLifecycle(GoalMapper goalMapper, GoalRoundMapper roundMapper, GoalRoundSettler settler,
                       GoalTerminalWriter terminalWriter, GoalAbortGuard abortGuard,
                       GoalStateRuntime state, GoalQueryRuntime query) {
        this.goalMapper = goalMapper;
        this.roundMapper = roundMapper;
        this.settler = settler;
        this.terminalWriter = terminalWriter;
        this.abortGuard = abortGuard;
        this.state = state;
        this.query = query;
    }

    /** 一轮收尾（引擎在跟随循环里调）。记账 → 判完成/受阻 → 核验 → 排下一轮。 */
    public void onRoundSettled(String sessionId, String userId, String turnId, long machineMs,
                               int toolCalls, RunChannel channel, String answer, boolean healthy,
                               boolean stopped, String failure) {
        settler.settle(new GoalRoundSettler.SettleCtx(settlerHost, sessionId, userId, turnId, machineMs,
                toolCalls, channel, answer, healthy, stopped, failure, null, null));
    }

    /**
     * 用户自己那一轮开跑时调用：后台目标轮还在飞就让位（用户优先），目标转暂停。
     * <p>没有在飞的目标轮就不动——目标在队列里等调度，不需要为用户的一句话让位。
     */
    public boolean noteUserTurn(String sessionId, String uid, RunChannel channel) {
        Goal goal = query.currentGoal(sessionId);
        if (goal == null || !GoalService.ACTIVE.contains(goal.getStatus())){ return false; }
        if (roundMapper.runningOf(goal.getId()) == null){ return false; }
        synchronized (state.lockFor(goal.getId())) {
            goal = query.reload(goal.getId());
            if (!GoalService.ACTIVE.contains(goal.getStatus())){ return false; }
            // 先落「叫停」标记再喊 interrupt：interrupt 是协作式的，轮挂在一张审批卡上时
            // 框架那边没有活着的 run 可打断；跟随循环靠这个标记在下一拍退出。
            abortGuard.markRunningRoundAborted(goal);
            abortGuard.interruptRunningGoalTurn(goal);
            goal.setStatus(GoalService.PAUSED);
            goal.setPhase(GoalPhase.QUEUED);
            goal.setEndReason("preempted");
            goal.setNextRunAt(null);
            goalMapper.updateById(goal);
            state.releaseLease(goal);
            state.emitState(goal, channel);
            log.info("[GOAL] 用户插话，目标循环让位转暂停: goal={}", goal.getId());
            return true;
        }
    }

    /**
     * 用户那一轮收尾后接上目标（不再直接起轮，只把下一轮时间拨到现在，由调度器接手）。
     * <p>让位停下的目标在这里自动恢复，用户不必手动点继续。
     */
    public void onUserTurnEnd(String sessionId, String uid, String endedTurnId) {
        Goal goal = query.currentGoal(sessionId);
        if (goal == null){ return; }
        synchronized (state.lockFor(goal.getId())) {
            goal = query.reload(goal.getId());
            if (goal == null){ return; }
            boolean preempted = GoalService.PAUSED.equals(goal.getStatus())
                    && "preempted".equals(goal.getEndReason());
            if (preempted) {
                goal.setStatus(GoalService.RUNNING);
                goal.setPhase(GoalPhase.QUEUED);
                goal.setEndReason(null);
                log.info("[GOAL] 用户那一轮结束，目标自动接上: goal={}", goal.getId());
            }
            // 只有「在跑/已入队」的目标才接下一轮；用户自己停的、受阻的、无进展停下的都不许被
            // 一次普通聊天悄悄恢复——那会把用户的刹车撤销掉。
            if (!GoalService.RUNNING.equals(goal.getStatus()) && !GoalService.QUEUED.equals(goal.getStatus())) {
                return;
            }
            if (goal.getNextRunAt() == null && roundMapper.runningOf(goal.getId()) == null) {
                goal.setNextRunAt(LocalDateTime.now());
            }
            goalMapper.updateById(goal);
            state.releaseLease(goal);
            state.emitState(goal, null);
        }
    }

    void fail(Goal goal, String status, String reason, String detail, RunChannel channel) {
        terminalWriter.fail(new GoalTerminalWriter.FailCtx(
                goal, status, reason, detail, channel, state.terminalFx()));
    }
}
