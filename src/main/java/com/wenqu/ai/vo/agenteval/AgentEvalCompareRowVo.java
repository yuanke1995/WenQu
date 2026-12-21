package com.wenqu.ai.vo.agenteval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 两次运行逐用例对比行。 */
@Schema(description = "两次运行逐用例对比行")
public record AgentEvalCompareRowVo(
        @Schema(description = "用例 ID")
        String caseId,
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "A 运行得分（用例不在 A 中为 null）")
        Double aScore,
        @Schema(description = "B 运行得分")
        Double bScore,
        @Schema(description = "B 减 A 的分差（任一侧为空则为 null）")
        Double delta,
        @Schema(description = "A 是否通过")
        boolean aPassed,
        @Schema(description = "B 是否通过")
        boolean bPassed,
        @Schema(description = "判定：new=B 新增用例 removed=B 已删除用例 onlyBFailed=A 过 B 挂 worse=变差 better=变好 flat=持平")
        String verdict,
        @Schema(description = "失败原因（两侧取有值的一方）")
        String note) {
}
