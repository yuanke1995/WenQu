package com.wenqu.ai.vo.quota;

import io.swagger.v3.oas.annotations.media.Schema;

/** 平台默认配额一行（热更可调）：维度 + 主体类型（速率维为 null）+ 上限 + 窗口。 */
@Schema(description = "平台默认配额一行")
public record QuotaDefaultRowVo(
        @Schema(description = "配额维度：rate.chat / concurrency.run / suspended.run / allowance.share.turns …")
        String dimension,
        @Schema(description = "主体类型：user / api_key / system / share / tenant；速率与单父轮维度为 null")
        String subjectType,
        @Schema(description = "平台默认上限；0=不限")
        int limit,
        @Schema(description = "窗口秒数（仅速率维度有值）")
        Integer windowSeconds
) {
}
