package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 两次运行逐题对比行。 */
@Schema(description = "两次运行逐题对比行")
public record EvalCompareRowVo(
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "A 运行的首个命中排名（0=未命中）")
        int aRank,
        @Schema(description = "B 运行的首个命中排名（0=未命中）")
        int bRank,
        @Schema(description = "A 运行的 recall@5")
        double aRecall5,
        @Schema(description = "B 运行的 recall@5")
        double bRecall5,
        @Schema(description = "判定：better=变好 worse=变差 flat=持平")
        String verdict,
        @Schema(description = "失败原因（两侧取有值的一方）")
        String note) {
}
