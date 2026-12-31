package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** /v1/me 单个配额维度自检行：上限 / 已用 / 剩余 / 重置时间 / 来源。 */
@Schema(description = "/v1/me 单个配额维度：上限、已用、剩余、重置时间与来源。")
public record OpenApiMeQuotaVo(
        @Schema(description = "维度（rate.chat / rate.embedding / rate.retrieval / rate.kbWrite / "
                + "rate.workflowRun / rate.upload / concurrency.run / concurrency.workflow / suspended.run）")
        String dimension,
        @Schema(description = "上限；0=不限")
        int limit,
        @Schema(description = "窗口秒数（仅速率维度有值）")
        Integer windowSeconds,
        @Schema(description = "已用")
        long used,
        @Schema(description = "剩余")
        long remaining,
        @Schema(description = "窗口重置时间（ISO-8601；仅速率维度且存在窗口时有值）")
        String resetAt,
        @Schema(description = "来源：platform / tenant / subject；unavailable=速率计数暂不可查")
        String source
) {
}
