package com.wenqu.ai.service.sessionapi;

import com.wenqu.ai.dto.DeepActionRequest;
import com.wenqu.ai.dto.DeepStartRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.service.agents.AgentService;
import com.wenqu.ai.service.goal.GoalService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.goal.GoalEventVo;
import com.wenqu.ai.vo.goal.GoalPendingVo;
import com.wenqu.ai.vo.goal.GoalVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 深度执行 REST：开始/动作/当前目标/会话目标/事件账本。 */
@Service
@RequiredArgsConstructor
public class DeepWebService {
    private final GoalService goalService;
    private final AgentService agentService;

    public ResultJson<GoalVo> start(DeepStartRequest body) {
        String uid = RequestUser.uid();
        String sessionId = body == null ? null : body.getSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            return ResultJson.error("缺少 sessionId");
        }
        try {
            String agentId = body.getAgentId();
            if (agentId == null || agentId.isBlank()) {
                var def = agentService.defaultAgent();
                agentId = def == null ? null : def.getId();
            }
            Goal goal = goalService.start(sessionId, uid, agentId, body.getObjective(), null);
            return ResultJson.ok(goalService.view(goal), "目标已开始");
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson<GoalVo> act(String goalId, DeepActionRequest body) {
        String uid = RequestUser.uid();
        String action = body == null ? null : body.getAction();
        try {
            Goal goal = switch (action == null ? "" : action) {
                case "pause" -> goalService.pause(goalId, uid, null);
                case "resume" -> goalService.resume(goalId, uid, null);
                case "edit", "update" -> goalService.edit(goalId, uid,
                        body == null ? null : body.getObjective(), null);
                case "cancel" -> goalService.cancel(goalId, uid, null);
                case "delete" -> goalService.deleteRecord(goalId, uid, null);
                default -> throw new IllegalArgumentException("未知动作：" + action);
            };
            return ResultJson.ok(goalService.view(goal));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResultJson.error(e.getMessage());
        }
    }

    public ResultJson<GoalPendingVo> pending(String sessionId) {
        return ResultJson.ok(goalService.pending(sessionId, RequestUser.uid()));
    }

    public ResultJson<GoalPendingVo> sessionGoal(String sessionId) {
        Goal goal = goalService.latestGoal(sessionId);
        if (goal == null || clearedRecord(goal)) {
            return ResultJson.ok(new GoalPendingVo(null));
        }
        return ResultJson.ok(new GoalPendingVo(goalService.view(goal)));
    }

    public ResultJson<List<GoalEventVo>> goalEvents(String sessionId, String goalId, long afterId) {
        return ResultJson.ok(goalService.goalEvents(sessionId, RequestUser.uid(), goalId, afterId));
    }

    private static boolean clearedRecord(Goal goal) {
        return GoalService.CANCELLED.equals(goal.getStatus()) && "cleared".equals(goal.getEndReason());
    }
}
