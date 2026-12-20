package com.wenqu.ai.vo.kb;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 知识库概览（汇总 + 逐库行）。 */
@Schema(description = "知识库概览（汇总 + 逐库行）")
public record KbOverviewVo(
        @Schema(description = "汇总统计")
        KbOverviewStatsVo stats,
        @Schema(description = "逐库概览行")
        List<KbOverviewRowVo> knowledgeBases) {
}
