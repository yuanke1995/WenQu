package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 总览趋势点（按运行时间正序）。 */
@Schema(description = "总览趋势点（按运行时间正序）")
public record EvalTrendPointVo(
        @Schema(description = "运行 ID")
        String runId,
        @Schema(description = "运行时间")
        LocalDateTime time,
        @Schema(description = "运行状态")
        String status,
        @Schema(description = "触发方式")
        String trigger,
        @Schema(description = "该次运行的 recall@5")
        Object recall5,
        @Schema(description = "该次运行的 MRR")
        Object mrr,
        @Schema(description = "该次运行的命中率")
        Object hitRate,
        @Schema(description = "该次运行的 nDCG@10")
        Object ndcg10) {
}
