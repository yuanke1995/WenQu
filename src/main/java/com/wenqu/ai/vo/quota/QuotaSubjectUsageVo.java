package com.wenqu.ai.vo.quota;

import io.swagger.v3.oas.annotations.media.Schema;

/** 配额总览里的单个主体用量。 */
@Schema(description = "配额总览里的单个主体用量")
public record QuotaSubjectUsageVo(
        @Schema(description = "主体类型：user / api_key / share / system")
        String subjectType,
        @Schema(description = "主体 ID")
        String subjectId,
        @Schema(description = "当前活跃并发 Run")
        int concurrencyUsed,
        @Schema(description = "并发上限；0=不限")
        int concurrencyLimit,
        @Schema(description = "并发上限来源：platform / tenant / subject")
        String concurrencySource,
        @Schema(description = "当前挂起 Run")
        int suspendedUsed,
        @Schema(description = "挂起上限；0=不限")
        int suspendedLimit,
        @Schema(description = "挂起上限来源")
        String suspendedSource
) {
}
