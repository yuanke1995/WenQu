package com.wenqu.ai.service.goal;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.agent.goal.GoalPromptBuilder;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.SessionEvent;
import com.wenqu.ai.vo.goal.GoalEventVo;
import com.wenqu.ai.vo.goal.GoalPendingVo;
import com.wenqu.ai.vo.goal.GoalVo;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import com.wenqu.ai.service.session.SessionEventService;

/**
 * 目标的只读查询与上下文装配（从 {@link GoalService} 抽出）。
 */
@Slf4j
final class GoalQueryRuntime {

    private final GoalMapper goalMapper;
    private final GoalViewAssembler viewAssembler;
    private final SessionEventService sessionEventService;
    private final GoalPromptBuilder promptBuilder;

    GoalQueryRuntime(GoalMapper goalMapper, GoalViewAssembler viewAssembler,
                     SessionEventService sessionEventService, GoalPromptBuilder promptBuilder) {
        this.goalMapper = goalMapper;
        this.viewAssembler = viewAssembler;
        this.sessionEventService = sessionEventService;
        this.promptBuilder = promptBuilder;
    }

    public Goal currentGoal(String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        try {
            Goal goal = goalMapper.selectOne(new LambdaQueryWrapper<Goal>()
                    .eq(Goal::getSessionId, sessionId)
                    .in(Goal::getStatus, GoalService.CURRENT)
                    .orderByDesc(Goal::getCreatedAt)
                    .last("limit 1"));
            return GoalTexts.normalize(goal);
        } catch (Exception e) {
            log.warn("[GOAL] 当前目标查询失败: session={} {}", sessionId, e.getMessage());
            return null;
        }
    }

    Goal latestGoal(String sessionId) {
        return viewAssembler.latestGoal(sessionId);
    }

    Goal get(String goalId) {
        return GoalTexts.normalize(goalId == null ? null : goalMapper.selectById(goalId));
    }

    Goal reload(String goalId) {
        Goal fresh = GoalTexts.normalize(goalMapper.selectById(goalId));
        if (fresh == null){ throw new IllegalArgumentException("目标不存在"); }
        return fresh;
    }

    Goal own(String goalId, String uid) {
        Goal goal = get(goalId);
        if (goal == null){ throw new IllegalArgumentException("目标不存在"); }
        if (uid != null && !uid.isBlank() && goal.getUserId() != null
                && !goal.getUserId().equals(uid)) {
            throw new IllegalStateException("只有发起人可以操作这条目标");
        }
        return goal;
    }

    /** 当前目标（恢复端点用）。 */
    GoalPendingVo pending(String sessionId, String uid) {
        return viewAssembler.pending(sessionId, currentGoal(sessionId));
    }

    List<GoalEventVo> goalEvents(String sessionId, String userId, String goalId) {
        return goalEvents(sessionId, userId, goalId, 0);
    }

    List<GoalEventVo> goalEvents(String sessionId, String userId, String goalId, long afterId) {
        List<SessionEvent> rows = sessionEventService.listByGoalAfter(sessionId, userId, goalId, afterId, 0);
        List<GoalEventVo> out = new ArrayList<>();
        for (SessionEvent e : rows) {
            out.add(new GoalEventVo(
                    e.getId(),
                    e.getType(),
                    e.getTurnId(),
                    e.getPayload(),
                    e.getCreatedAt() == null ? null : e.getCreatedAt().toString()));
        }
        return out;
    }

    GoalVo view(Goal goal) {
        return viewAssembler.view(goal);
    }

    boolean isStale(Goal goal) {
        return viewAssembler.isStale(goal);
    }

    /** 用户交互轮拼进模型输入的一句目标上下文；没有当前目标时返回空串。 */
    String contextNoteFor(String sessionId) {
        Goal goal = currentGoal(sessionId);
        return goal == null ? "" : promptBuilder.contextNote(goal);
    }

    GoalContinuation continuation(Goal goal) {
        return GoalTexts.continuationOf(goal);
    }
}
