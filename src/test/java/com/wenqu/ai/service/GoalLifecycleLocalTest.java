package com.wenqu.ai.service;

import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.service.goal.GoalService;

/**
 * 目标生命周期真实 MySQL 集成测试：pause → resume → edit → cancel → deleteRecord
 * 每一步都落真表再读回，锁住「状态机与列更新」不回退（S1-4）。
 */
class GoalLifecycleLocalTest {

    @Test
    void lifecycleTransitionsPersist() throws Exception {
        assumeTrue(GoalLifecycleTestSupport.canConnect(), "本机 MySQL 不可达，跳过本地集成测试");
        String db = "wenqu_goal_it_" + System.currentTimeMillis();
        try {
            GoalLifecycleTestSupport.Ctx ctx = GoalLifecycleTestSupport.open(db);
            verifyOwnershipGateAndNewSessionStart(ctx);
        } finally {
            GoalLifecycleTestSupport.dropDatabase(db);
        }
    }

    private static void verifyOwnershipGateAndNewSessionStart(GoalLifecycleTestSupport.Ctx ctx) throws Exception {
        String goalId = UUID.randomUUID().toString().replace("-", "");
        GoalLifecycleTestSupport.seedGoal(ctx.goalMapper(), goalId);

        // 他人会话：归属门禁必须挡住，且不能落下目标行
        doThrow(new BizException(403, "无权访问该会话"))
                .when(ctx.sessionService()).ensureOwnedOrCreate("s-foreign", "u-life");
        assertThatThrownBy(() -> ctx.service().start("s-foreign", "u-life", null, "越权目标", null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("无权访问");
        assertThat(GoalLifecycleTestSupport.goalCountForSession(ctx.goalMapper(), "s-foreign")).isZero();

        // 新会话直接 /deep：会话行必须由发起人兜底建好，不能留给后台目标轮落成 system
        ctx.service().start("s-new-deep", "u-life", null, "新会话直接开始", null);
        verify(ctx.sessionService()).ensureOwnedOrCreate("s-new-deep", "u-life");
        assertThat(GoalLifecycleTestSupport.goalUserIdForSession(ctx.goalMapper(), "s-new-deep"))
                .isEqualTo("u-life");

        verifyLifecycleTransitions(ctx, goalId);
    }

    private static void verifyLifecycleTransitions(GoalLifecycleTestSupport.Ctx ctx, String goalId) throws Exception {
        GoalService service = ctx.service();
        service.pause(goalId, "u-life", null);
        assertThat(ctx.goalMapper().selectById(goalId).getStatus()).isEqualTo(GoalService.PAUSED);
        assertThat(ctx.goalMapper().selectById(goalId).getEndReason()).isEqualTo("stopped");

        service.resume(goalId, "u-life", null);
        Goal resumed = ctx.goalMapper().selectById(goalId);
        assertThat(resumed.getStatus()).isEqualTo(GoalService.RUNNING);
        assertThat(resumed.getNextRunAt()).isNotNull();

        service.edit(goalId, "u-life", "整理材料并出报告", null);
        Goal edited = ctx.goalMapper().selectById(goalId);
        assertThat(edited.getObjective()).isEqualTo("整理材料并出报告");
        assertThat(edited.getObjectiveVersion()).isEqualTo(1);

        service.cancel(goalId, "u-life", null);
        assertThat(ctx.goalMapper().selectById(goalId).getStatus()).isEqualTo(GoalService.CANCELLED);

        service.deleteRecord(goalId, "u-life", null);
        Goal cleared = ctx.goalMapper().selectById(goalId);
        assertThat(cleared.getEndReason()).isEqualTo("cleared");
        String[] raw = GoalLifecycleTestSupport.rawGoalRow(ctx.dbUrl(), goalId);
        assertThat(raw[0]).isEqualTo(GoalService.CANCELLED);
        assertThat(raw[1]).isEqualTo("cleared");
    }
}
