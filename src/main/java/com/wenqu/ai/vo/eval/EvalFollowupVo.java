package com.wenqu.ai.vo.eval;

import java.util.List;
import java.util.Map;
import io.swagger.v3.oas.annotations.media.Schema;

/** 追问改写评估结果（基线 vs 改写 两组指标）。 */
@Schema(description = "追问改写评估结果（基线 vs 改写）")
public record EvalFollowupVo(
        @Schema(description = "评估所用会话 ID")
        String sessionId,
        @Schema(description = "参与评估的用例数")
        int caseCount,
        @Schema(description = "实际触发改写的题数")
        int appliedCount,
        @Schema(description = "改写平均耗时（毫秒；未改写为 0）")
        long avgRewriteMs,
        @Schema(description = "未改写的指标组（recall@5/MRR 等）")
        Map<String, Double> baseline,
        @Schema(description = "改写后的指标组")
        Map<String, Double> rewrite,
        @Schema(description = "改写相对未改写的 recall@5 差值（正=变好）")
        double deltaRecall5,
        @Schema(description = "逐题明细")
        List<EvalFollowupCaseVo> cases) {
}
