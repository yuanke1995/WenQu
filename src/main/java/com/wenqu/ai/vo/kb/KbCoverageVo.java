package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;

/** 单库洞察的问答覆盖率。 */
@Schema(description = "单库洞察的问答覆盖率")
public record KbCoverageVo(
        @Schema(description = "统计期内有检索的问答总数")
        long questions,
        @Schema(description = "其中命中过的条数")
        long withHit,
        @Schema(description = "命中率百分比（保留 1 位小数）")
        double rate) {
}
