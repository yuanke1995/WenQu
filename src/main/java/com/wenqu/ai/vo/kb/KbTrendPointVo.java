package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 单库洞察的按天命中/未命中。 */
@Schema(description = "单库洞察的按天命中/未命中")
public record KbTrendPointVo(
        @Schema(description = "日期（yyyy-MM-dd）")
        String date,
        @Schema(description = "当天命中条数")
        long hit,
        @Schema(description = "当天未命中条数")
        long miss) {
}
