package com.wenqu.ai.vo.goal;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 目标收尾结论。 */
@Schema(description = "目标收尾结论（完成/未完成的判定与证据）")
public record GoalOutcomeVo(
        @Schema(description = "结论状态") String state,
        @Schema(description = "结论码") String code,
        @Schema(description = "结论摘要") String summary,
        @Schema(description = "未完成项") List<String> remaining,
        @Schema(description = "核验方式") String verifier,
        @Schema(description = "结论时刻（ISO 字符串）") String at,
        @Schema(description = "核验证据") List<GoalEvidenceItemVo> evidence) {
}
