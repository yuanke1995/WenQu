package com.wenqu.ai.vo.quota;

import io.swagger.v3.oas.annotations.media.Schema;

/** 近 7 天 429 拒绝按维度归因的汇总行。 */
@Schema(description = "近 7 天 429 拒绝按维度汇总")
public record QuotaDenialSummaryVo(
        @Schema(description = "配额维度（rate.chat / concurrency.run …）；无法归因的记 other")
        String dimension,
        @Schema(description = "拒绝次数")
        long count
) {
}
