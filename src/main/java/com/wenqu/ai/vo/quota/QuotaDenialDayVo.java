package com.wenqu.ai.vo.quota;

import io.swagger.v3.oas.annotations.media.Schema;

/** 429 拒绝按日汇总（柱状图一行）。 */
@Schema(description = "429 拒绝按日汇总")
public record QuotaDenialDayVo(
        @Schema(description = "日期（yyyy-MM-dd）")
        String day,
        @Schema(description = "当日拒绝次数")
        long count
) {
}
