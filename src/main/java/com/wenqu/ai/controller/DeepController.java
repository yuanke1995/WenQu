package com.wenqu.ai.controller;

import com.wenqu.ai.dto.DeepActionRequest;
import com.wenqu.ai.dto.DeepStartRequest;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.security.Permission;
import com.wenqu.ai.service.sessionapi.DeepWebService;
import com.wenqu.ai.vo.goal.GoalEventVo;
import com.wenqu.ai.vo.goal.GoalPendingVo;
import com.wenqu.ai.vo.goal.GoalVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 深度执行 REST（内部仍是目标实体）。 */
@RestController
@RequestMapping("/api/ai/chat")
@RequiredArgsConstructor
@Tag(name = "深度执行", description = "目标模式深度执行：开始/动作/当前目标/过程账本")
public class DeepController {
    private final DeepWebService deepWebService;

    @Operation(summary = "开始深度执行", description = "把一件事交给目标模式：{sessionId,objective}。建行即入队，"
            + "由调度器起轮；助手提交的证据通过核验后才自动停下。同会话已有未结束目标时拒绝（先改它、继续它或删除它）。")
    @Permission("chat:goal")
    @PostMapping("/deep")
    public ResultJson<GoalVo> start(@RequestBody DeepStartRequest body) {
        return deepWebService.start(body);
    }

    @Operation(summary = "深度执行动作", description = "pause=停止（可再继续）；resume=继续；"
            + "edit=改目标原文（{objective}）；cancel=取消；delete=删除记录。")
    @Permission("chat:goal")
    @PostMapping("/deep/{goalId}")
    public ResultJson<GoalVo> act(@PathVariable("goalId") String goalId,
                                               @RequestBody DeepActionRequest body) {
        return deepWebService.act(goalId, body);
    }

    @Operation(summary = "当前深度执行", description = "按会话取当前目标（目标条回显与恢复用）。")
    @Permission("chat:goal")
    @GetMapping("/deep/pending")
    public ResultJson<GoalPendingVo> pending(@RequestParam("sessionId") String sessionId) {
        return deepWebService.pending(sessionId);
    }

    @Operation(summary = "会话当前/最近深度执行", description = "会话目标回显：当前/最近一条目标（读 DB）。")
    @Permission("chat:goal")
    @GetMapping("/session/{sessionId}/deep")
    public ResultJson<GoalPendingVo> sessionGoal(@PathVariable("sessionId") String sessionId) {
        return deepWebService.sessionGoal(sessionId);
    }

    @Operation(summary = "深度执行过程账本", description = "按 goal_id 聚合的事件；afterId 用于断线增量读取。")
    @Permission("chat:goal")
    @GetMapping("/session/{sessionId}/deep/events")
    public ResultJson<List<GoalEventVo>> goalEvents(
            @PathVariable("sessionId") String sessionId,
            @RequestParam("goalId") String goalId,
            @RequestParam(value = "afterId", required = false, defaultValue = "0") long afterId) {
        return deepWebService.goalEvents(sessionId, goalId, afterId);
    }
}
