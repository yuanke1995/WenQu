package com.wenqu.ai.service;

import java.time.LocalDateTime;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import org.junit.jupiter.api.Test;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalRound;
import com.wenqu.ai.service.goal.GoalService;

/**
 * 目标轮「叫停」与「起轮让位」的真实 MySQL 集成测试。
 *
 * <p>锁住三条线上事故的回归面：
 * <ol>
 *   <li>取消后目标轮还在跑、还能提交完成申请、还能交付产物；</li>
 *   <li>用户插话（让位）后旧轮不停；</li>
 *   <li>用户轮占着会话时，目标轮仍然建轮次行白涨轮号。</li>
 * </ol>
 */
class GoalTurnGuardLocalTest {

    @Test
    void cancelGuardAndSessionGate() throws Exception {
        assumeTrue(GoalTurnGuardTestSupport.canConnect(), "本机 MySQL 不可达，跳过本地集成测试");
        String db = "wenqu_goal_guard_it_" + System.currentTimeMillis();
        try {
            GoalTurnGuardTestSupport.Ctx ctx = GoalTurnGuardTestSupport.open(db);
            verifyCancelSemantics(ctx);
            verifyWritesBlockedAndPreemption(ctx);
            verifyBusySessionGatesTurnLaunch(ctx);
        } finally {
            GoalTurnGuardTestSupport.dropDatabase(db);
        }
    }

    private static void verifyCancelSemantics(GoalTurnGuardTestSupport.Ctx ctx) throws Exception {
        GoalService service = ctx.service();
        // ---- 1. 进行中的轮不算「被叫停」；取消之后同一轮必须判为叫停 ----
        String goalId = GoalTurnGuardTestSupport.seedGoal(ctx.goalMapper(), "s-guard",
                GoalService.RUNNING, "EXECUTING");
        String turnId = GoalService.GOAL_TURN_ID_PREFIX + goalId + ":1";
        GoalTurnGuardTestSupport.seedRunningRound(ctx.roundMapper(), goalId, turnId);
        assertThat(service.goalTurnAborted(turnId)).isFalse();
        assertThat(service.goalTurnAborted("plain-user-turn")).isFalse();

        // 1b. 正常收尾窗口：轮次已 SETTLED、目标已排下一轮/已完成——这不是叫停，
        //     收尾时的产物交付必须照常（线上两轮产物就是在这里被误丢的）。
        GoalRound settled = ctx.roundMapper().byTurnId(turnId);
        settled.setStatus("SETTLED");
        ctx.roundMapper().updateById(settled);
        Goal nextRound = ctx.goalMapper().selectById(goalId);
        nextRound.setPhase(GoalService.QUEUED);
        ctx.goalMapper().updateById(nextRound);
        service.clearTurnAbort(turnId);
        assertThat(service.goalTurnAborted(turnId)).isFalse();

        Goal achieved = ctx.goalMapper().selectById(goalId);
        achieved.setStatus(GoalService.ACHIEVED);
        achieved.setPhase("DONE");
        ctx.goalMapper().updateById(achieved);
        service.clearTurnAbort(turnId);
        assertThat(service.goalTurnAborted(turnId)).isFalse();

        // 再把这一轮恢复成在跑，验证取消判定
        Goal back = ctx.goalMapper().selectById(goalId);
        back.setStatus(GoalService.RUNNING);
        back.setPhase("EXECUTING");
        ctx.goalMapper().updateById(back);
        GoalRound again = ctx.roundMapper().byTurnId(turnId);
        again.setStatus(GoalRound.RUNNING);
        ctx.roundMapper().updateById(again);

        service.cancel(goalId, "u-guard", null);
        assertThat(service.goalTurnAborted(turnId)).isTrue();

        // ---- 2. 取消之后：完成申请与目标进展都写不进去 ----
        assertThat(service.recordProposal(new GoalService.Proposal(turnId, "完成了", "[]", "[]", false, null)))
                .contains("未记录");
        assertThat(ctx.roundMapper().byTurnId(turnId).getProposalJson()).isNull();
        assertThat(service.recordNote(
                new GoalService.NoteRecord(turnId, "[\"a\"]", "[]", "[]", "DELIVER", "写完了", "[]")))
                .contains("目标已结束");
    }

    private static void verifyWritesBlockedAndPreemption(GoalTurnGuardTestSupport.Ctx ctx) throws Exception {
        GoalService service = ctx.service();
        // ---- 3. 用户插话让位：目标转暂停，且这一轮立刻判为叫停 ----
        String goal2 = GoalTurnGuardTestSupport.seedGoal(ctx.goalMapper(), "s-preempt",
                GoalService.RUNNING, "EXECUTING");
        String turn2 = GoalService.GOAL_TURN_ID_PREFIX + goal2 + ":1";
        GoalTurnGuardTestSupport.seedRunningRound(ctx.roundMapper(), goal2, turn2);
        assertThat(service.preemptForUserTurn("s-preempt", "u-guard")).isTrue();
        assertThat(ctx.goalMapper().selectById(goal2).getStatus()).isEqualTo(GoalService.PAUSED);
        assertThat(ctx.goalMapper().selectById(goal2).getEndReason()).isEqualTo("preempted");
        assertThat(service.goalTurnAborted(turn2)).isTrue();
    }

    private static void verifyBusySessionGatesTurnLaunch(GoalTurnGuardTestSupport.Ctx ctx) throws Exception {
        GoalService service = ctx.service();
        // ---- 4. 会话被占：目标轮让位，不建轮次行、不涨轮号 ----
        String waitId = GoalTurnGuardTestSupport.seedGoal(ctx.goalMapper(), "s-busy",
                GoalService.RUNNING, "QUEUED");
        // 起轮驱动绑成空实现：这一分支应当在「抢锁失败」就返回，根本走不到提交
        service.bindTurnDriver((g, input, n) -> {
            throw new AssertionError("会话被占时不应提交目标轮");
        });
        service.bindSessionGate(new GoalService.SessionGate() {
            @Override
            public boolean acquire(String sessionId) {
                return false;
            }

            @Override
            public void release(String sessionId) {
            }
        });
        service.runClaimed(ctx.goalMapper().selectById(waitId), "owner-test");
        assertThat(ctx.roundMapper().maxN(waitId)).isZero();
        Goal deferred = ctx.goalMapper().selectById(waitId);
        assertThat(deferred.getTurnCounter()).isZero();
        assertThat(deferred.getNextRunAt()).isAfter(LocalDateTime.now());
    }
}
