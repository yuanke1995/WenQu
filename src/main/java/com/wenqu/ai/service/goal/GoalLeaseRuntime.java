package com.wenqu.ai.service.goal;

import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.model.Goal;

/**
 * 目标租约的抢占、续租与崩溃恢复委托（从 {@link GoalService} 抽出）。
 */
final class GoalLeaseRuntime {

    private final GoalLeaseReclaimer reclaimer;
    private final GoalStateRuntime state;
    private final GoalQueryRuntime query;

    /** 回收协作者需要回填的动作（发帧/放租约/加锁/重读）。 */
    private final GoalLeaseReclaimer.Host host = new GoalLeaseReclaimer.Host() {
        @Override
        public void emitState(Goal goal, RunChannel channel) {
            state.emitState(goal, channel);
        }

        @Override
        public void releaseLease(Goal goal) {
            state.releaseLease(goal);
        }

        @Override
        public void releaseLease(String goalId, String owner) {
            state.releaseLease(goalId, owner);
        }

        @Override
        public ReentrantLock lockFor(String id) {
            return state.lockFor(id);
        }

        @Override
        public Goal reload(String goalId) {
            return query.reload(goalId);
        }
    };

    GoalLeaseRuntime(GoalLeaseReclaimer reclaimer, GoalStateRuntime state, GoalQueryRuntime query) {
        this.reclaimer = reclaimer;
        this.state = state;
        this.query = query;
    }

    /** 抢一批可调度的目标（条件 UPDATE，affected=1 才算抢到）。 */
    public List<Goal> claimReady(String owner, int limit) {
        return reclaimer.claimReady(owner, limit);
    }

    /** 续租：调度器每跳续一次，进程卡住时租约自然过期。 */
    public void renewLeases(String owner) {
        reclaimer.renewLeases(owner);
    }

    /** 回收过期租约：崩溃/换副本后把「有人拿着租约但心跳断了」的目标重新接管。 */
    public void recoverExpiredLeases(String owner) {
        reclaimer.recoverExpiredLeases(host, owner);
    }
}
