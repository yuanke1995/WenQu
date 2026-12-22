package com.wenqu.ai.vo.agenteval;

import java.util.List;
import java.util.Map;
import io.swagger.v3.oas.annotations.media.Schema;

/** 智能体评测总览。 */
@Schema(description = "智能体评测总览")
public record AgentEvalSummaryVo(
        @Schema(description = "可见智能体逐行状态")
        List<AgentEvalSummaryRowVo> agents,
        @Schema(description = "门禁状态分布（状态 → 智能体数）")
        Map<String, Integer> distribution,
        @Schema(description = "已建套件的智能体数")
        int suiteCount,
        @Schema(description = "智能体总数")
        int agentCount,
        @Schema(description = "门禁不通过的智能体数")
        int belowCount,
        @Schema(description = "平均通过率（无成功运行为 null）")
        Double avgPassRate,
        @Schema(description = "平均通过率变化（与各自上一次成功运行比）")
        Double avgPassRateDelta,
        @Schema(description = "本周运行次数")
        long weekRuns,
        @Schema(description = "近 6 周通过率趋势")
        List<AgentEvalTrendPointVo> trend,
        @Schema(description = "最近回归（最多 3 条）")
        List<AgentEvalRecentRunVo> recentRuns,
        @Schema(description = "待办（最多 5 条）")
        List<AgentEvalTodoVo> todos) {
}
