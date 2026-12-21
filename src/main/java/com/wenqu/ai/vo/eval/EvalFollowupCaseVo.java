package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 追问改写评估的单题明细。 */
@Schema(description = "追问改写评估的单题明细")
public record EvalFollowupCaseVo(
        @Schema(description = "问题原文")
        String question,
        @Schema(description = "期望块数量")
        int expected,
        @Schema(description = "是否实际触发了改写")
        boolean applied,
        @Schema(description = "改写后的问题（未改写为 null）")
        String rewritten,
        @Schema(description = "未改写的原因（已改写为 null）")
        String skipReason,
        @Schema(description = "未改写时的 recall@5")
        Double baselineRecall5,
        @Schema(description = "改写后的 recall@5")
        Double rewriteRecall5) {
}
