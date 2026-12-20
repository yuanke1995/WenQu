package com.wenqu.ai.service.sessionapi;

import com.wenqu.ai.dto.DeepActionRequest;
import com.wenqu.ai.dto.DeepStartRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.service.AgentService;
import com.wenqu.ai.service.GoalService;
import com.wenqu.ai.util.RequestUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 深度执行 REST：开始/动作/当前目标/会话目标/事件账本。 */
@Service
@RequiredArgsConstructor
public class DeepWebService {
    private final GoalService goalService;
    private final AgentService agentService;

    public ResultJson<Map<String, Object>> start(DeepStartRequest body) {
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

    public ResultJson<Map<String, Object>> act(String goalId, DeepActionRequest body) {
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

    public ResultJson<Map<String, Object>> pending(String sessionId) {
        return ResultJson.ok(goalService.pending(sessionId, RequestUser.uid()));
    }

    public ResultJson<Map<String, Object>> sessionGoal(String sessionId) {
        Goal goal = goalService.latestGoal(sessionId);
        if (goal == null || clearedRecord(goal)) {
            return ResultJson.ok(Collections.singletonMap("goal", null));
        }
        return ResultJson.ok(goalService.view(goal));
    }

    public ResultJson<List<Map<String, Object>>> goalEvents(String sessionId, String goalId, long afterId) {
        return ResultJson.ok(goalService.goalEvents(sessionId, RequestUser.uid(), goalId, afterId));
    }

    private static boolean clearedRecord(Goal goal) {
        return GoalService.CANCELLED.equals(goal.getStatus()) && "cleared".equals(goal.getEndReason());
    }
}
