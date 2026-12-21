package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 对比计数。 */
@Schema(description = "对比计数")
public record AgentEvalCompareCountsVo(
        @Schema(description = "有变化的用例数（不含持平与删除）")
        int changed,
        @Schema(description = "分数下降 ≥1 的用例数")
        int worse,
        @Schema(description = "分数上升 ≥1 的用例数")
        int better,
        @Schema(description = "A 通过但 B 失败的用例数（最需关注）")
        int onlyBFailed) {
}
