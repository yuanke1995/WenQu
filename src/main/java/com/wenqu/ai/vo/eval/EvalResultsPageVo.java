package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

/** 逐题结果分页（含该组名与期望块标题对照）。 */
@Schema(description = "逐题结果分页（含该组名与期望块标题对照）")
public record EvalResultsPageVo(
        @Schema(description = "总条数")
        long total,
        @Schema(description = "页码（从 1 起）")
        int page,
        @Schema(description = "每页条数（上限 500）")
        int size,
        @Schema(description = "参数组名")
        String group,
        @Schema(description = "本页结果")
        List<EvalResultRowVo> rows,
        @Schema(description = "期望块 ID → 标题对照")
        Map<String, Object> refTitles) {
}
