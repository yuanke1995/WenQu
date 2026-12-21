package com.wenqu.ai.vo.eval;

import io.swagger.v3.oas.annotations.media.Schema;

/** 对比的改善/退化/持平计数。 */
@Schema(description = "两次运行对比的改善/退化/持平计数")
public record EvalCompareCountsVo(
        @Schema(description = "B 变好的题数")
        int better,
        @Schema(description = "B 变差的题数")
        int worse,
        @Schema(description = "排名持平的题数")
        int flat) {
}
